package ru.dudka.courier

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Канал, по которому обновлятор сообщает странице, что происходит */
object UpdateBus {
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun report(message: String) {
        listener?.invoke(message)
    }
}

/**
 * Обновление самого приложения. Сервер сообщает номер последней версии, ссылку и контрольную сумму (SHA-256):
 * приложение скачивает файл, сверяет сумму и только потом отдаёт его установщику Android.
 */
class ShellUpdater(context: Context, private val origin: String) {

    private val ctx: Context = context.applicationContext

    fun currentVersion(): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info)
    }

    /** Выполнять в фоновом потоке */
    fun run() {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
                // Android просит один раз разрешить этому приложению устанавливать обновления
                val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(settings)
                UpdateBus.report("need_permission")
                return
            }
            val meta = JSONObject(httpGetText("$origin/api/courier/app-version"))
            val code = meta.optLong("versionCode", 0)
            val url = meta.optString("url", "")
            val sha = meta.optString("sha256", "").lowercase()
            if (code <= currentVersion() || url.isEmpty() || sha.length != 64) {
                UpdateBus.report("none")
                return
            }
            if (!url.startsWith("https://")) {
                UpdateBus.report("error:небезопасная ссылка на обновление")
                return
            }
            UpdateBus.report("downloading")
            val file = File(ctx.cacheDir, "update.apk")
            download(url, file)
            if (sha256(file) != sha) {
                file.delete()
                UpdateBus.report("error:файл обновления не прошёл проверку")
                return
            }
            install(file)
        } catch (e: Exception) {
            UpdateBus.report("error:" + (e.message ?: "сбой обновления"))
        }
    }

    private fun httpGetText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        try {
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String, target: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
        c.readTimeout = 60000
        try {
            if (c.responseCode != 200) throw IllegalStateException("сервер ответил " + c.responseCode)
            c.inputStream.use { input -> target.outputStream().use { out -> input.copyTo(out) } }
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun install(file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) {
            // На Android 12+ обновление может пройти без подтверждения; если система всё же спросит — покажем её окно
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("courier.apk", 0, file.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val callback = Intent(ctx, InstallReceiver::class.java).setPackage(ctx.packageName)
            val pending = PendingIntent.getBroadcast(ctx, id, callback, flags)
            session.commit(pending.intentSender)
        }
    }
}

/** Получает от установщика Android результат: нужно подтверждение, успех или ошибка */
class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirm)
                }
                UpdateBus.report("confirm")
            }
            PackageInstaller.STATUS_SUCCESS -> UpdateBus.report("done")
            else -> {
                val text = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ("код $status")
                UpdateBus.report("error:$text")
            }
        }
    }
}
