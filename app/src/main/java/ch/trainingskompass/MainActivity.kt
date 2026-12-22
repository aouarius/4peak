package ch.trainingskompass

import android.annotation.SuppressLint
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.widget.FrameLayout
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import org.json.JSONArray
import org.json.JSONObject

/**
 * Die Handy-App zeigt den Trainingskompass (assets/index.html) in einer WebView.
 * Über die Brücke "TKNative" schickt die Seite den Plan an die Uhr und holt Daten aus Health Connect.
 * Von der Uhr gespeicherte Trainings kommen als Data-Layer-Einträge unter /log/... zurück.
 */
class MainActivity : ComponentActivity(), DataClient.OnDataChangedListener {

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var pageReady = false
    private val dataClient by lazy { Wearable.getDataClient(this) }
    private val health by lazy { HealthBridge(this) }
    private val hr by lazy {
        HrSensor(
            this,
            onHr = { bpm -> runOnUiThread { js("window.onNativeHr && window.onNativeHr($bpm)") } },
            onStatus = { text, ok -> runOnUiThread { js("window.onNativeHrStatus && window.onNativeHrStatus(${JSONObject.quote(text)},$ok)") } },
        )
    }

    private val btPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private val btPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.all { it }) hr.connect()
            else js("window.onNativeHrStatus && window.onNativeHrStatus(${JSONObject.quote("Ohne Bluetooth-Freigabe kann die App den Gurt nicht finden.")},false)")
        }

    private val notifyPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            js("window.onNotifyPermission && window.onNotifyPermission($ok)")
        }

    /** Ruft die Seite auf; nach dem Schliessen kommen Antworten (KI, Uhr, Health Connect) ins Leere statt zum Absturz. */
    private fun js(code: String, done: ((String?) -> Unit)? = null) {
        if (isDestroyed || !::web.isInitialized) return
        web.evaluateJavascript(code) { done?.invoke(it) }
    }

    /** Teller-Foto: verkleinert als JPEG (Base64) gemerkt, bis die KI-Schätzung läuft */
    private var mealPhoto: String? = null
    private var mealUri: android.net.Uri? = null

    private val takeMeal =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val u = mealUri
            if (ok && u != null) deliverMealPhoto(u) else js("window.onMealPhoto && window.onMealPhoto(null)")
        }

    private val pickMeal =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) deliverMealPhoto(uri) else js("window.onMealPhoto && window.onMealPhoto(null)")
        }

    private fun deliverMealPhoto(uri: android.net.Uri) {
        lifecycleScope.launch {
            val b64 = withContext(Dispatchers.IO) {
                runCatching {
                    // ImageDecoder dreht das Bild nach EXIF; lange Seite auf 1280 px für die KI
                    val src = android.graphics.ImageDecoder.createSource(contentResolver, uri)
                    val bmp = android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                        val w = info.size.width; val h = info.size.height; val m = maxOf(w, h)
                        if (m > 1280) dec.setTargetSize(w * 1280 / m, h * 1280 / m)
                        dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    val bos = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bos)
                    android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
                }.getOrNull()
            }
            mealPhoto = b64
            runCatching { java.io.File(cacheDir, "meal").listFiles()?.forEach { it.delete() } }
            val arg = if (b64 == null) "null" else JSONObject.quote("data:image/jpeg;base64,$b64")
            js("window.onMealPhoto && window.onMealPhoto($arg)")
        }
    }

    /** Datum aus Widget oder Erinnerung: Die Seite startet dann das Training dieses Tages. */
    private var pendingStart: String? = null

    /** Sport und Körperwerte aus Health Connect still nachladen, sobald die Seite bereit ist (einmal pro Start) */
    private var startupHealthDone = false
    private fun startupHealth() {
        if (startupHealthDone) return
        startupHealthDone = true
        lifecycleScope.launch {
            if (runCatching { health.available() && health.hasAny() }.getOrDefault(false)) {
                deliverHealth()
                // Neue Datenarten (z. B. Gewicht und Körperfett der Waage) einmalig nachfragen
                val prefs = getSharedPreferences("health", MODE_PRIVATE)
                val v = HealthBridge.PERMISSIONS.size
                if (prefs.getInt("asked", 0) < v && runCatching { !health.hasAll() }.getOrDefault(false)) {
                    prefs.edit().putInt("asked", v).apply()
                    healthPermissions.launch(HealthBridge.PERMISSIONS)
                }
            }
        }
    }

    private fun deliverStart() {
        val d = pendingStart ?: return
        if (!pageReady) return
        pendingStart = null
        js("window.onNativeStart && window.onNativeStart(${JSONObject.quote(d)})")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Reminders.EXTRA_START)?.let { pendingStart = it; deliverStart() }
    }

    private val healthPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            lifecycleScope.launch { deliverHealth() }
        }

    // Datensicherung: Die Seite liefert den Inhalt, Android fragt nach dem Speicherort.
    private var pendingBackup: String? = null

    // Immer nur ein Abholen von der Uhr gleichzeitig
    private val motionLock = Mutex()
    private val logLock = Mutex()

    private val createBackup =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val json = pendingBackup
            pendingBackup = null
            lifecycleScope.launch {
                val ok = uri != null && json != null && withContext(Dispatchers.IO) {
                    runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray(Charsets.UTF_8)) } }.isSuccess
                }
                js("window.onBackupSaved && window.onBackupSaved(${if (ok) "true" else if (uri == null) "null" else "false"})")
            }
        }

    private val openBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
                }
                js("window.onBackupLoaded && window.onBackupLoaded(${JSONObject.quote(text ?: "")})")
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Beim Wechsel aus der App-Übersicht liefert Android den alten Auftrag noch einmal, der zählt dann nicht mehr
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) pendingStart = intent.getStringExtra(Reminders.EXTRA_START)
        web = buildWeb()
        // Die WebView beachtet kein eigenes Padding, deshalb hält ein Rahmen sie von
        // Statusleiste, Navigationstasten und Tastatur fern.
        root = FrameLayout(this).apply {
            background = bars
            addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(PAGE)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Die Web-App entscheidet: Tab zurück, bei laufendem Training nur in den Hintergrund, sonst schliessen
                js("window.onNativeBack ? window.onNativeBack() : 'exit'") { res ->
                    when (res?.trim('"')) {
                        "ok" -> Unit
                        "bg" -> moveTaskToBack(true)
                        else -> if (web.canGoBack()) web.goBack() else finish()
                    }
                }
            }
        })
    }

    /** Hintergrund hinter Statusleiste (oben) und Navigationstasten (unten), jeweils in eigener Farbe */
    private val bars = object : android.graphics.drawable.Drawable() {
        var top = Color.rgb(0x31, 0x2C, 0x97)
        var bottom = Color.rgb(0xF4, 0xF3, 0xFA)
        private val paint = android.graphics.Paint()
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            paint.color = bottom
            canvas.drawRect(b, paint)
            paint.color = top
            canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.exactCenterY(), paint)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    /** Essen einsprechen: Android zeigt sein eigenes Aufnahmefenster, die App braucht keine Mikrofon-Berechtigung */
    private val speech =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val text = res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            js("window.onSpeech && window.onSpeech(${JSONObject.quote(text)})")
        }

    /** Aus einer Benachrichtigung eingetragenes Essen der offenen Seite melden */
    fun deliverInbox() {
        runOnUiThread { if (pageReady) js("window.onFoodInbox && window.onFoodInbox()") }
    }

    private fun buildWeb(): WebView = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        settings.mediaPlaybackRequiresUserGesture = false
        addJavascriptInterface(Bridge(), "TKNative")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "file" && url.path?.startsWith("/android_asset/") == true) return false
                // Videos und Quellen in der passenden App bzw. im Browser öffnen. In der App selbst läuft nur
                // die eigene Seite, denn nur sie darf an die Brücke TKNative.
                if (url.scheme in listOf("http", "https", "mailto")) runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                return true
            }

            /** Android hat die Seite beendet (z. B. zu wenig Speicher): neu laden statt abstürzen. Der Stand ist gespeichert. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view !== web || isDestroyed) return true
                pageReady = false
                root.removeView(view)
                view.destroy()
                web = buildWeb()
                root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                web.loadUrl(PAGE)
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                startupHealth()
                pullWatchLogs()
                pullLeftover()
                pullLive()
                pullMotion()
                deliverMotionSets()
                deliverStart()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        current = java.lang.ref.WeakReference(this)
        deliverInbox()
        dataClient.addListener(this)
        pullWatchLogs()
        pullMotion()
        pullLive()
        // Zurück in der App (z. B. nach dem Wiegen): neue Werte aus Health Connect holen, höchstens alle 2 Minuten
        if (pageReady && startupHealthDone && System.currentTimeMillis() - lastHealthPull > 120_000) {
            lastHealthPull = System.currentTimeMillis()
            lifecycleScope.launch { if (runCatching { health.available() && health.hasAny() }.getOrDefault(false)) deliverHealth() }
        }
    }
    private var lastHealthPull = 0L

    override fun onDestroy() {
        if (isFinishing) hr.disconnect()
        // Sonst lebt die alte Seite im Hintergrund weiter und könnte einen veralteten Stand speichern
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    override fun onPause() {
        visible = false
        dataClient.removeListener(this)
        super.onPause()
    }

    override fun onDataChanged(events: DataEventBuffer) {
        if (events.any { it.dataItem.uri.path?.startsWith(LOG_PATH) == true }) pullWatchLogs()
        if (events.any { it.dataItem.uri.path?.startsWith(MOTION_PATH) == true }) pullMotion()
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == LIVE_WATCH }
            .mapNotNull { DataMapItem.fromDataItem(it.dataItem).dataMap.getString("json") }
            .lastOrNull()?.let { json -> runOnUiThread { deliverLive(json) } }
    }

    private fun deliverLive(json: String) {
        if (!pageReady) return
        js("window.onWatchLive && window.onWatchLive(${JSONObject.quote(json)})")
    }

    /** Beim Öffnen: Läuft auf der Uhr ein Training, steigt die App auf dem gleichen Stand ein. */
    private fun pullLive() {
        if (!pageReady) return
        lifecycleScope.launch {
            val json = runCatching {
                val buffer = dataClient.dataItems.await()
                try {
                    buffer.filter { it.uri.path == LIVE_WATCH }.mapNotNull { DataMapItem.fromDataItem(it).dataMap.getString("json") }.lastOrNull()
                } finally {
                    buffer.release()
                }
            }.getOrNull() ?: return@launch
            deliverLive(json)
        }
    }

    /**
     * Beim Start: die letzten Live-Stände beider Geräte. Wurde ein Training nie beendet, liegen seine Sätze noch hier
     * und die Seite speichert sie nachträglich.
     */
    private fun pullLeftover() {
        lifecycleScope.launch {
            val arr = JSONArray()
            runCatching {
                val buffer = dataClient.dataItems.await()
                try {
                    buffer.filter { it.uri.path == LIVE_WATCH || it.uri.path == LIVE_PHONE }
                        .mapNotNull { DataMapItem.fromDataItem(it).dataMap.getString("json") }
                        .forEach { j -> runCatching { arr.put(JSONObject(j)) } }
                } finally {
                    buffer.release()
                }
            }
            if (arr.length() > 0) js("window.onLiveLeftover && window.onLiveLeftover($arr)")
        }
    }

    /** Kopfzeilen der Messdateien (Übung, Gewicht, Wiederholungen, Zeit): damit lassen sich verlorene Trainings zurückholen. */
    private fun deliverMotionSets() {
        lifecycleScope.launch {
            val arr = withContext(Dispatchers.IO) {
                val out = JSONArray()
                val head = Regex("# ex=(\\S+) logged=(\\d+) counted=(\\d+) w=([\\d.]+)")
                // Die Seite schaut nur 30 Tage zurück
                val since = System.currentTimeMillis() - 31L * 24 * 3600_000
                for (f in motionFiles()) runCatching {
                    if ((f.name.substringBefore('_').toLongOrNull() ?: 0L) < since) return@runCatching
                    val line = java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().use { it.readLine() } ?: return@runCatching
                    val m = head.find(line) ?: return@runCatching
                    val (ex, r, c, w) = m.destructured
                    out.put(JSONObject().put("t", f.name.substringBefore('_').toLong()).put("ex", ex).put("r", r.toInt()).put("c", c.toInt()).put("w", w.toDouble()))
                }
                out
            }
            if (arr.length() > 0) js("window.onMotionSets && window.onMotionSets($arr)")
        }
    }

    /** Bewegungsdaten der Uhr (gepackte CSV je Satz) abholen, in filesDir/motion ablegen und den Eintrag löschen. */
    private fun pullMotion() {
        lifecycleScope.launch { motionLock.withLock { fetchMotion() } }
    }

    private suspend fun fetchMotion() {
        val items = runCatching {
            val buffer = dataClient.dataItems.await()
            try {
                buffer.filter { it.uri.path?.startsWith(MOTION_PATH) == true }.mapNotNull { item ->
                    val asset = DataMapItem.fromDataItem(item).dataMap.getAsset("csv") ?: return@mapNotNull null
                    Triple(item.uri, item.uri.lastPathSegment ?: return@mapNotNull null, asset)
                }
            } finally {
                buffer.release()
            }
        }.getOrDefault(emptyList())
        if (items.isEmpty()) return
        val dir = java.io.File(filesDir, "motion").apply { mkdirs() }
        var n = 0
        for ((uri, name, asset) in items) {
            val ok = runCatching {
                val fd = dataClient.getFdForAsset(asset).await()
                withContext(Dispatchers.IO) {
                    // Erst fertig schreiben, dann umbenennen: eine halbe Datei darf das Original auf der Uhr nicht ersetzen
                    val part = java.io.File(dir, "$name.part")
                    fd.inputStream.use { inp -> part.outputStream().use { inp.copyTo(it) } }
                    check(part.length() > 0 && part.renameTo(java.io.File(dir, "$name.gz")))
                }
            }.isSuccess
            if (ok) { n++; runCatching { dataClient.deleteDataItems(uri).await() } }
        }
        withContext(Dispatchers.IO) { motionFiles().dropLast(KEEP_MOTION).forEach { it.delete() } }
        if (n > 0 && pageReady) {
            js("window.onMotionCount && window.onMotionCount(${motionFiles().size})")
            deliverMotionSets()
        }
    }

    private fun motionFiles() = java.io.File(filesDir, "motion").listFiles { f -> f.name.endsWith(".csv.gz") }?.sortedBy { it.name }.orEmpty()

    // Export der Bewegungsdaten als ZIP (eine CSV je Satz), Speicherort wählt Android
    private val createMotionZip =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri == null) { js("window.onMotionExported && window.onMotionExported(null)"); return@registerForActivityResult }
            lifecycleScope.launch(Dispatchers.IO) {
                val files = motionFiles()
                val ok = runCatching {
                    contentResolver.openOutputStream(uri, "wt")!!.use { os ->
                        java.util.zip.ZipOutputStream(os).use { zip ->
                            for (f in files) {
                                zip.putNextEntry(java.util.zip.ZipEntry(f.name.removeSuffix(".gz")))
                                java.util.zip.GZIPInputStream(f.inputStream()).use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                }.isSuccess
                runOnUiThread { js("window.onMotionExported && window.onMotionExported(${if (ok) files.size else "false"})") }
            }
        }

    /**
     * Holt alle von der Uhr gespeicherten Trainings, übergibt sie der Seite und löscht sie danach.
     * Jedes einzeln: ein unlesbares darf die anderen nicht aufhalten und wird selbst nie gelöscht.
     */
    private fun pullWatchLogs() {
        if (!pageReady) return
        lifecycleScope.launch { logLock.withLock { fetchWatchLogs() } }
    }

    private suspend fun fetchWatchLogs() {
        val found = runCatching {
            val buffer = dataClient.dataItems.await()
            try {
                buffer.filter { it.uri.path?.startsWith(LOG_PATH) == true }.mapNotNull { item ->
                    val json = DataMapItem.fromDataItem(item).dataMap.getString("json") ?: return@mapNotNull null
                    item.uri to json
                }
            } finally {
                buffer.release()
            }
        }.getOrDefault(emptyList())
        for ((uri, json) in found) {
            withContext(Dispatchers.IO) { StateStore.keepLog(this@MainActivity, json) }
            val log = runCatching { JSONObject(json) }.getOrNull() ?: continue
            // Antwortet die Seite nicht (z. B. gerade neu geladen), bleibt das Training liegen und kommt beim nächsten Mal
            val taken = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<String?> { c ->
                    js("window.onWatchSessions ? window.onWatchSessions([$log]) : null") { if (c.isActive) c.resume(it) }
                }
            }
            if (taken != null && taken != "null") runCatching { dataClient.deleteDataItems(uri).await() }
        }
    }

    private suspend fun deliverHealth() {
        val obj = if (!health.available()) {
            JSONObject().put("error", "Health Connect ist auf diesem Handy nicht installiert oder nicht eingerichtet.")
        } else if (!health.hasAny()) {
            JSONObject().put("error", "Ohne Freigabe in Health Connect kann die App Puls, HRV, Schlaf und Gewicht nicht lesen.")
        } else {
            runCatching { health.read() }.getOrElse {
                JSONObject().put("error", "Die Daten aus Health Connect konnten nicht gelesen werden.")
            }
        }
        if (health.available()) runCatching {
            obj.put("missing", JSONArray(health.missingBody()))
            obj.put("hmissing", JSONArray(health.missingRecovery()))
        }
        // Puls und Schlaf, die die 4Peak-Uhr selbst im Hintergrund erfasst (Samsung Health gibt beides nicht weiter)
        runCatching {
            val buffer = dataClient.dataItems.await()
            try {
                buffer.filter { it.uri.path == "/passive/summary" }.mapNotNull { DataMapItem.fromDataItem(it).dataMap.getString("json") }
                    .maxByOrNull { runCatching { JSONObject(it).optLong("at") }.getOrDefault(0L) }
                    ?.let { obj.put("watch", JSONObject(it)) }
            } finally { buffer.release() }
        }
        js("window.onNativeHealth && window.onNativeHealth($obj)")
    }

    /** Öffnet den Barcode-Scanner der Google-Play-Dienste (braucht keine Kamera-Berechtigung der App). */
    private fun startBarcodeScan() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code ->
                val ean = code.rawValue
                if (ean.isNullOrBlank()) sendBarcode(JSONObject().put("error", "Kein Barcode erkannt."))
                else lifecycleScope.launch { sendBarcode(FoodLookup.lookup(ean)) }
            }
            .addOnCanceledListener { sendBarcode(JSONObject().put("cancelled", true)) }
            .addOnFailureListener {
                sendBarcode(JSONObject().put("error", "Der Scanner konnte nicht starten. Prüfe, ob die Google-Play-Dienste aktuell sind."))
            }
    }

    private fun sendBarcode(obj: JSONObject) {
        js("window.onBarcode && window.onBarcode($obj)")
    }

    inner class Bridge {
        /** Alle Daten der Seite sofort auf die Platte schreiben; true = sicher gespeichert */
        @JavascriptInterface
        fun saveState(json: String): Boolean = StateStore.save(applicationContext, json)

        @JavascriptInterface
        fun loadState(): String? = StateStore.load(applicationContext)

        @JavascriptInterface
        fun sendToWatch(json: String) {
            val request = PutDataMapRequest.create(PLAN_PATH).apply {
                dataMap.putString("json", json)
                dataMap.putLong("t", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request)
        }

        /** Laufendes Training an die Uhr: {date, t, t0, sets} oder {date, end:true} */
        @JavascriptInterface
        fun sendLive(json: String) {
            val request = PutDataMapRequest.create(LIVE_PHONE).apply { dataMap.putString("json", json) }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request)
        }

        /** Verbundene Uhren und ob 4peak darauf läuft; Antwort an window.onWatchStatus */
        @JavascriptInterface
        fun watchStatus() {
            lifecycleScope.launch {
                val nodes = runCatching { Wearable.getNodeClient(this@MainActivity).connectedNodes.await() }.getOrDefault(emptyList())
                val withApp = runCatching {
                    Wearable.getCapabilityClient(this@MainActivity)
                        .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_ALL).await().nodes.map { it.id }.toSet()
                }.getOrDefault(emptySet())
                val arr = JSONArray()
                nodes.forEach { arr.put(JSONObject().put("name", it.displayName).put("near", it.isNearby).put("app", it.id in withApp)) }
                js("window.onWatchStatus && window.onWatchStatus($arr)")
            }
        }

        /** Die Seite meldet ihr Design, damit Statusleiste und Ränder dazu passen. */
        @JavascriptInterface
        fun setTheme(background: String, dark: Boolean) {
            val color = runCatching { Color.parseColor(background) }.getOrNull() ?: return
            runOnUiThread {
                bars.top = color
                bars.bottom = color
                bars.invalidateSelf()
                web.setBackgroundColor(color)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }

        /** Statusleiste und unterer Rand getrennt: Auf der Startseite reicht der Himmel bis ganz nach oben. */
        @JavascriptInterface
        fun setBars(top: String, bottom: String, darkTop: Boolean, darkBottom: Boolean) {
            val t = runCatching { Color.parseColor(top) }.getOrNull() ?: return
            val b = runCatching { Color.parseColor(bottom) }.getOrNull() ?: return
            runOnUiThread {
                bars.top = t
                bars.bottom = b
                bars.invalidateSelf()
                web.setBackgroundColor(b)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTop
                    isAppearanceLightNavigationBars = !darkBottom
                }
            }
        }

        /** Spracheingabe; Antwort über window.onSpeech(text), ohne Spracherkennung window.onSpeechFail() */
        @JavascriptInterface
        fun listen() {
            runOnUiThread {
                val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "de-CH")
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Was hast du gegessen?")
                runCatching { speech.launch(i) }.onFailure { js("window.onSpeechFail && window.onSpeechFail()") }
            }
        }

        /** Essen, das direkt aus einer Benachrichtigung kam; die Seite bestätigt mit foodInboxDone */
        @JavascriptInterface
        fun foodInbox(): String = FoodInbox.list(applicationContext)

        @JavascriptInterface
        fun foodInboxDone(ids: String) = FoodInbox.done(applicationContext, ids)

        /** Heutiges Training und Erinnerungen für Widget und Benachrichtigungen. */
        @JavascriptInterface
        fun setHome(json: String) {
            val ctx = applicationContext
            HomeStore.save(ctx, json)
            TodayWidget.updateAll(ctx)
            Reminders.reschedule(ctx)
        }

        /** Laufendes Training als Live-Benachrichtigung; leer = beendet. */
        @JavascriptInterface
        fun liveRun(json: String) = LiveRunService.update(applicationContext, json)

        /** Fragt ab Android 13 nach der Erlaubnis für Benachrichtigungen. */
        @JavascriptInterface
        fun askNotify() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT < 33 ||
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                ) js("window.onNotifyPermission && window.onNotifyPermission(true)")
                else notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        @JavascriptInterface
        fun connectHr() {
            runOnUiThread {
                if (btPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) hr.connect()
                else btPermissionRequest.launch(btPermissions)
            }
        }

        @JavascriptInterface
        fun disconnectHr() {
            runOnUiThread {
                hr.disconnect()
                js("window.onNativeHr && window.onNativeHr(0); window.onNativeHrStatus && window.onNativeHrStatus('Getrennt',false)")
            }
        }

        /** Steuert die Musik-App, die gerade spielt, wie die Tasten eines Kopfhörers. */
        @JavascriptInterface
        fun media(cmd: String) {
            val code = when (cmd) {
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            }
            val am = getSystemService(AudioManager::class.java) ?: return
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }

        /** Anzahl gespeicherter Bewegungsdaten-Sätze; Antwort über window.onMotionCount(n) */
        @JavascriptInterface
        fun motionCount() {
            runOnUiThread { pullMotion(); js("window.onMotionCount && window.onMotionCount(${motionFiles().size})") }
        }

        @JavascriptInterface
        fun exportMotion(name: String) {
            runOnUiThread { createMotionZip.launch(name) }
        }

        @JavascriptInterface
        fun saveBackup(name: String, json: String) {
            runOnUiThread {
                pendingBackup = json
                createBackup.launch(name)
            }
        }

        @JavascriptInterface
        fun openBackup() {
            runOnUiThread { openBackupLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
        }

        /** KI-Trainer: Antwort kommt über window.onAiResult(id, {text}|{error}) zurück */
        @JavascriptInterface
        fun aiAsk(id: String, key: String, system: String, user: String) {
            // Chat soll schnell antworten: geringerer Aufwand als bei der ausführlichen Einschätzung
            val effort = if (system.contains("chattest") || system.contains("schätzt Nährwerte")) "low" else "medium"
            lifecycleScope.launch {
                val res = runCatching { AiCoach.ask(key, system, user, effort) }
                    .getOrElse { e -> JSONObject().put("error", "Die KI hat nicht geantwortet (${e.javaClass.simpleName}).") }
                js("window.onAiResult && window.onAiResult(${JSONObject.quote(id)}, ${JSONObject.quote(res.toString())})")
            }
        }

        /** Teller fotografieren ("camera") oder aus der Galerie wählen; Bild kommt über window.onMealPhoto zurück */
        @JavascriptInterface
        fun mealPhoto(source: String) {
            runOnUiThread {
                runCatching {
                    if (source == "camera") {
                        val dir = java.io.File(cacheDir, "meal").apply { mkdirs() }
                        val f = java.io.File(dir, "teller.jpg")
                        val u = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                        mealUri = u
                        takeMeal.launch(u)
                    } else {
                        pickMeal.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                }.onFailure { js("window.onMealPhoto && window.onMealPhoto(null)") }
            }
        }

        @JavascriptInterface
        fun clearMealPhoto() { mealPhoto = null }

        /** Wie aiAsk, aber mit dem zuletzt aufgenommenen Teller-Foto */
        @JavascriptInterface
        fun aiAskImage(id: String, key: String, system: String, user: String) {
            val img = mealPhoto
            lifecycleScope.launch {
                val res = if (img == null) JSONObject().put("error", "Das Foto ist nicht mehr da, bitte nochmals aufnehmen.")
                else runCatching { AiCoach.ask(key, system, user, "low", img) }
                    .getOrElse { e -> JSONObject().put("error", "Die KI hat nicht geantwortet (${e.javaClass.simpleName}).") }
                js("window.onAiResult && window.onAiResult(${JSONObject.quote(id)}, ${JSONObject.quote(res.toString())})")
            }
        }

        @JavascriptInterface
        fun scanBarcode() {
            runOnUiThread { startBarcodeScan() }
        }

        /** Health-Connect-Einstellungen öffnen, falls Android die Abfrage nicht mehr zeigt */
        @JavascriptInterface
        fun openHealthSettings() {
            runOnUiThread {
                runCatching { startActivity(Intent(androidx.health.connect.client.HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
                    .onFailure { runCatching { startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")) } }
            }
        }

        @JavascriptInterface
        fun requestHealth() {
            runOnUiThread {
                lifecycleScope.launch {
                    when {
                        !health.available() -> deliverHealth()
                        health.hasAll() -> deliverHealth()
                        else -> healthPermissions.launch(HealthBridge.PERMISSIONS)
                    }
                }
            }
        }
    }

    companion object {
        /** Ist die App gerade zu sehen? */
        @Volatile var visible = false
        /** Die zuletzt offene Seite, damit Antworten aus Benachrichtigungen sofort erscheinen */
        @Volatile var current: java.lang.ref.WeakReference<MainActivity>? = null

        private const val PAGE = "file:///android_asset/index.html"
        /** So viele Messdateien bleiben auf dem Handy (gut ein Jahr Training) */
        private const val KEEP_MOTION = 4000
        const val PLAN_PATH = "/plan"
        /** Von der Uhr-App angemeldet (wear/res/values/wear.xml) */
        const val WATCH_CAPABILITY = "fourpeak_watch"
        const val LOG_PATH = "/log/"
        const val MOTION_PATH = "/motion/"
        const val LIVE_WATCH = "/live/watch"
        const val LIVE_PHONE = "/live/phone"
    }
}
