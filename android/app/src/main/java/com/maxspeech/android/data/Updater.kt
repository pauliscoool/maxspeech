package com.maxspeech.android.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import com.maxspeech.android.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val TAG = "MaxSpeechUpdate"

/**
 * New versions come from our own server, the same way Focus Guard does it. The APK must match the server's
 * SHA-256, and Android itself refuses anything not signed with the key of the installed app.
 */
object Updater {
    data class Release(val version: String, val sha256: String, val size: Long)

    private val VERSION = Regex("""(\d+)\.(\d+)\.(\d+)(-beta)?""")

    /** True when [a] is a later x.y.z than [b]. "-beta" is ignored; anything else unparseable is never newer. */
    fun newer(a: String, b: String): Boolean {
        val x = VERSION.matchEntire(a)?.groupValues?.subList(1, 4)?.map { it.toInt() } ?: return false
        val y = VERSION.matchEntire(b)?.groupValues?.subList(1, 4)?.map { it.toInt() } ?: return false
        for (i in 0..2) if (x[i] != y[i]) return x[i] > y[i]
        return false
    }

    /** The newest Android build when it is newer than this one, null when up to date; a failure when the check didn't work. */
    suspend fun check(): Result<Release?> = withContext(Dispatchers.IO) {
        try {
            val json = open("/api/releases") { it.inputStream.bufferedReader().readText() }
            val list = JSONArray(json)
            val newest = (0 until list.length()).map { list.getJSONObject(it) }
                .firstOrNull { it.optString("platform") == "android" }
                ?.let { Release(it.getString("version"), it.getString("sha256"), it.getLong("size_bytes")) }
                ?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) }
            Result.success(newest)
        } catch (e: IOException) {
            Log.w(TAG, "update check failed: $e")
            Result.failure(e)
        } catch (e: JSONException) {
            Log.w(TAG, "update check failed: $e")
            Result.failure(e)
        }
    }

    /** Downloads the APK into the cache and keeps it only when size and SHA-256 match [r]. */
    suspend fun download(ctx: Context, r: Release, onProgress: (Int) -> Unit): File? = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "MaxSpeech.apk")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            open("/download/android") { c ->
                c.inputStream.use { input ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > r.size) throw IOException("update larger than ${r.size} bytes")
                            md.update(buf, 0, n)
                            o.write(buf, 0, n)
                            onProgress((total * 100 / r.size).toInt())
                        }
                    }
                }
            }
            if (md.digest().joinToString("") { "%02x".format(it) } != r.sha256) throw IOException("checksum mismatch")
            out
        } catch (e: IOException) {
            Log.w(TAG, "update download failed: $e")
            out.delete()
            null
        }
    }

    /** Opens the "Install unknown apps" switch and returns false when Android still needs it. */
    fun allowed(ctx: Context): Boolean {
        if (ctx.packageManager.canRequestPackageInstalls()) return true
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
        return false
    }

    /** Hands a verified APK to Android's installer. False when it could not be handed over. */
    suspend fun install(ctx: Context, apk: File): Boolean = withContext(Dispatchers.IO) {
        try {
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(ctx.packageName)
            // Android 12+ may skip the confirmation for an app updating itself; otherwise UpdateReceiver shows it.
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                s.openWrite("base.apk", 0, apk.length()).use { o ->
                    apk.inputStream().use { it.copyTo(o) }
                    s.fsync(o)
                }
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val done = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                s.commit(done.intentSender)
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "update install failed: $e")
            false
        }
    }

    internal fun <T> open(path: String, connectMs: Int = 10_000, readMs: Int = 30_000, read: (HttpURLConnection) -> T): T {
        val c = URL(BuildConfig.UPDATE_SERVER + path).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return read(c)
        } finally {
            c.disconnect()
        }
    }
}

/** The installer's answer: shows its confirmation screen when Android wants one, logs the rest. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "update installed")
            else -> Log.w(TAG, "update failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
