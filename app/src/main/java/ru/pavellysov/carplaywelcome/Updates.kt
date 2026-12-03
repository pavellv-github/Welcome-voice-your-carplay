package ru.pavellysov.carplaywelcome

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(val versionCode: Long, val versionName: String, val description: String, val apkUrl: String, val sha256: String)

object Updates {
    fun validApkVersion(packageName: String, expectedPackage: String, version: Long, expectedVersion: Long, installedVersion: Long) =
        packageName == expectedPackage && version == expectedVersion && version > installedVersion

    fun parse(json: String): UpdateInfo {
        val data = JSONObject(json)
        val versionCode = data.getLong("versionCode")
        val versionName = data.getString("versionName")
        val apkUrl = data.getString("apkUrl")
        val sha256 = data.getString("sha256").lowercase()
        require(versionCode > 0 && versionName.isNotBlank() && sha256.matches(Regex("[0-9a-f]{64}")))
        require(URL(apkUrl).protocol == "https")
        return UpdateInfo(versionCode, versionName, data.optString("description", ""), apkUrl, sha256)
    }

    private fun connection(address: String): HttpURLConnection {
        val url = URL(address)
        require(url.protocol == "https")
        return (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 30000
            instanceFollowRedirects = false
        }
    }

    fun check(): UpdateInfo {
        val connection = connection(BuildConfig.UPDATE_URL)
        try {
            check(connection.responseCode == 200)
            val bytes = connection.inputStream.use { it.readBytesLimited(64 * 1024) }
            return parse(bytes.toString(Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    fun download(context: Context, update: UpdateInfo): File {
        val file = File(context.cacheDir, "update.apk")
        file.delete()
        val connection = connection(update.apkUrl)
        try {
            check(connection.responseCode == 200)
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= 200L * 1024 * 1024)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == update.sha256) { "Контрольная сумма APK не совпадает" }
            @Suppress("DEPRECATION")
            val flags = PackageManager.GET_SIGNATURES
            @Suppress("DEPRECATION")
            val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
                ?: error("Не удалось прочитать APK")
            @Suppress("DEPRECATION")
            val installed = context.packageManager.getPackageInfo(context.packageName, flags)
            @Suppress("DEPRECATION")
            val archiveVersion = if (android.os.Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
            @Suppress("DEPRECATION")
            val installedVersion = if (android.os.Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
            check(validApkVersion(archive.packageName, context.packageName, archiveVersion, update.versionCode, installedVersion)) { "Пакет или версия APK не совпадают" }
            @Suppress("DEPRECATION")
            check(archive.signatures?.toSet() == installed.signatures?.toSet() && !archive.signatures.isNullOrEmpty()) { "Подпись APK несовместима с установленным приложением" }
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally { connection.disconnect() }
    }

    private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

class UpdateFileProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(uri.path == "/update.apk" && mode == "r")
        return ParcelFileDescriptor.open(File(requireNotNull(context).cacheDir, "update.apk"), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
