package com.dk.slicer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.dk.slicer.core.Esp3d
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

class PrinterException(msg: String) : IOException(msg)

/**
 * Talks to the ESP3DLib web server on the MKS TinyBee.
 * All requests are bound to the Wi-Fi network: when the phone is connected to the board's
 * access point (no internet) Android would otherwise send traffic over mobile data.
 */
class PrinterClient(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private class WifiHandle(val network: Network?, val release: () -> Unit)

    @Suppress("DEPRECATION")
    private suspend fun acquireWifi(): WifiHandle {
        // 1) an already-connected Wi-Fi network
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return WifiHandle(n) {}
        }
        // 2) ask the system for a Wi-Fi network without the INTERNET requirement
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        var cb: ConnectivityManager.NetworkCallback? = null
        val net = withTimeoutOrNull(8000) {
            suspendCancellableCoroutine<Network> { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { if (cont.isActive) cont.resume(network) }
                }
                cb = callback
                cm.requestNetwork(req, callback)
            }
        }
        val release = { cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }; Unit }
        return WifiHandle(net, release)
    }

    private fun open(network: Network?, url: URL): HttpURLConnection =
        (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection

    private fun base(ip: String): String {
        val t = ip.trim().removePrefix("http://").removeSuffix("/")
        return "http://$t"
    }

    /** Sends a G-code or [ESPxxx] command; returns the response text. */
    suspend fun command(ip: String, cmd: String): String = withContext(Dispatchers.IO) {
        val h = acquireWifi()
        try { commandOn(h.network, ip, cmd) } finally { h.release() }
    }

    private fun commandOn(network: Network?, ip: String, cmd: String): String {
        val c = open(network, URL(base(ip) + Esp3d.commandQuery(cmd)))
        c.connectTimeout = 5000; c.readTimeout = 10000
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw PrinterException("HTTP $code: ${body.take(120)}")
            return body
        } finally { c.disconnect() }
    }

    /** Connection test: [ESP800] returns firmware info on ESP3D. */
    suspend fun test(ip: String): String = command(ip, "[ESP800]").trim().ifEmpty { "OK" }

    /**
     * Uploads [file] to the SD card as [dosName] (8.3). Tries [uploadPath] first, then the other
     * known ESP3D endpoint if the first returns 404. Optionally starts the print (M23 + M24).
     */
    suspend fun upload(
        ip: String,
        uploadPath: String,
        file: File,
        dosName: String,
        startPrint: Boolean,
        onProgress: (Float) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val h = acquireWifi()
        try {
            val sdPath = "/$dosName"
            val paths = listOf(uploadPath, if (uploadPath == Esp3d.UPLOAD_V1) Esp3d.UPLOAD_V3 else Esp3d.UPLOAD_V1).distinct()
            var lastErr: Exception? = null
            for (p in paths) {
                try {
                    val code = post(h.network, base(ip) + p + "?path=/", file, sdPath, onProgress)
                    if (code == 404) { lastErr = PrinterException("$p: 404"); continue }
                    if (code !in 200..299) throw PrinterException("업로드 실패 (HTTP $code)")
                    var msg = "업로드 완료: $sdPath ($p)"
                    if (startPrint) {
                        delay(800)
                        commandOn(h.network, ip, "M23 ${sdPath.lowercase()}")
                        delay(800)
                        commandOn(h.network, ip, "M24")
                        msg += " · 출력 시작"
                    }
                    return@withContext msg
                } catch (e: PrinterException) { throw e } catch (e: IOException) { lastErr = e; break }
            }
            throw PrinterException(
                if (h.network == null) "Wi-Fi 네트워크를 찾을 수 없습니다. 프린터 Wi-Fi(MARLIN_ESP)에 연결했는지 확인하세요."
                else "연결 실패: ${lastErr?.message ?: "알 수 없는 오류"}"
            )
        } finally { h.release() }
    }

    private suspend fun post(network: Network?, url: String, file: File, sdPath: String, onProgress: (Float) -> Unit): Int {
        val size = file.length()
        val mp = Esp3d.multipart(sdPath, size)
        val c = open(network, URL(url))
        c.connectTimeout = 6000
        c.readTimeout = 300_000 // the board writes to SD slowly
        c.doOutput = true
        c.requestMethod = "POST"
        c.useCaches = false
        c.setRequestProperty("Content-Type", mp.contentType)
        c.setRequestProperty("Connection", "close")
        c.setFixedLengthStreamingMode(mp.contentLength(size))
        try {
            c.outputStream.use { out ->
                out.write(mp.head)
                file.inputStream().use { inp ->
                    val buf = ByteArray(8192)
                    var sent = 0L
                    var lastP = -1
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r)
                        sent += r
                        val pct = (sent * 100 / size.coerceAtLeast(1)).toInt()
                        if (pct != lastP) { lastP = pct; onProgress(sent.toFloat() / size) }
                        coroutineContext.ensureActive()
                    }
                }
                out.write(mp.tail)
                out.flush()
            }
            val code = c.responseCode
            val body = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() }.getOrNull() ?: ""
            if (code in 200..299 && body.contains("failed", ignoreCase = true)) throw PrinterException("보드가 업로드를 거부했습니다: ${body.take(120)}")
            return code
        } finally { c.disconnect() }
    }
}
