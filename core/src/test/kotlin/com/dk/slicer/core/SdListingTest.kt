package com.dk.slicer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SdListingTest {

    // Shape produced by ESP3DLib 1.x handle_direct_SDFileList (GET /upload?path=/).
    private val v1Listing = """
        {"files":[{"name":"CUBE20MM.GCO","shortname":"CUBE20MM.GCO","size":"1.21 MB","datetime":""},
        {"name":"BENCHY.GCO","shortname":"BENCHY.GCO","size":"512 B","datetime":""},
        {"name":"OLD","shortname":"OLD","size":"-1","datetime":""},
        {"name":"TEST.GCO","shortname":"TEST.GCO","size":"12.34 KB","datetime":""}],
        "path":"/","total":"7.40 GB","used":"12.00 MB","occupation":"1","mode":"direct","status":"Ok"}
    """.trimIndent()

    // ESP3D 3.x handleSDFileList (GET /sdfiles?path=/): long name + shortname, status first.
    private val v3Listing = """{"files":[{"name":"Cube 20mm.gcode","shortname":"CUBE20~1.GCO","size":"3.50 KB","time":"2024-01-02 03:04:05"}],"path":"/","occupation":"1","status":"ok","total":"7.40 GB","used":"1.00 MB"}"""

    @Test fun parsesV1Listing() {
        val l = SdListingParser.parse(v1Listing)
        assertEquals("Ok", l.status)
        assertEquals(4, l.entries.size)
        assertEquals("CUBE20MM.GCO", l.entries[0].name)
        assertEquals("1.21 MB", l.entries[0].sizeText)
        assertTrue(l.entries[2].isDir)
        assertFalse(l.entries[3].isDir)
    }

    @Test fun parsesV3ListingWithShortName() {
        val l = SdListingParser.parse(v3Listing)
        assertEquals("ok", l.status)
        assertEquals("CUBE20~1.GCO", l.entries.single().shortName)
        assertEquals("Cube 20mm.gcode", l.entries.single().name)
    }

    @Test fun parsesSizes() {
        assertEquals(ReportedSize(512, 0), SdListingParser.parseSize("512 B"))
        val kb = SdListingParser.parseSize("12.34 KB")!!
        assertEquals(12636L, kb.bytes) // 12.34 * 1024 = 12636.16
        assertEquals(11L, kb.tolerance)
        val mb = SdListingParser.parseSize("1.21 MB")!!
        assertEquals(1268777L, mb.bytes)
        assertEquals(10486L, mb.tolerance)
        assertEquals(ReportedSize(4096, 0), SdListingParser.parseSize("4096"))
        assertNull(SdListingParser.parseSize("-1"))
        assertNull(SdListingParser.parseSize("abc"))
    }

    @Test fun verifiedWhenNameAndExactBytesMatch() {
        val r = SdListingParser.verify(SdListingParser.parse(v1Listing), "/BENCHY.GCO", 512)
        assertTrue(r is UploadVerification.Verified)
    }

    @Test fun verifiedWithinRoundingForKbAndMb() {
        val l = SdListingParser.parse(v1Listing)
        // 12.34 KB is what formatBytes prints for 12632..12641 bytes
        assertTrue(SdListingParser.verify(l, "TEST.GCO", 12632) is UploadVerification.Verified)
        assertTrue(SdListingParser.verify(l, "test.gco", 12641) is UploadVerification.Verified)
        // 1.21 MB covers roughly 1263534..1273999 bytes
        assertTrue(SdListingParser.verify(l, "CUBE20MM.GCO", 1_270_000) is UploadVerification.Verified)
    }

    @Test fun wrongSizeWhenTruncated() {
        val l = SdListingParser.parse(v1Listing)
        val r = SdListingParser.verify(l, "TEST.GCO", 20_000)
        assertTrue(r is UploadVerification.WrongSize)
        assertEquals(20_000L, (r as UploadVerification.WrongSize).expected)
        assertTrue(SdListingParser.verify(l, "BENCHY.GCO", 513) is UploadVerification.WrongSize)
    }

    @Test fun zeroByteFileIsWrongSize() {
        val l = SdListingParser.parse("""{"files":[{"name":"PART.GCO","shortname":"PART.GCO","size":"0 B","datetime":""}],"path":"/","status":"Ok"}""")
        assertTrue(SdListingParser.verify(l, "PART.GCO", 345_678) is UploadVerification.WrongSize)
    }

    @Test fun missingWhenNotListed() {
        // the TinyBee bug: upload reported 100% but the card does not have the file
        val r = SdListingParser.verify(SdListingParser.parse(v1Listing), "NEWPART.GCO", 1000)
        assertTrue(r is UploadVerification.Missing)
    }

    @Test fun missingOnEmptyCard() {
        val l = SdListingParser.parse("""{"files":[],"path":"/","total":"7.40 GB","used":"0 B","occupation":"0","mode":"direct","status":"Ok"}""")
        assertTrue(SdListingParser.verify(l, "CUBE.GCO", 10) is UploadVerification.Missing)
    }

    @Test fun directoryWithSameNameDoesNotCount() {
        val l = SdListingParser.parse(v1Listing)
        assertTrue(SdListingParser.verify(l, "OLD", 0) is UploadVerification.Missing)
    }

    @Test fun uploadFailedStatusIsMissing() {
        val l = SdListingParser.parse("""{"files":[{"name":"CUBE.GCO","shortname":"CUBE.GCO","size":"1.00 KB","datetime":""}],"path":"/","status":"Upload failed"}""")
        assertTrue(SdListingParser.verify(l, "CUBE.GCO", 1024) is UploadVerification.Missing)
    }

    @Test fun noSdCardIsMissing() {
        val l = SdListingParser.parse("""{"status":"No SD Card"}""")
        assertTrue(SdListingParser.verify(l, "CUBE.GCO", 1024) is UploadVerification.Missing)
    }

    @Test fun replyWithoutFileArrayIsUnverifiable() {
        val l = SdListingParser.parse("""{"status":" / does not exist on SD Card"}""")
        assertTrue(SdListingParser.verify(l, "CUBE.GCO", 1024) is UploadVerification.Unverifiable)
    }

    @Test fun unparseableSizeIsUnverifiable() {
        val l = SdListingParser.parse("""{"files":[{"name":"CUBE.GCO","shortname":"CUBE.GCO","size":"??","datetime":""}],"status":"Ok"}""")
        assertTrue(SdListingParser.verify(l, "CUBE.GCO", 1024) is UploadVerification.Unverifiable)
    }

    @Test fun matchesV3ShortName() {
        val l = SdListingParser.parse(v3Listing)
        assertTrue(SdListingParser.verify(l, "/CUBE20~1.GCO", 3584) is UploadVerification.Verified)
    }

    @Test fun rejectsGarbage() {
        for (bad in listOf("", "<html>404</html>", "{\"files\":[", "{\"files\":[{\"name\":\"A\"}] trailing")) {
            try { SdListingParser.parse(bad); fail("should reject: $bad") } catch (e: ListingFormatException) { /* ok */ }
        }
    }

    @Test fun formatBytesMatchesBoard() {
        assertEquals("512 B", SdListingParser.formatBytes(512))
        assertEquals("12.34 KB", SdListingParser.formatBytes(12636))
        assertEquals("1.21 MB", SdListingParser.formatBytes(1_268_777))
    }

    @Test fun listQueryFollowsUploadEndpoint() {
        assertEquals("/upload?path=/", Esp3d.listQuery(Esp3d.UPLOAD_V1))
        assertEquals("/sdfiles?path=/", Esp3d.listQuery(Esp3d.UPLOAD_V3))
    }
}
