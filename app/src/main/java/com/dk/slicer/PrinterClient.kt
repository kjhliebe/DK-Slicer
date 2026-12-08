package com.dk.slicer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.dk.slicer.core.Esp3d
import com.dk.slicer.core.ListingFormatException
import com.dk.slicer.core.SdListingParser
import com.dk.slicer.core.UploadVerification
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

/** Result of an upload whose bytes reached the board; what happened on the SD card afterwards. */
sealed class UploadOutcome {
    abstract val sdPath: String
    /** File confirmed in the SD listing with the expected size. [printStarted] if M23/M24 were sent. */
    data class Verified(override val sdPath: String, val sizeText: String, val printStarted: Boolean) : UploadOutcome()
    /** Listing says the file is missing or has the wrong size (or the board reported a failed upload). Print NOT started. */
    data class NotOnCard(override val sdPath: String, val detail: String) : UploadOutcome()
    /** The listing could not be fetched or understood, so the upload is unconfirmed. Print NOT started. */
    data class Unverified(override val sdPath: String, val detail: String) : UploadOutcome()
}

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
     * known ESP3D endpoint if the first returns 404. Then reads the SD listing back
     * ([Esp3d.listQuery]) and checks the file is there with the right size — the MKS TinyBee
     * (ESP3DLib 1.x) can report 100% while leaving nothing on the card. M23 + M24 are sent only
     * when [startPrint] is set AND that check passed.
     */
    suspend fun upload(
        ip: String,
        uploadPath: String,
        file: File,
        dosName: String,
        startPrint: Boolean,
        onProgress: (Float) -> Unit,
    ): UploadOutcome = withContext(Dispatchers.IO) {
        val h = acquireWifi()
        try {
            val sdPath = "/$dosName"
            val size = file.length()
            val paths = listOf(uploadPath, if (uploadPath == Esp3d.UPLOAD_V1) Esp3d.UPLOAD_V3 else Esp3d.UPLOAD_V1).distinct()
            var lastErr: Exception? = null
            for (p in paths) {
                val reply: PostReply
                try {
                    reply = post(h.network, base(ip) + p + "?path=/", file, sdPath, onProgress)
                } catch (e: PrinterException) { throw e } catch (e: IOException) { lastErr = e; break }
                if (reply.code == 404) { lastErr = PrinterException("$p: 404"); continue }
                if (reply.code !in 200..299) throw PrinterException("업로드 실패 (HTTP ${reply.code})")
                // ESP3D answers the POST with the listing JSON; its status is "Upload failed" when the board gave up.
                val postStatus = runCatching { SdListingParser.parse(reply.body).status }.getOrElse { reply.body }
                if (postStatus.contains("failed", ignoreCase = true))
                    return@withContext UploadOutcome.NotOnCard(sdPath, "보드가 업로드 실패를 알렸어요: ${postStatus.take(120)}")

                onProgress(1f)
                val outcome = verifyOnCard(h.network, ip, p, dosName, size)
                if (outcome is UploadOutcome.Verified && startPrint) {
                    startPrintOn(h.network, ip, sdPath)
                    return@withContext outcome.copy(printStarted = true)
                }
                return@withContext outcome
            }
            throw PrinterException(
                if (h.network == null) "Wi-Fi 네트워크를 찾을 수 없습니다. 프린터 Wi-Fi(MARLIN_ESP)에 연결했는지 확인하세요."
                else "연결 실패: ${lastErr?.message ?: "알 수 없는 오류"}"
            )
        } finally { h.release() }
    }

    /**
     * GET the SD listing and check [dosName]. A missing file is re-checked a couple of times
     * (the board may still be closing the file); a failing listing request is retried too.
     */
    private suspend fun verifyOnCard(network: Network?, ip: String, uploadPath: String, dosName: String, size: Long): UploadOutcome {
        val sdPath = "/$dosName"
        val url = base(ip) + Esp3d.listQuery(uploadPath)
        var last: UploadOutcome? = null
        for (attempt in 0 until 3) {
            delay(if (attempt == 0) 700L else 1500L)
            val body = try {
                getText(network, url)
            } catch (e: IOException) {
                last = UploadOutcome.Unverified(sdPath, "SD카드 파일 목록을 받지 못했어요 (${Esp3d.listQuery(uploadPath)}: ${e.message ?: e.javaClass.simpleName})")
                continue
            }
            val listing = try { SdListingParser.parse(body) } catch (e: ListingFormatException) {
                last = UploadOutcome.Unverified(sdPath, "보드가 보낸 파일 목록을 해석할 수 없어요 (${e.message}): ${body.take(80)}")
                continue
            }
            when (val v = SdListingParser.verify(listing, dosName, size)) {
                is UploadVerification.Verified -> return UploadOutcome.Verified(sdPath, v.entry.sizeText, false)
                is UploadVerification.WrongSize -> last = UploadOutcome.NotOnCard(sdPath,
                    "SD카드에 $dosName 파일은 있지만 크기가 달라요 (보드: ${v.entry.sizeText}, 보낸 파일: ${SdListingParser.formatBytes(v.expected)}).")
                is UploadVerification.Missing -> last = UploadOutcome.NotOnCard(sdPath, v.reason)
                is UploadVerification.Unverifiable -> last = UploadOutcome.Unverified(sdPath, v.reason)
            }
        }
        return last ?: UploadOutcome.Unverified(sdPath, "확인 결과가 없어요")
    }

    /** Starts printing a file already on the SD card (M23 + M24). */
    suspend fun startPrint(ip: String, sdPath: String) = withContext(Dispatchers.IO) {
        val h = acquireWifi()
        try { startPrintOn(h.network, ip, sdPath) } finally { h.release() }
    }

    private suspend fun startPrintOn(network: Network?, ip: String, sdPath: String) {
        delay(500)
        commandOn(network, ip, "M23 ${sdPath.lowercase()}")
        delay(800)
        commandOn(network, ip, "M24")
    }

    private fun getText(network: Network?, url: String): String {
        val c = open(network, URL(url))
        c.connectTimeout = 5000; c.readTimeout = 15000
        c.useCaches = false
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw PrinterException("HTTP $code ${body.take(80)}")
            return body
        } finally { c.disconnect() }
    }

    private class PostReply(val code: Int, val body: String)

    private suspend fun post(network: Network?, url: String, file: File, sdPath: String, onProgress: (Float) -> Unit): PostReply {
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
            return PostReply(code, body)
        } finally { c.disconnect() }
    }
}
