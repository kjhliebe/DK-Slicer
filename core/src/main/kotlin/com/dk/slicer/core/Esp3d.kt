package com.dk.slicer.core

import java.io.OutputStream
import java.util.Locale

/**
 * Helpers for the ESP3DLib web server used by Marlin's ESP3D_WIFISUPPORT (MKS TinyBee).
 *
 * ESP3DLib 1.x (bundled with Marlin 2.x): SD upload = POST multipart to `/upload`
 * (handler SDFile_direct_upload). The multipart *filename* becomes the SD path and is
 * converted to an 8.3 name by the board, so we generate a valid 8.3 name ourselves.
 * An optional field `<filename>S` carries the size for verification.
 * ESP3D 3.x uses `/sdfiles` with the same fields (`path`, `myfile[]`, `<name>S`).
 * G-code commands: GET `/command?commandText=...` (1.x) or `/command?cmd=...` (3.x).
 */
object Esp3d {
    const val UPLOAD_V1 = "/upload"
    const val UPLOAD_V3 = "/sdfiles"

    /**
     * SD listing query for the endpoint that accepted the upload: ESP3DLib 1.x serves the listing
     * from the same `/upload` URL (GET, handle_direct_SDFileList); ESP3D 3.x from `/sdfiles`
     * (on 3.x `/upload` is the MKS-module handler, not a listing).
     */
    fun listQuery(uploadPath: String): String =
        (if (uploadPath == UPLOAD_V3) UPLOAD_V3 else UPLOAD_V1) + "?path=/"

    /** 8.3 upper-case file name with .GCO extension, e.g. "CUBE20MM.GCO". */
    fun dosName(base: String): String {
        val cleaned = base.substringBeforeLast('.').uppercase(Locale.US)
            .map { if (it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-') it else '_' }
            .joinToString("").trim('_').replace(Regex("_+"), "_")
        val stem = cleaned.ifEmpty { "DKPRINT" }.take(8)
        return "$stem.GCO"
    }

    class Multipart(val boundary: String, val head: ByteArray, val tail: ByteArray) {
        fun contentLength(fileSize: Long) = head.size + fileSize + tail.size
        val contentType get() = "multipart/form-data; boundary=$boundary"
    }

    /** Builds the multipart envelope around the file bytes (streamed separately). */
    fun multipart(sdPath: String, fileSize: Long, boundary: String = "----DKSlicer" + System.nanoTime()): Multipart {
        val crlf = "\r\n"
        val sb = StringBuilder()
        fun field(name: String, value: String) {
            sb.append("--").append(boundary).append(crlf)
            sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"").append(crlf).append(crlf)
            sb.append(value).append(crlf)
        }
        field("path", "/")
        field(sdPath + "S", fileSize.toString())
        sb.append("--").append(boundary).append(crlf)
        sb.append("Content-Disposition: form-data; name=\"myfile[]\"; filename=\"").append(sdPath).append("\"").append(crlf)
        sb.append("Content-Type: application/octet-stream").append(crlf).append(crlf)
        val tail = "$crlf--$boundary--$crlf"
        return Multipart(boundary, sb.toString().toByteArray(Charsets.UTF_8), tail.toByteArray(Charsets.UTF_8))
    }

    fun commandQuery(cmd: String): String {
        val enc = java.net.URLEncoder.encode(cmd, "UTF-8").replace("+", "%20")
        return "/command?commandText=$enc&cmd=$enc"
    }

    fun writeAll(out: OutputStream, mp: Multipart, body: (OutputStream) -> Unit) {
        out.write(mp.head); body(out); out.write(mp.tail)
    }
}
