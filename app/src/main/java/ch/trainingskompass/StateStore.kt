package ch.trainingskompass

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * Zweite Kopie aller App-Daten neben dem localStorage der WebView.
 * Die WebView schreibt verzögert und kann bei einem Abbruch die letzten Änderungen verlieren;
 * diese Datei ist nach [save] sicher auf der Platte. Dazu eine Kopie pro Tag, die letzten 14 bleiben.
 */
object StateStore {
    private const val KEEP_DAYS = 14
    private const val KEEP_LOGS = 30

    private fun dir(ctx: Context) = File(ctx.filesDir, "state").apply { mkdirs() }
    private fun main(ctx: Context) = AtomicFile(File(dir(ctx), "state.json"))

    @Synchronized
    fun save(ctx: Context, json: String): Boolean = runCatching {
        write(main(ctx), json)
        // Tageskopie: erster Stand des Tages, damit ein Fehler am selben Tag sie nicht überschreibt
        runCatching {
            val day = File(dir(ctx), "tag-${LocalDate.now()}.json")
            if (!day.exists()) {
                write(AtomicFile(day), json)
                prune(ctx, "tag-", KEEP_DAYS)
            }
        }
    }.isSuccess

    /** Letzter lesbarer Stand: Hauptdatei, sonst die neueste Tageskopie */
    @Synchronized
    fun load(ctx: Context): String? =
        read(main(ctx)) ?: files(ctx, "tag-").asReversed().firstNotNullOfOrNull { read(AtomicFile(it)) }

    /** Jedes von der Uhr empfangene Training zusätzlich roh aufheben */
    fun keepLog(ctx: Context, json: String) {
        runCatching {
            val o = runCatching { JSONObject(json) }.getOrNull()
            val name = if (o == null) "uhr-0-unlesbar-${json.hashCode()}.json"
            else "uhr-${o.optString("date").filter { it.isLetterOrDigit() || it == '-' }}-${o.optString("at").filter { it.isLetterOrDigit() }}.json"
            write(AtomicFile(File(dir(ctx), name)), json)
            prune(ctx, "uhr-", KEEP_LOGS)
        }
    }

    private fun files(ctx: Context, prefix: String) =
        dir(ctx).listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()

    private fun prune(ctx: Context, prefix: String, keep: Int) = files(ctx, prefix).dropLast(keep).forEach { it.delete() }

    private fun write(f: AtomicFile, text: String) {
        val out = f.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Throwable) {
            f.failWrite(out)
            throw e
        }
    }

    private fun read(f: AtomicFile): String? =
        runCatching { f.readFully().toString(Charsets.UTF_8) }.getOrNull()?.takeIf { t -> runCatching { JSONObject(t).has("profile") }.getOrDefault(false) }
}
