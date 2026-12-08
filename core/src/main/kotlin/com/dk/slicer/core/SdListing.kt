package com.dk.slicer.core

import java.util.Locale
import kotlin.math.abs

/**
 * SD card file listing returned by the ESP3D web server, and the post-upload check built on it.
 *
 * ESP3DLib 1.x (Marlin `ESP3D_WIFISUPPORT`, MKS TinyBee): `GET /upload?path=/`
 *   (handle_direct_SDFileList in src/web_server.cpp) answers
 *   `{"files":[{"name":"CUBE.GCO","shortname":"CUBE.GCO","size":"12.34 KB","datetime":""},…],
 *     "path":"/","total":"…","used":"…","occupation":"…","mode":"direct","status":"Ok"}`.
 *   Directories have `"size":"-1"`. Sizes are formatted by `formatBytes`: `"<n> B"` below 1 KiB,
 *   otherwise 2 decimals of KB / MB / GB (1024-based). After a failed upload `status` is
 *   `"Upload failed"`; without card it is `{"status":"No SD Card"}`.
 * ESP3D 3.x: `GET /sdfiles?path=/` (handleSDFileList), same shape, `status` "ok".
 */
data class SdEntry(val name: String, val shortName: String, val sizeText: String, val isDir: Boolean)

data class SdListing(val entries: List<SdEntry>, val status: String, val hasFileArray: Boolean)

class ListingFormatException(msg: String) : Exception(msg)

/** Size as reported by the board: estimated byte count and how far off it may be due to rounding. */
data class ReportedSize(val bytes: Long, val tolerance: Long)

sealed class UploadVerification {
    /** File is on the card with the expected (or rounding-equivalent) size. */
    data class Verified(val entry: SdEntry) : UploadVerification()
    /** File is not in the listing (TinyBee "100% but nothing on SD" bug) or the board says the upload failed. */
    data class Missing(val reason: String) : UploadVerification()
    /** File is there but its size does not match what we sent. */
    data class WrongSize(val entry: SdEntry, val expected: Long, val reported: ReportedSize?) : UploadVerification()
    /** The listing could not be used (no card info, unparseable size, odd JSON): we cannot tell. */
    data class Unverifiable(val reason: String) : UploadVerification()
}

object SdListingParser {

    fun parse(json: String): SdListing {
        val root = try { MiniJson(json).parseRoot() } catch (e: ListingFormatException) { throw e }
            catch (e: Exception) { throw ListingFormatException("JSON 오류: ${e.message}") }
        if (root !is Map<*, *>) throw ListingFormatException("JSON 객체가 아닙니다")
        val status = (root["status"] as? String)?.trim() ?: ""
        val files = root["files"]
        val entries = mutableListOf<SdEntry>()
        if (files is List<*>) {
            for (f in files) {
                if (f !is Map<*, *>) continue
                val name = anyToString(f["name"]).trim()
                val shortName = anyToString(f["shortname"]).trim().ifEmpty { name }
                val size = anyToString(f["size"]).trim()
                if (name.isEmpty() && shortName.isEmpty()) continue
                entries += SdEntry(name.ifEmpty { shortName }, shortName, size, size == "-1")
            }
        }
        return SdListing(entries, status, files is List<*>)
    }

    private fun anyToString(v: Any?): String = when (v) {
        null -> ""
        is Double -> if (v == Math.floor(v) && abs(v) < 1e15) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    /**
     * "123 B" → exact; "12.34 KB" / "1.23 MB" / "0.50 GB" → value × 1024ⁿ with a tolerance of
     * 0.01 unit (the board prints 2 decimals); a bare number is taken as bytes.
     * Returns null for anything else (e.g. "-1" for directories).
     */
    fun parseSize(text: String): ReportedSize? {
        val t = text.trim().replace(',', '.')
        val m = Regex("""^(\d+(?:\.\d+)?)\s*([KMGT]?i?B|bytes?)?$""", RegexOption.IGNORE_CASE).find(t) ?: return null
        val num = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].uppercase(Locale.US).replace("I", "")
        val mult = when (unit) {
            "", "B", "BYTE", "BYTES" -> 1.0
            "KB" -> 1024.0
            "MB" -> 1024.0 * 1024
            "GB" -> 1024.0 * 1024 * 1024
            "TB" -> 1024.0 * 1024 * 1024 * 1024
            else -> return null
        }
        val bytes = Math.round(num * mult)
        val decimals = m.groupValues[1].substringAfter('.', "").length
        val tol = if (mult == 1.0 && decimals == 0) 0L else Math.ceil(mult * Math.pow(10.0, -decimals.toDouble())).toLong()
        return ReportedSize(bytes, tol)
    }

    private fun baseName(n: String) = n.trim().substringAfterLast('/').uppercase(Locale.US)

    /**
     * Checks that [dosName] (e.g. "CUBE.GCO" or "/CUBE.GCO") is in [listing] with roughly [expectedSize] bytes.
     */
    fun verify(listing: SdListing, dosName: String, expectedSize: Long): UploadVerification {
        val want = baseName(dosName)
        val st = listing.status.lowercase(Locale.US)
        if (st.contains("upload failed") || st.contains("failed")) return UploadVerification.Missing("보드가 업로드 실패를 보고했습니다 (${listing.status})")
        if (st.contains("no sd") || st.contains("sd error")) return UploadVerification.Missing("보드가 SD카드를 찾지 못했습니다 (${listing.status})")
        val hit = listing.entries.firstOrNull { !it.isDir && (baseName(it.name) == want || baseName(it.shortName) == want) }
        if (hit == null) {
            if (!listing.hasFileArray) return UploadVerification.Unverifiable("파일 목록이 비어 있는 응답입니다 (${listing.status.ifEmpty { "상태 없음" }})")
            return UploadVerification.Missing("SD카드 목록(${listing.entries.size}개 항목)에 $want 파일이 없습니다")
        }
        val rep = parseSize(hit.sizeText) ?: return UploadVerification.Unverifiable("보드가 알려준 크기(\"${hit.sizeText}\")를 해석할 수 없습니다")
        if (expectedSize > 0 && rep.bytes == 0L) return UploadVerification.WrongSize(hit, expectedSize, rep)
        return if (abs(rep.bytes - expectedSize) <= rep.tolerance) UploadVerification.Verified(hit)
        else UploadVerification.WrongSize(hit, expectedSize, rep)
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.2f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / 1024.0 / 1024.0)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    }
}

/** Minimal JSON reader (objects, arrays, strings, numbers, booleans, null) – enough for ESP3D replies. */
internal class MiniJson(private val s: String) {
    private var i = 0

    fun parseRoot(): Any? {
        skipWs()
        val v = value()
        skipWs()
        if (i != s.length) throw ListingFormatException("JSON 뒤에 불필요한 문자가 있습니다 (위치 $i)")
        return v
    }

    private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun fail(msg: String): Nothing = throw ListingFormatException("$msg (위치 $i)")

    private fun value(): Any? {
        skipWs()
        if (i >= s.length) fail("JSON이 중간에 끝났습니다")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> lit("true", true)
            'f' -> lit("false", false)
            'n' -> lit("null", null)
            else -> if (c == '-' || c.isDigit()) num() else fail("예상치 못한 문자 '$c'")
        }
    }

    private fun lit(word: String, v: Any?): Any? {
        if (!s.startsWith(word, i)) fail("잘못된 값")
        i += word.length
        return v
    }

    private fun num(): Double {
        val start = i
        if (s[i] == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
        return s.substring(start, i).toDoubleOrNull() ?: fail("잘못된 숫자")
    }

    private fun str(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail("문자열이 닫히지 않았습니다")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail("잘못된 이스케이프")
                    when (val e = s[i++]) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                        'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) fail("잘못된 \\u 이스케이프")
                            sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                        }
                        else -> sb.append(e)
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun arr(): List<Any?> {
        i++
        val out = mutableListOf<Any?>()
        skipWs()
        if (i < s.length && s[i] == ']') { i++; return out }
        while (true) {
            out += value()
            skipWs()
            if (i >= s.length) fail("배열이 닫히지 않았습니다")
            when (s[i++]) {
                ',' -> { skipWs(); if (i < s.length && s[i] == ']') { i++; return out } } // tolerate trailing comma
                ']' -> return out
                else -> fail("배열 구분자 오류")
            }
        }
    }

    private fun obj(): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        skipWs()
        if (i < s.length && s[i] == '}') { i++; return out }
        while (true) {
            skipWs()
            if (i >= s.length || s[i] != '"') fail("키가 필요합니다")
            val k = str()
            skipWs()
            if (i >= s.length || s[i] != ':') fail("':'가 필요합니다")
            i++
            out[k] = value()
            skipWs()
            if (i >= s.length) fail("객체가 닫히지 않았습니다")
            when (s[i++]) {
                ',' -> { skipWs(); if (i < s.length && s[i] == '}') { i++; return out } }
                '}' -> return out
                else -> fail("객체 구분자 오류")
            }
        }
    }
}
