package ch.trainingskompass

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONObject

/**
 * Laufendes Training als Live-Benachrichtigung: Übung, Satz und Countdown der Pause auf dem Sperrbildschirm.
 * Als Vordergrund-Dienst bleibt die App auch bei dunklem Bildschirm am Leben und vibriert, wenn die Pause vorbei ist.
 * Die Seite meldet den Stand über TKNative.liveRun: {t:Übung, x:Satz, until:Pausenende in ms, done, total}; leer = beendet.
 */
class LiveRunService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var until = 0L
    private var last: JSONObject? = null

    private val restOver = Runnable {
        until = 0L
        // Im Vordergrund meldet sich die Seite selbst
        if (!MainActivity.visible) vibrate()
        last?.put("until", 0)?.let { post(it) }
        releaseWake()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        val o = runCatching { JSONObject(intent?.getStringExtra(EXTRA) ?: "{}") }.getOrDefault(JSONObject())
        last = o
        post(o)
        handler.removeCallbacks(restOver)
        releaseWake()
        until = o.optLong("until")
        val left = until - System.currentTimeMillis()
        if (left > 0) {
            wake = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "4peak:pause")
                ?.apply { acquire(minOf(left, MAX_REST) + 2_000) }
            handler.postDelayed(restOver, left)
        }
        return START_NOT_STICKY
    }

    private fun post(o: JSONObject) {
        val n = build(o)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }
    }

    private fun build(o: JSONObject): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        // Leise: die Benachrichtigung ändert sich bei jedem Satz
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Laufendes Training", NotificationManager.IMPORTANCE_LOW))
        val end = o.optLong("until")
        val resting = end > System.currentTimeMillis()
        val total = o.optInt("total")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF6A5CFF.toInt())
            .setContentTitle((if (resting) "Pause · " else "") + o.optString("t").ifEmpty { "Training läuft" })
            .setContentText(o.optString("x"))
            .setContentIntent(Reminders.openApp(this, null, 7))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(resting)
            .setUsesChronometer(resting)
            .setChronometerCountDown(resting)
            .apply {
                if (resting) setWhen(end)
                if (total > 0) setProgress(total, o.optInt("done").coerceIn(0, total), false)
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                // Ab Android 16: als Live-Update in der Statusleiste und oben auf dem Sperrbildschirm
                extras.putBoolean("android.requestPromotedOngoing", true)
            }
            .build()
    }

    private fun vibrate() {
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
    }

    private fun releaseWake() {
        wake?.let { if (it.isHeld) runCatching { it.release() } }
        wake = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // App aus der Übersicht gewischt: das Training ist gespeichert und lässt sich fortsetzen
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(restOver)
        releaseWake()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "training"
        private const val ID = 77
        private const val EXTRA = "json"
        private const val MAX_REST = 15 * 60_000L
        @Volatile private var running = false
        @Volatile private var starts = 0

        fun update(ctx: Context, json: String) {
            val i = Intent(ctx, LiveRunService::class.java)
            if (json.isEmpty()) {
                // Ein eben erst gestarteter Dienst muss sich zuerst anmelden, sonst beendet Android die App
                val seen = starts
                if (running) ctx.stopService(i)
                else Handler(Looper.getMainLooper()).postDelayed({ if (seen == starts) ctx.stopService(i) }, 1500)
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            i.putExtra(EXTRA, json)
            // Neu starten nur, wenn die App zu sehen ist: aus dem Hintergrund verbietet Android das und beendet sie sonst
            if (running) runCatching { ctx.startService(i) }
            else if (MainActivity.visible) { starts++; runCatching { ctx.startForegroundService(i) } }
        }
    }
}
