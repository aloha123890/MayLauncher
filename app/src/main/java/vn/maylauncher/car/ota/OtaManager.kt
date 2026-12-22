package vn.maylauncher.car.ota

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.maylauncher.car.BuildConfig
import vn.maylauncher.car.license.DeviceIdProvider
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class OtaRelease(
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val apkUrl: String,
    val sha256: String,
    val mandatory: Boolean
)

sealed class OtaCheckResult {
    data class UpdateAvailable(val release: OtaRelease) : OtaCheckResult()
    data class UpToDate(val currentVersion: String) : OtaCheckResult()
    data class Error(val message: String) : OtaCheckResult()
}

class OtaManager(private val context: Context) {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun checkForUpdate(channel: String = BuildConfig.DEFAULT_OTA_CHANNEL): OtaCheckResult =
        withContext(Dispatchers.IO) {
            try {
                val deviceId = DeviceIdProvider.getDeviceId(context)
                val url = "${BuildConfig.OTA_MANIFEST_URL}?flavor=${BuildConfig.FLAVOR_KEY}&channel=$channel&vc=${BuildConfig.VERSION_CODE}&did=$deviceId"
                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext OtaCheckResult.Error("Server trả về HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val remoteCode = json.optInt("versionCode", 0)
                    val remoteName = json.optString("versionName", "")
                    if (remoteCode <= BuildConfig.VERSION_CODE) {
                        return@withContext OtaCheckResult.UpToDate(BuildConfig.VERSION_NAME)
                    }
                    val flavorsObj = json.optJSONObject("flavors")
                    val flavorObj = flavorsObj?.optJSONObject(BuildConfig.FLAVOR_KEY)
                        ?: return@withContext OtaCheckResult.Error("Thiếu nhánh OTA cho flavor ${BuildConfig.FLAVOR_KEY}")

                    OtaCheckResult.UpdateAvailable(
                        OtaRelease(
                            versionCode = remoteCode,
                            versionName = remoteName,
                            changelog = json.optString("changelog", ""),
                            apkUrl = flavorObj.getString("apkUrl"),
                            sha256 = flavorObj.optString("sha256", ""),
                            mandatory = json.optBoolean("mandatory", false)
                        )
                    )
                }
            } catch (e: Exception) {
                OtaCheckResult.Error("Không kết nối được server OTA (${e.javaClass.simpleName}: ${e.message})")
            }
        }

    suspend fun downloadAndVerify(
        release: OtaRelease,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val otaDir = File(context.cacheDir, "ota").apply { mkdirs() }
            val outFile = File(otaDir, "MayLauncher-${release.versionName}-${BuildConfig.FLAVOR_KEY}.apk")
            val request = Request.Builder().url(release.apkUrl).get().build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Tải thất bại HTTP ${resp.code}"))
                }
                val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Empty body"))
                val total = body.contentLength().coerceAtLeast(1L)
                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }

            if (release.sha256.isNotBlank()) {
                val actualHash = sha256Of(outFile)
                if (!actualHash.equals(release.sha256, ignoreCase = true)) {
                    outFile.delete()
                    return@withContext Result.failure(SecurityException("Sai mã SHA-256! File tải về có thể bị lỗi mạng."))
                }
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Installs downloaded APK:
     * - Silent install via PackageInstaller when running as SYSTEM_UID (platform-signed)
     * - Standard FileProvider ACTION_VIEW install otherwise
     */
    fun installApk(apkFile: File): Boolean {
        return if (Process.myUid() == Process.SYSTEM_UID) {
            installSilentSystem(apkFile)
        } else {
            installStandardPrompt(apkFile)
        }
    }

    private fun installStandardPrompt(apkFile: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun installSilentSystem(apkFile: File): Boolean {
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                FileInputStream(apkFile).use { input ->
                    session.openWrite("may_ota", 0, apkFile.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callbackIntent = Intent("vn.maylauncher.car.OTA_INSTALL_STATUS")
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
                session.commit(pendingIntent.intentSender)
            }
            true
        } catch (_: Exception) {
            // Fallback to prompt if system permission wasn't granted
            installStandardPrompt(apkFile)
        }
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(8192)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
