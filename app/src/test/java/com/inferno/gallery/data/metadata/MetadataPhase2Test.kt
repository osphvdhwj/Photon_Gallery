package com.inferno.gallery.data.metadata

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataPhase2Test {

    // ── Validation and diff ──────────────────────────────────────────────

    @Test
    fun ratingIsValidatedFromZeroToFive() {
        assertNull(MetadataValidation.validateRating(""))
        assertNull(MetadataValidation.validateRating("0"))
        assertNull(MetadataValidation.validateRating("5"))
        assertNotNull(MetadataValidation.validateRating("6"))
        assertNotNull(MetadataValidation.validateRating("-1"))
        assertNotNull(MetadataValidation.validateRating("3.5"))
        assertNotNull(MetadataValidation.validateRating("good"))
    }

    @Test
    fun keywordsAreLimitedAndParsed() {
        assertEquals(listOf("Sunset", "beach", "city"), MetadataKeywords.parse("Sunset, beach, Sunset ,\n city"))
        val tooMany = (0 until 65).joinToString(", ") { "tag$it" }
        assertTrue(MetadataValidation.validate(EditableMetadata(keywords = tooMany)).containsKey(MetadataField.KEYWORDS))
        val tooLong = "a".repeat(251)
        assertTrue(MetadataValidation.validate(EditableMetadata(keywords = tooLong)).containsKey(MetadataField.KEYWORDS))
        assertTrue(MetadataValidation.validate(EditableMetadata(keywords = "Sunset, beach")).isEmpty())
    }

    @Test
    fun iptcAndXmpFieldsHaveLimits() {
        assertTrue(MetadataValidation.validate(EditableMetadata(headline = "h".repeat(501))).containsKey(MetadataField.HEADLINE))
        assertTrue(MetadataValidation.validate(EditableMetadata(credit = "c".repeat(501))).containsKey(MetadataField.CREDIT))
        assertTrue(MetadataValidation.validate(EditableMetadata(source = "s".repeat(501))).containsKey(MetadataField.SOURCE))
        assertTrue(MetadataValidation.validate(EditableMetadata(label = "l".repeat(101))).containsKey(MetadataField.LABEL))
        assertTrue(MetadataValidation.validate(EditableMetadata(locationCity = "c".repeat(256))).containsKey(MetadataField.LOCATION_CITY))
        assertTrue(MetadataValidation.validate(EditableMetadata(rating = "9")).containsKey(MetadataField.RATING))
    }

    @Test
    fun diffIncludesNewFieldsAndNormalizesKeywords() {
        val original = EditableMetadata(keywords = "sunset, beach", rating = "3")
        val edited = original.copy(
            keywords = "sunset,  beach ",
            rating = "4",
            headline = "Evening",
            locationCity = "Paris",
            label = "Blue"
        )
        val diff = MetadataDiff.changedFields(original, edited)
        assertFalse(diff.containsKey(MetadataField.KEYWORDS))
        assertEquals(setOf(MetadataField.RATING, MetadataField.HEADLINE, MetadataField.LOCATION_CITY, MetadataField.LABEL), diff.keys)
    }

    @Test
    fun fieldGroupsPlaceIptcFieldsInIptcOrXmpSections() {
        assertEquals(MetadataFieldSection.BASIC, MetadataFieldGroups.sectionOf(MetadataField.HEADLINE))
        assertEquals(MetadataFieldSection.BASIC, MetadataFieldGroups.sectionOf(MetadataField.KEYWORDS))
        assertEquals(MetadataFieldSection.CREATOR_RIGHTS, MetadataFieldGroups.sectionOf(MetadataField.CREDIT))
        assertEquals(MetadataFieldSection.IPTC_LOCATION, MetadataFieldGroups.sectionOf(MetadataField.LOCATION_CITY))
        assertEquals(MetadataFieldSection.XMP, MetadataFieldGroups.sectionOf(MetadataField.RATING))
        assertEquals(MetadataFieldSection.GPS, MetadataFieldGroups.sectionOf(MetadataField.LATITUDE))
        assertTrue(MetadataFieldGroups.requiresIptcXmp(MetadataField.HEADLINE))
        assertTrue(MetadataFieldGroups.requiresIptcXmp(MetadataField.KEYWORDS))
        assertFalse(MetadataFieldGroups.requiresIptcXmp(MetadataField.TITLE))
        assertFalse(MetadataFieldGroups.requiresIptcXmp(MetadataField.CAPTURE_DATE))
    }

    // ── Format support audit ─────────────────────────────────────────────

    @Test
    fun formatAuditReportsHonestSupport() {
        val jpeg = MetadataFormatAudit.detect("image/jpeg", "photo.jpg")
        assertTrue(jpeg.exifWritable)
        assertTrue(jpeg.iptcXmpWritable)
        assertFalse(jpeg.videoMetadataWritable)

        val png = MetadataFormatAudit.detect("image/png", "photo.png")
        assertTrue(png.exifWritable)
        assertFalse(png.iptcXmpWritable)

        val webp = MetadataFormatAudit.detect("image/webp", "photo.webp")
        assertTrue(webp.exifWritable)
        assertFalse(webp.iptcXmpWritable)

        val heif = MetadataFormatAudit.detect("image/heic", "photo.heic")
        assertFalse(heif.exifWritable)
        assertFalse(heif.iptcXmpWritable)
        assertTrue(heif.canReadMetadata)

        val tiff = MetadataFormatAudit.detect("image/tiff", "scan.tif")
        assertFalse(tiff.writable)

        val raw = MetadataFormatAudit.detect("", "IMG_001.DNG")
        assertEquals("raw", raw.id)
        assertFalse(raw.writable)

        val video = MetadataFormatAudit.detect("video/mp4", "clip.mp4")
        assertEquals("video", video.id)
        assertFalse(video.writable)
        assertTrue(video.canReadMetadata)

        val unknown = MetadataFormatAudit.detect("application/pdf", "doc.pdf")
        assertEquals("unknown", unknown.id)
        assertFalse(unknown.writable)
    }

    @Test
    fun editorMimeHelpersMatchAudit() {
        assertTrue(MetadataEditorManager.isEditableMime("image/jpeg"))
        assertTrue(MetadataEditorManager.isEditableMime("image/png"))
        assertTrue(MetadataEditorManager.isEditableMime("image/webp"))
        assertFalse(MetadataEditorManager.isEditableMime("image/heic"))
        assertFalse(MetadataEditorManager.isEditableMime("video/mp4"))
        assertTrue(MetadataEditorManager.supportsIptcXmp("image/jpeg", "a.jpg"))
        assertFalse(MetadataEditorManager.supportsIptcXmp("image/png", "a.png"))
        assertFalse(MetadataEditorManager.supportsIptcXmp("video/mp4", "a.mp4"))
    }

    // ── Batch editing ────────────────────────────────────────────────────

    @Test
    fun batchEditOnlyChangesSelectedFields() {
        val original = EditableMetadata(
            title = "Keep title",
            comment = "Old description",
            creator = "Old creator",
            copyright = "Old copyright",
            keywords = "old, shared",
            rating = "1",
            label = "Old label"
        )
        val values = BatchMetadataValues(
            description = "New description",
            creator = "New creator",
            keywordsToAdd = "shared, fresh, FRESH",
            rating = "4",
            selected = setOf(BatchField.DESCRIPTION, BatchField.KEYWORDS_ADD, BatchField.RATING)
        )
        val result = BatchMetadataEditor.apply(original, values)
        assertEquals("Keep title", result.title)
        assertEquals("New description", result.comment)
        assertEquals("Old creator", result.creator)
        assertEquals("Old copyright", result.copyright)
        assertEquals("old, shared, fresh", result.keywords)
        assertEquals("4", result.rating)
        assertEquals("Old label", result.label)
        assertTrue(BatchMetadataEditor.changesFile(original, values))
    }

    @Test
    fun batchEditDoesNotOverwriteKeywordsWhenNotSelected() {
        val original = EditableMetadata(keywords = "one, two")
        val values = BatchMetadataValues(keywordsToAdd = "three", selected = emptySet())
        assertEquals(original, BatchMetadataEditor.apply(original, values))
        assertFalse(BatchMetadataEditor.changesFile(original, values))
    }

    @Test
    fun batchValidationMatchesEditorRules() {
        assertTrue(BatchMetadataEditor.validate(BatchMetadataValues(rating = "5", selected = setOf(BatchField.RATING))).isEmpty())
        assertTrue(BatchMetadataEditor.validate(BatchMetadataValues(rating = "7", selected = setOf(BatchField.RATING))).containsKey(BatchField.RATING))
        assertTrue(BatchMetadataEditor.validate(BatchMetadataValues(label = "x".repeat(101), selected = setOf(BatchField.LABEL))).containsKey(BatchField.LABEL))
        assertTrue(BatchMetadataEditor.validate(BatchMetadataValues(description = "d".repeat(4001), selected = setOf(BatchField.DESCRIPTION))).containsKey(BatchField.DESCRIPTION))
    }

    @Test
    fun batchOutputNamesAndExtensions() {
        assertEquals("photo_edited.jpg", BatchMetadataEditor.copyFileName("photo.jpg"))
        assertEquals("noext_edited.jpg", BatchMetadataEditor.copyFileName("noext"))
        assertEquals("jpg", BatchMetadataEditor.outputExtension("image/jpeg", "photo.jpg"))
        assertEquals("png", BatchMetadataEditor.outputExtension("image/png", "photo.png"))
        assertEquals("webp", BatchMetadataEditor.outputExtension("image/webp", "photo.webp"))
        assertNull(BatchMetadataEditor.outputExtension("application/pdf", "doc.pdf"))
        assertNull(BatchMetadataEditor.outputExtension("video/mp4", "clip.mp4"))
    }

    // ── JPEG IPTC/XMP writer ─────────────────────────────────────────────

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(marker)
        out.write((payload.size + 2) shr 8)
        out.write((payload.size + 2) and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private fun minimalJpeg(vararg extraSegments: ByteArray): ByteArray {
        val app0Payload = byteArrayOf(
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
            1, 1, 0, 0, 1, 0, 1, 0, 0
        )
        val out = ByteArrayOutputStream()
        out.write(0xFF)
        out.write(0xD8)
        out.write(segment(0xE0, app0Payload))
        extraSegments.forEach { out.write(it) }
        // SOS header + dummy scan data + EOI.
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        out.write(byteArrayOf(0x12, 0x34, 0x56, 0x78, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun fullData() = IptcXmpData(
        title = "Café 東京",
        description = "A long description with symbols & <tags>",
        creator = "Alex Example",
        copyright = "© 2026 Alex",
        headline = "Evening at the pier",
        keywords = listOf("sunset", "beach", "café"),
        credit = "Photo Desk",
        source = "Camera Roll",
        city = "Paris",
        sublocation = "Seine",
        country = "France",
        rating = "4",
        label = "Blue"
    )

    @Test
    fun jpegIptcXmpRoundTripPreservesAllFields() {
        val original = minimalJpeg()
        val written = JpegIptcXmp.write(original, fullData())
        // Scan data is untouched and comes after the metadata segments.
        val tailIndex = written.size - 6
        assertEquals(0x12, written[tailIndex].toInt() and 0xFF)
        assertEquals(0xFF, written[tailIndex + 4].toInt() and 0xFF)
        assertEquals(0xD9, written[tailIndex + 5].toInt() and 0xFF)
        // SOI intact.
        assertEquals(0xFF, written[0].toInt() and 0xFF)
        assertEquals(0xD8, written[1].toInt() and 0xFF)

        val result = JpegIptcXmp.read(written)
        assertTrue(result.hasIptcSegment)
        assertTrue(result.hasXmpSegment)
        assertTrue(result.iptcValid)
        assertTrue(result.xmpValid)
        assertFalse(result.damaged)
        assertEquals(fullData(), result.data)
    }

    @Test
    fun jpegIptcXmpCanClearFields() {
        val written = JpegIptcXmp.write(minimalJpeg(), fullData())
        val cleared = JpegIptcXmp.write(written, IptcXmpData())
        val result = JpegIptcXmp.read(cleared)
        assertEquals(IptcXmpData(), result.data)
    }

    @Test
    fun unmodifiedXmpPropertiesArePreserved() {
        val existingXmp = """
            <?xpacket begin="&#xFEFF;" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about="" xmlns:foo="urn:example:custom" xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <foo:Custom xmlns:foo="urn:example:custom">keep-me</foo:Custom>
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Old title</rdf:li></rdf:Alt></dc:title>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent()
        val xmpPayload = "http://ns.adobe.com/xap/1.0/".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + existingXmp.toByteArray(Charsets.UTF_8)
        val jpeg = minimalJpeg(segment(0xE1, xmpPayload))
        val written = JpegIptcXmp.write(jpeg, fullData())
        val text = String(written, Charsets.ISO_8859_1)
        assertTrue(text.contains("urn:example:custom"))
        assertTrue(text.contains("keep-me"))
        assertFalse(text.contains("Old title"))
        assertEquals(fullData(), JpegIptcXmp.read(written).data)
    }

    @Test
    fun unrelatedPhotoshopResourcesArePreserved() {
        val customData = byteArrayOf(0x00, 0x00, 0x00, 0x48, 0x00, 0x00, 0x00, 0x01)
        val resource = ByteArrayOutputStream().apply {
            write("8BIM".toByteArray(Charsets.US_ASCII))
            write(0x03)
            write(0xED)
            write(0)
            write(0)
            write(byteArrayOf(0, 0, 0, customData.size.toByte()))
            write(customData)
        }.toByteArray()
        val psPayload = "Photoshop 3.0".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + resource
        val jpeg = minimalJpeg(segment(0xED, psPayload))
        val written = JpegIptcXmp.write(jpeg, fullData())
        val result = JpegIptcXmp.read(written)
        assertEquals(fullData(), result.data)
        // The custom 8BIM resource bytes are still in the output.
        val index = indexOfSubsequence(written, byteArrayOf(0x38, 0x42, 0x49, 0x4D, 0x03, 0xED.toByte()))
        assertTrue("Custom Photoshop resource missing", index >= 0)
    }

    @Test
    fun damagedXmpIsNotOverwritten() {
        val brokenXmp = "http://ns.adobe.com/xap/1.0/".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0) + "<x:xmpmeta><rdf:RDF><unclosed></x:xmpmeta>".toByteArray(Charsets.UTF_8)
        val jpeg = minimalJpeg(segment(0xE1, brokenXmp))
        val read = JpegIptcXmp.read(jpeg)
        assertTrue(read.hasXmpSegment)
        assertFalse(read.xmpValid)
        assertTrue(read.damaged)
        var threw = false
        try {
            JpegIptcXmp.write(jpeg, fullData())
        } catch (e: JpegMetadataException) {
            threw = true
        }
        assertTrue("Damaged XMP must not be overwritten", threw)
    }

    @Test
    fun nonJpegBytesAreRejectedByWriterAndReadSafely() {
        val notJpeg = "hello world".toByteArray()
        assertEquals(IptcXmpReadResult(), JpegIptcXmp.read(notJpeg))
        var threw = false
        try {
            JpegIptcXmp.write(notJpeg, fullData())
        } catch (e: JpegMetadataException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun veryLargeXmpPacketIsRejected() {
        val huge = fullData().copy(keywords = (0 until 100).map { "k".repeat(1000) + it })
        val jpeg = minimalJpeg()
        var threw = false
        try {
            JpegIptcXmp.write(jpeg, huge)
        } catch (e: JpegMetadataException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun repeatedWritesReplaceSegmentsInsteadOfDuplicating() {
        val first = JpegIptcXmp.write(minimalJpeg(), fullData())
        val second = JpegIptcXmp.write(first, fullData().copy(title = "Second"))
        val countApp1 = countMarker(second, 0xE1, "http://ns.adobe.com/xap/1.0/".toByteArray(Charsets.US_ASCII))
        val countApp13 = countMarker(second, 0xED, "Photoshop 3.0".toByteArray(Charsets.US_ASCII))
        assertEquals(1, countApp1)
        assertEquals(1, countApp13)
        assertEquals("Second", JpegIptcXmp.read(second).data.title)
    }

    private fun indexOfSubsequence(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun countMarker(bytes: ByteArray, marker: Int, header: ByteArray): Int {
        var count = 0
        var pos = 2
        while (pos + 3 < bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) break
            val m = bytes[pos + 1].toInt() and 0xFF
            if (m == 0xDA || m == 0xD9) break
            val length = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            if (m == marker) {
                val start = pos + 4
                if (length - 2 >= header.size) {
                    var match = true
                    for (i in header.indices) {
                        if (bytes[start + i] != header[i]) {
                            match = false
                            break
                        }
                    }
                    if (match) count++
                }
            }
            pos += 2 + length
        }
        return count
    }
}
