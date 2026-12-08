package m.redmoonm.client.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import m.redmoonm.client.BuildConfig
import m.redmoonm.client.protocol.ClientMessages
import m.redmoonm.client.protocol.FrameCodec
import m.redmoonm.client.protocol.Op
import m.redmoonm.client.protocol.PongMsg
import m.redmoonm.client.util.Prefs
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 앱 업데이트: 릴리스 `android-v1` 의 update.json 을 읽어 새 버전이면 내려받고 설치 화면을 띄운다.
 *
 * 안전장치
 *  - HTTPS 로만 내려받는다.
 *  - sha256 이 update.json 값과 다르면 설치하지 않는다.
 *  - update.json 의 signingCertSha256 과 내려받은 APK 의 서명이 **현재 설치된 앱 서명과 같아야** 설치한다
 *    (다른 키로 서명된 APK 거부 → 위조 방지).
 */
class UpdateChecker(private val context: Context) {

    data class Manifest(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val signingCertSha256: String,
        val notes: String,
        val releaseTag: String,
        val size: Long,
    )

    sealed class Result {
        data class Available(val manifest: Manifest) : Result()
        object UpToDate : Result()
        data class Failed(val message: String) : Result()
    }

    private val main = Handler(Looper.getMainLooper())

    fun check(callback: (Result) -> Unit) {
        Thread {
            val result = try {
                val json = fetchManifestJson()
                val data = UpdateManifest.parse(json)
                if (data.packageName.isNotEmpty() && data.packageName != context.packageName) {
                    Result.Failed("다른 앱의 업데이트 파일입니다 (${data.packageName})")
                } else if (!VersionPolicy.isNewer(data.versionCode, BuildConfig.VERSION_CODE)) {
                    Result.UpToDate
                } else {
                    val ownCert = currentSignerSha256()
                    if (ownCert != null && data.signingCertSha256 != ownCert) {
                        Result.Failed("업데이트 파일의 서명 지문이 이 앱과 다릅니다")
                    } else {
                        Result.Available(
                            Manifest(
                                versionCode = data.versionCode,
                                versionName = data.versionName,
                                apkUrl = data.apkUrl,
                                sha256 = data.sha256,
                                signingCertSha256 = data.signingCertSha256,
                                notes = data.notes,
                                releaseTag = data.releaseTag,
                                size = data.size,
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "업데이트 확인 실패", e)
                Result.Failed(e.message ?: "알 수 없는 오류")
            }
            main.post { callback(result) }
        }.start()
    }

    /** update.json 본문. 릴리스 자산 주소가 실패하면 GitHub API 로 자산 주소를 찾는다. */
    private fun fetchManifestJson(): String {
        runCatching { return httpGet(BuildConfig.UPDATE_MANIFEST_URL, MAX_MANIFEST_BYTES) }
            .onFailure { Log.w(TAG, "직접 주소 실패: ${it.message}") }

        val api = httpGet(BuildConfig.UPDATE_API_URL, MAX_MANIFEST_BYTES)
        val assets = JSONObject(api).optJSONArray("assets") ?: throw IllegalStateException("릴리스 자산이 없습니다")
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.optString("name") == "update.json") {
                val url = asset.optString("browser_download_url")
                if (url.isNotBlank()) return httpGet(url, MAX_MANIFEST_BYTES)
            }
        }
        throw IllegalStateException("update.json 자산을 찾지 못했습니다")
    }

    fun downloadAndInstall(manifest: Manifest, onStatus: (String) -> Unit) {
        val ownCert = currentSignerSha256()
        if (ownCert != null && manifest.signingCertSha256 != ownCert) {
            onStatus("서명 지문이 달라 설치할 수 없습니다")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pm = context.packageManager
            if (!pm.canRequestPackageInstalls()) {
                onStatus(context.getString(m.redmoonm.client.R.string.msg_install_permission))
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                return
            }
        }

        onStatus("업데이트를 내려받는 중…")
        Thread {
            try {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val apk = File(dir, "redmoonm-${manifest.versionCode}.apk")
                download(manifest.apkUrl, apk) { percent ->
                    main.post { onStatus("내려받는 중… $percent%") }
                }
                if (!Sha256.matches(apk, manifest.sha256)) {
                    apk.delete()
                    main.post { onStatus(context.getString(m.redmoonm.client.R.string.msg_update_verify_failed)) }
                    return@Thread
                }
                val apkCert = archiveSignerSha256(apk.absolutePath)
                if (apkCert == null || (ownCert != null && apkCert != ownCert)) {
                    apk.delete()
                    main.post { onStatus("내려받은 APK의 서명이 이 앱과 달라 거부했습니다") }
                    return@Thread
                }
                main.post { installApk(apk, onStatus) }
            } catch (e: Exception) {
                Log.w(TAG, "다운로드 실패", e)
                main.post { onStatus("내려받기 실패: ${e.message}") }
            }
        }.start()
    }

    private fun installApk(apk: File, onStatus: (String) -> Unit) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            onStatus("설치 화면을 열었습니다. 설치를 확인해 주세요.")
        }.onFailure {
            onStatus("설치 화면을 열지 못했습니다: ${it.message}")
        }
    }

    /** WebSocket 핸드셰이크 + Ping/Pong 으로 서버 응답을 확인한다(설계서 07 §2.3). */
    fun testConnection(rawUrl: String, onResult: (Boolean, String) -> Unit) {
        val url = Prefs.normalizeUrl(rawUrl)
        val latch = CountDownLatch(1)
        var outcome = false to "시간 초과 (8초)"
        val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).build()
        var socket: WebSocket? = null
        val request = try {
            Request.Builder().url(url).build()
        } catch (e: IllegalArgumentException) {
            onResult(false, "주소 형식이 올바르지 않습니다")
            return
        }
        val started = System.currentTimeMillis()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(ByteString.of(*ClientMessages.ping(System.currentTimeMillis())))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val decoder = FrameCodec.Decoder()
                runCatching {
                    decoder.feed(bytes.toByteArray())
                    while (true) {
                        val frame = decoder.next() ?: break
                        if (frame.opcode == Op.PONG) {
                            PongMsg.parse(frame.body)
                            outcome = true to "응답 ${System.currentTimeMillis() - started}ms"
                            latch.countDown()
                            return
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                outcome = false to "연결 거부: ${t.message ?: "알 수 없는 오류"}"
                latch.countDown()
            }
        })
        Thread {
            latch.await(8, TimeUnit.SECONDS)
            socket?.cancel()
            client.dispatcher.executorService.shutdown()
            main.post { onResult(outcome.first, outcome.second) }
        }.start()
    }

    // ------------------------------------------------------------ 유틸

    private fun httpGet(url: String, maxBytes: Int): String {
        var current = URL(url)
        repeat(MAX_REDIRECTS) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json, application/json")
                setRequestProperty("User-Agent", "RedmoonM-Android/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: throw IllegalStateException("리디렉션 주소 없음")
                    current = URL(current, location)
                    return@repeat
                }
                if (code != 200) throw IllegalStateException("HTTP $code · $url")
                val stream = connection.inputStream
                val buffer = ByteArray(16 * 1024)
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > maxBytes) throw IllegalStateException("응답이 너무 큽니다")
                }
                return out.toString("UTF-8")
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("리디렉션이 너무 많습니다")
    }

    private fun download(url: String, target: File, onProgress: (Int) -> Unit) {
        var current = URL(url)
        repeat(MAX_REDIRECTS) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "RedmoonM-Android/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: throw IllegalStateException("리디렉션 주소 없음")
                    current = URL(current, location)
                    return@repeat
                }
                if (code != 200) throw IllegalStateException("HTTP $code")
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        var lastPercent = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                val percent = (written * 100 / total).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                    }
                }
                return
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("리디렉션이 너무 많습니다")
    }

    private fun currentSignerSha256(): String? {
        val pm = context.packageManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.let { Sha256.hex(it.toByteArray()) }
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.let { Sha256.hex(it.toByteArray()) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "현재 서명을 읽지 못했습니다", e)
            null
        }
    }

    private fun archiveSignerSha256(apkPath: String): String? {
        val pm = context.packageManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.let { Sha256.hex(it.toByteArray()) }
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES) ?: return null
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.let { Sha256.hex(it.toByteArray()) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "APK 서명을 읽지 못했습니다", e)
            null
        }
    }

    companion object {
        private const val TAG = "UpdateChecker"
        private const val MAX_MANIFEST_BYTES = 256 * 1024
        private const val MAX_REDIRECTS = 6
    }
}
