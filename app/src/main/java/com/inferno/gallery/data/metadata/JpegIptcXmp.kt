package com.inferno.gallery.data.metadata

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** Pure Kotlin/Java error for metadata writer problems. */
class JpegMetadataException(message: String) : Exception(message)

/** Keyword helpers shared by the editor, batch editor, and IPTC/XMP writer. */
object MetadataKeywords {
    private val SPLIT = Regex("[,\\n;]+")

    fun parse(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (part in value.split(SPLIT)) {
            val clean = part.trim()
            if (clean.isEmpty()) continue
            val key = clean.lowercase()
            if (seen.add(key)) out.add(clean)
        }
        return out
    }

    /** Joins keywords, trims them, and drops case-insensitive duplicates while keeping the first spelling. */
    fun join(values: List<String>): String = parse(values.joinToString(",")).joinToString(", ")
}

/** IPTC and XMP editable data. Shared EXIF/IPTC/XMP fields use one value. */
data class IptcXmpData(
    val title: String = "",
    val description: String = "",
    val creator: String = "",
    val copyright: String = "",
    val headline: String = "",
    val keywords: List<String> = emptyList(),
    val credit: String = "",
    val source: String = "",
    val city: String = "",
    val sublocation: String = "",
    val country: String = "",
    val rating: String = "",
    val label: String = ""
) {
    val hasIptcFields: Boolean
        get() = title.isNotBlank() || description.isNotBlank() || creator.isNotBlank() ||
            copyright.isNotBlank() || headline.isNotBlank() || keywords.isNotEmpty() ||
            credit.isNotBlank() || source.isNotBlank() || city.isNotBlank() ||
            sublocation.isNotBlank() || country.isNotBlank()

    val hasXmpFields: Boolean
        get() = hasIptcFields || rating.isNotBlank() || label.isNotBlank()

    companion object {
        fun from(edited: EditableMetadata): IptcXmpData = IptcXmpData(
            title = edited.title,
            description = edited.comment,
            creator = edited.creator,
            copyright = edited.copyright,
            headline = edited.headline,
            keywords = MetadataKeywords.parse(edited.keywords),
            credit = edited.credit,
            source = edited.source,
            city = edited.locationCity,
            sublocation = edited.locationSublocation,
            country = edited.locationCountry,
            rating = edited.rating,
            label = edited.label
        )
    }
}

data class IptcXmpReadResult(
    val data: IptcXmpData = IptcXmpData(),
    val hasIptcSegment: Boolean = false,
    val hasXmpSegment: Boolean = false,
    val iptcValid: Boolean = true,
    val xmpValid: Boolean = true
) {
    val damaged: Boolean get() = (hasIptcSegment && !iptcValid) || (hasXmpSegment && !xmpValid)
}

/**
 * Reads and writes IPTC-IIM (JPEG APP13 / Photoshop IRB 0x0404) and XMP (JPEG APP1)
 * without re-encoding image data. Unrelated JPEG segments, other Photoshop resources,
 * unknown IPTC datasets, and unmodified XMP properties are preserved.
 *
 * Only JPEG is written. PNG, WebP, HEIF, TIFF, RAW, and video never use this writer.
 */
object JpegIptcXmp {

    private const val NS_RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private const val NS_DC = "http://purl.org/dc/elements/1.1/"
    private const val NS_XMP = "http://ns.adobe.com/xap/1.0/"
    private const val NS_PHOTOSHOP = "http://ns.adobe.com/photoshop/1.0/"
    private const val NS_IPTC = "http://iptc.org/std/Iptc4xmpCore/1.0/xmlns/"
    private const val NS_X = "adobe:ns:meta/"
    private const val NS_XML = "http://www.w3.org/XML/1998/namespace"
    private const val NS_XMLNS = "http://www.w3.org/2000/xmlns/"

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/"
    private val XMP_HEADER_BYTES = XMP_HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
    private const val PHOTOSHOP_HEADER = "Photoshop 3.0"
    private val PHOTOSHOP_HEADER_BYTES = PHOTOSHOP_HEADER.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

    private const val IPTC_RESOURCE_ID = 0x0404

    private data class JpegSegment(val marker: Int, val payload: ByteArray, val raw: ByteArray)

    private data class ParsedJpeg(val segments: List<JpegSegment>, val tail: ByteArray)

    private data class IimDataset(val record: Int, val dataset: Int, val data: ByteArray)

    private data class PsResource(val id: Int, val raw: ByteArray)

    fun read(bytes: ByteArray): IptcXmpReadResult {
        val parsed = runCatching { parseJpeg(bytes) }.getOrElse { return IptcXmpReadResult() }
        var result = IptcXmpReadResult()

        val xmpSegment = parsed.segments.firstOrNull { segment ->
            segment.marker == 0xE1 && startsWith(segment.payload, XMP_HEADER_BYTES)
        }
        if (xmpSegment != null) {
            val xml = String(xmpSegment.payload, XMP_HEADER_BYTES.size, xmpSegment.payload.size - XMP_HEADER_BYTES.size, Charsets.UTF_8)
            val parsedXmp = runCatching { readXmpPacket(xml) }.getOrNull()
            result = result.copy(
                hasXmpSegment = true,
                xmpValid = parsedXmp != null,
                data = parsedXmp ?: result.data
            )
        }

        val psSegments = parsed.segments.filter { segment ->
            segment.marker == 0xED && startsWith(segment.payload, PHOTOSHOP_HEADER_BYTES)
        }
        if (psSegments.isNotEmpty()) {
            var iptcData: ByteArray? = null
            var damaged = false
            for (segment in psSegments) {
                val resources = runCatching { parsePsResources(segment.payload) }.getOrNull()
                if (resources == null) {
                    damaged = true
                    continue
                }
                val extracted = runCatching { extractIptcResource(segment.payload) }.getOrNull()
                if (extracted != null) iptcData = extracted
            }
            if (iptcData != null) {
                val datasets = runCatching { parseIim(iptcData) }.getOrNull()
                val iptcDataResult = datasets?.let { readIptcDatasets(it) }
                result = result.copy(
                    hasIptcSegment = true,
                    iptcValid = !damaged && datasets != null,
                    data = if (iptcDataResult != null) result.data.mergeIptcFallback(iptcDataResult) else result.data
                )
            } else if (damaged) {
                result = result.copy(hasIptcSegment = true, iptcValid = false)
            }
        }
        return result
    }

    /**
     * Returns new JPEG bytes with updated IPTC/XMP metadata. The scan data and all
     * unrelated segments are copied unchanged.
     */
    fun write(bytes: ByteArray, data: IptcXmpData): ByteArray {
        val parsed = parseJpeg(bytes)

        // ── Existing IPTC ──
        val oldPsSegments = parsed.segments.filter { segment ->
            segment.marker == 0xED && startsWith(segment.payload, PHOTOSHOP_HEADER_BYTES)
        }
        val preservedResources = ArrayList<PsResource>()
        var oldIptc: ByteArray? = null
        for (segment in oldPsSegments) {
            val resources = runCatching { parsePsResources(segment.payload) }
                .getOrElse { throw JpegMetadataException("Existing IPTC/Photoshop data in this JPEG is damaged and cannot be updated safely") }
            for (res in resources) {
                if (res.id == IPTC_RESOURCE_ID) {
                    oldIptc = extractResourceData(res.raw)
                } else {
                    preservedResources.add(res)
                }
            }
        }
        val preservedIim: List<IimDataset> = oldIptc?.let {
            runCatching { parseIim(it) }.getOrElse {
                throw JpegMetadataException("Existing IPTC data in this JPEG is damaged and cannot be updated safely")
            }
        } ?: emptyList()
        val existingUnknownDatasets = preservedIim.filterNot { (it.record == 1 && it.dataset == 90) || (it.record == 2 && it.dataset in MANAGED_IPTC_DATASETS) }
        val existingHasIptc = oldPsSegments.isNotEmpty() && oldIptc != null
        val hasOtherPsResources = preservedResources.isNotEmpty()

        // ── Existing XMP ──
        val oldXmpSegments = parsed.segments.filter { segment ->
            segment.marker == 0xE1 && startsWith(segment.payload, XMP_HEADER_BYTES)
        }
        val existingHasXmp = oldXmpSegments.isNotEmpty()
        var xmpDoc: Document? = null
        if (existingHasXmp) {
            val xml = String(
                oldXmpSegments.first().payload,
                XMP_HEADER_BYTES.size,
                oldXmpSegments.first().payload.size - XMP_HEADER_BYTES.size,
                Charsets.UTF_8
            )
            xmpDoc = runCatching { parseXmpDocument(xml) }.getOrElse {
                throw JpegMetadataException("Existing XMP data in this JPEG is damaged and cannot be updated safely")
            }
        }
        val shouldWriteIptc = data.hasIptcFields || existingHasIptc
        val shouldWriteXmp = data.hasXmpFields || existingHasXmp

        // Keep every segment except old XMP and old Photoshop APP13 segments.
        val preservedSegments = parsed.segments.filterNot { segment ->
            (segment.marker == 0xE1 && startsWith(segment.payload, XMP_HEADER_BYTES)) ||
                (segment.marker == 0xED && startsWith(segment.payload, PHOTOSHOP_HEADER_BYTES))
        }

        val newSegments = ArrayList<JpegSegment>()
        // Leading JFIF APP0 segments should stay first.
        var insertAt = 0
        while (insertAt < preservedSegments.size &&
            preservedSegments[insertAt].marker == 0xE0 &&
            preservedSegments[insertAt].payload.size >= 14 &&
            String(preservedSegments[insertAt].payload, 0, 4, Charsets.US_ASCII) == "JFIF"
        ) {
            newSegments.add(preservedSegments[insertAt])
            insertAt++
        }

        if (shouldWriteXmp) {
            val doc = xmpDoc ?: newXmpDocument()
            applyXmp(doc, data)
            val xml = serializeXmp(doc)
            val payload = XMP_HEADER_BYTES + xml.toByteArray(Charsets.UTF_8)
            if (payload.size > 65533) {
                throw JpegMetadataException("XMP data is too large for a JPEG metadata segment")
            }
            newSegments.add(buildSegment(0xE1, payload))
        }

        if (shouldWriteIptc || hasOtherPsResources) {
            val out = ByteArrayOutputStream()
            out.write(PHOTOSHOP_HEADER_BYTES)
            for (res in preservedResources) out.write(res.raw)
            if (shouldWriteIptc) {
                val iim = buildIim(existingUnknownDatasets, data)
                val resource = buildPsResource(IPTC_RESOURCE_ID, iim)
                out.write(resource)
                val payload = out.toByteArray()
                if (payload.size > 65533) {
                    throw JpegMetadataException("IPTC data is too large for a JPEG metadata segment")
                }
                newSegments.add(buildSegment(0xED, payload))
            } else if (hasOtherPsResources) {
                newSegments.add(buildSegment(0xED, out.toByteArray()))
            }
        }

        for (i in insertAt until preservedSegments.size) {
            newSegments.add(preservedSegments[i])
        }

        val output = ByteArrayOutputStream(bytes.size + 512)
        output.write(0xFF)
        output.write(0xD8)
        for (segment in newSegments) output.write(segment.raw)
        output.write(parsed.tail)
        return output.toByteArray()
    }

    private val MANAGED_IPTC_DATASETS = setOf(0, 5, 25, 80, 90, 92, 101, 105, 110, 115, 116, 120)

    // ── IPTC IIM ─────────────────────────────────────────────────────────

    private fun readIptcDatasets(datasets: List<IimDataset>): IptcXmpData {
        val utf8Marker = datasets.firstOrNull { it.record == 1 && it.dataset == 90 }?.data
        val charset = if (utf8Marker != null && utf8Marker.contentEquals(byteArrayOf(0x1B, 0x25, 0x47))) {
            Charsets.UTF_8
        } else {
            Charsets.ISO_8859_1
        }
        fun first(record: Int, dataset: Int): String =
            datasets.firstOrNull { it.record == record && it.dataset == dataset }
                ?.let { String(it.data, charset).trim() }
                .orEmpty()
        fun all(record: Int, dataset: Int): List<String> =
            datasets.filter { it.record == record && it.dataset == dataset }
                .map { String(it.data, charset).trim() }
                .filter { it.isNotEmpty() }
        return IptcXmpData(
            title = first(2, 5),
            description = first(2, 120),
            creator = first(2, 80),
            copyright = first(2, 116),
            headline = first(2, 105),
            keywords = MetadataKeywords.parse(all(2, 25).joinToString(", ")),
            credit = first(2, 110),
            source = first(2, 115),
            city = first(2, 90),
            sublocation = first(2, 92),
            country = first(2, 101)
        )
    }

    private fun buildIim(unknownDatasets: List<IimDataset>, data: IptcXmpData): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(record: Int, dataset: Int, value: String) {
            if (value.isEmpty()) return
            out.write(iimDataset(record, dataset, value.toByteArray(Charsets.UTF_8)))
        }
        out.write(iimDataset(1, 90, byteArrayOf(0x1B, 0x25, 0x47))) // UTF-8
        out.write(iimDataset(2, 0, byteArrayOf(0x00, 0x04))) // Record version 2.4
        text(2, 5, data.title)
        data.keywords.forEach { keyword -> text(2, 25, keyword) }
        text(2, 80, data.creator)
        text(2, 90, data.city)
        text(2, 92, data.sublocation)
        text(2, 101, data.country)
        text(2, 105, data.headline)
        text(2, 110, data.credit)
        text(2, 115, data.source)
        text(2, 116, data.copyright)
        text(2, 120, data.description)
        for (dataset in unknownDatasets) {
            out.write(iimDataset(dataset.record, dataset.dataset, dataset.data))
        }
        return out.toByteArray()
    }

    private fun iimDataset(record: Int, dataset: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x1C)
        out.write(record and 0xFF)
        out.write(dataset and 0xFF)
        if (value.size < 0x8000) {
            out.write((value.size shr 8) and 0xFF)
            out.write(value.size and 0xFF)
        } else {
            // Extended dataset length.
            out.write(0x80)
            out.write(0x04)
            out.write((value.size ushr 24) and 0xFF)
            out.write((value.size ushr 16) and 0xFF)
            out.write((value.size ushr 8) and 0xFF)
            out.write(value.size and 0xFF)
        }
        out.write(value)
        return out.toByteArray()
    }

    private fun parseIim(data: ByteArray): List<IimDataset> {
        val out = ArrayList<IimDataset>()
        var pos = 0
        while (pos < data.size) {
            if (pos + 5 > data.size) throw JpegMetadataException("Truncated IPTC dataset")
            if ((data[pos].toInt() and 0xFF) != 0x1C) throw JpegMetadataException("Invalid IPTC dataset tag")
            val record = data[pos + 1].toInt() and 0xFF
            val dataset = data[pos + 2].toInt() and 0xFF
            var len = ((data[pos + 3].toInt() and 0xFF) shl 8) or (data[pos + 4].toInt() and 0xFF)
            pos += 5
            if (len and 0x8000 != 0) {
                if (pos + 4 > data.size) throw JpegMetadataException("Truncated IPTC extended dataset length")
                val extended = ((data[pos].toInt() and 0xFF) shl 24) or
                    ((data[pos + 1].toInt() and 0xFF) shl 16) or
                    ((data[pos + 2].toInt() and 0xFF) shl 8) or
                    (data[pos + 3].toInt() and 0xFF)
                pos += 4
                len = extended
            }
            if (len < 0 || pos + len > data.size) throw JpegMetadataException("Truncated IPTC dataset value")
            out.add(IimDataset(record, dataset, data.copyOfRange(pos, pos + len)))
            pos += len
        }
        return out
    }

    // ── Photoshop 8BIM resources (APP13) ─────────────────────────────────

    private fun parsePsResources(payload: ByteArray): List<PsResource> {
        if (!startsWith(payload, PHOTOSHOP_HEADER_BYTES)) throw JpegMetadataException("Not a Photoshop APP13 segment")
        val out = ArrayList<PsResource>()
        var pos = PHOTOSHOP_HEADER_BYTES.size
        while (pos < payload.size) {
            val start = pos
            if (pos + 7 > payload.size) throw JpegMetadataException("Truncated Photoshop resource")
            val signature = String(payload, pos, 4, Charsets.US_ASCII)
            if (signature != "8BIM" && signature != "8B64" && signature != "PHUT" && signature != "DCSR" && signature != "AgHg" && signature != "MeSa") {
                throw JpegMetadataException("Invalid Photoshop resource signature")
            }
            pos += 4
            val id = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
            pos += 2
            if (pos >= payload.size) throw JpegMetadataException("Truncated Photoshop resource name")
            val nameLen = payload[pos].toInt() and 0xFF
            var nameField = 1 + nameLen
            if (nameField % 2 == 1) nameField++
            pos += nameField
            if (pos + 4 > payload.size) throw JpegMetadataException("Truncated Photoshop resource size")
            val size = ((payload[pos].toInt() and 0xFF) shl 24) or
                ((payload[pos + 1].toInt() and 0xFF) shl 16) or
                ((payload[pos + 2].toInt() and 0xFF) shl 8) or
                (payload[pos + 3].toInt() and 0xFF)
            pos += 4
            if (size < 0 || pos + size > payload.size) throw JpegMetadataException("Truncated Photoshop resource data")
            pos += size
            if (size % 2 == 1) {
                if (pos >= payload.size) throw JpegMetadataException("Truncated Photoshop resource padding")
                pos++
            }
            out.add(PsResource(id, payload.copyOfRange(start, pos)))
        }
        return out
    }

    private fun buildPsResource(id: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("8BIM".toByteArray(Charsets.US_ASCII))
        out.write((id shr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0) // empty Pascal name
        out.write(0) // pad to even (1 length byte + 1 pad)
        out.write((data.size ushr 24) and 0xFF)
        out.write((data.size ushr 16) and 0xFF)
        out.write((data.size ushr 8) and 0xFF)
        out.write(data.size and 0xFF)
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun extractResourceData(raw: ByteArray): ByteArray {
        // "8BIM" (4) + id (2) + Pascal name (even) + size (4) + data (+ even pad)
        var pos = 6
        val nameLen = raw[pos].toInt() and 0xFF
        var nameField = 1 + nameLen
        if (nameField % 2 == 1) nameField++
        pos += nameField
        val size = ((raw[pos].toInt() and 0xFF) shl 24) or
            ((raw[pos + 1].toInt() and 0xFF) shl 16) or
            ((raw[pos + 2].toInt() and 0xFF) shl 8) or
            (raw[pos + 3].toInt() and 0xFF)
        pos += 4
        return raw.copyOfRange(pos, pos + size)
    }

    private fun extractIptcResource(payload: ByteArray): ByteArray? {
        val resources = parsePsResources(payload)
        val iptc = resources.firstOrNull { it.id == IPTC_RESOURCE_ID } ?: return null
        return extractResourceData(iptc.raw)
    }

    // ── XMP ──────────────────────────────────────────────────────────────

    private fun newXmpDocument(): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val doc = factory.newDocumentBuilder().newDocument()
        val xmpmeta = doc.createElementNS(NS_X, "x:xmpmeta")
        xmpmeta.setAttributeNS(NS_XMLNS, "xmlns:x", NS_X)
        doc.appendChild(xmpmeta)
        val rdf = doc.createElementNS(NS_RDF, "rdf:RDF")
        rdf.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
        xmpmeta.appendChild(rdf)
        val desc = doc.createElementNS(NS_RDF, "rdf:Description")
        desc.setAttributeNS(NS_RDF, "rdf:about", "")
        ensureNamespaceDeclarations(desc)
        rdf.appendChild(desc)
        return doc
    }

    private fun parseXmpDocument(xml: String): Document {
        val clean = xml.trim()
        val start = clean.indexOf("<x:xmpmeta")
        val end = clean.lastIndexOf("</x:xmpmeta>")
        val documentXml = if (start >= 0 && end > start) {
            clean.substring(start, end + "</x:xmpmeta>".length)
        } else {
            val rdfStart = clean.indexOf("<rdf:RDF")
            val rdfEnd = clean.lastIndexOf("</rdf:RDF>")
            if (rdfStart < 0 || rdfEnd < rdfStart) throw JpegMetadataException("Existing XMP packet has no RDF data")
            "<x:xmpmeta xmlns:x=\"$NS_X\">${clean.substring(rdfStart, rdfEnd + "</rdf:RDF>".length)}</x:xmpmeta>"
        }
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        // Disable external entities: the packet is untrusted file data.
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(documentXml)))
        val desc = findOrCreateDescription(doc)
        ensureNamespaceDeclarations(desc)
        return doc
    }

    private fun findOrCreateDescription(doc: Document): Element {
        val existing = doc.getElementsByTagNameNS(NS_RDF, "Description")
        if (existing.length > 0) return existing.item(0) as Element
        var rdf = doc.getElementsByTagNameNS(NS_RDF, "RDF").item(0) as? Element
        if (rdf == null) {
            val root = doc.documentElement ?: throw JpegMetadataException("XMP document has no root")
            if (root.localName == "xmpmeta") {
                rdf = doc.createElementNS(NS_RDF, "rdf:RDF")
                rdf.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
                root.appendChild(rdf)
            }
        }
        if (rdf == null) throw JpegMetadataException("XMP document has no RDF element")
        val desc = doc.createElementNS(NS_RDF, "rdf:Description")
        desc.setAttributeNS(NS_RDF, "rdf:about", "")
        rdf.appendChild(desc)
        return desc
    }

    private fun ensureNamespaceDeclarations(desc: Element) {
        desc.setAttributeNS(NS_XMLNS, "xmlns:dc", NS_DC)
        desc.setAttributeNS(NS_XMLNS, "xmlns:xmp", NS_XMP)
        desc.setAttributeNS(NS_XMLNS, "xmlns:photoshop", NS_PHOTOSHOP)
        desc.setAttributeNS(NS_XMLNS, "xmlns:Iptc4xmpCore", NS_IPTC)
        desc.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
    }

    private fun applyXmp(doc: Document, data: IptcXmpData) {
        val desc = findOrCreateDescription(doc)
        ensureNamespaceDeclarations(desc)

        setLangAlt(doc, desc, NS_DC, "dc:title", "title", data.title)
        setLangAlt(doc, desc, NS_DC, "dc:description", "description", data.description)
        setLangAlt(doc, desc, NS_DC, "dc:rights", "rights", data.copyright)
        setSequence(doc, desc, NS_DC, "dc:creator", "creator", listOfNotNull(data.creator.takeIf { it.isNotBlank() }))
        setBag(doc, desc, NS_DC, "dc:subject", "subject", data.keywords)
        setSimple(doc, desc, NS_PHOTOSHOP, "photoshop:Headline", "Headline", data.headline)
        setSimple(doc, desc, NS_PHOTOSHOP, "photoshop:Credit", "Credit", data.credit)
        setSimple(doc, desc, NS_PHOTOSHOP, "photoshop:Source", "Source", data.source)
        setSimple(doc, desc, NS_PHOTOSHOP, "photoshop:City", "City", data.city)
        setSimple(doc, desc, NS_IPTC, "Iptc4xmpCore:Location", "Location", data.sublocation)
        setSimple(doc, desc, NS_PHOTOSHOP, "photoshop:Country", "Country", data.country)

        if (data.rating.isBlank()) desc.removeAttributeNS(NS_XMP, "Rating")
        else desc.setAttributeNS(NS_XMP, "xmp:Rating", data.rating)
        if (data.label.isBlank()) desc.removeAttributeNS(NS_XMP, "Label")
        else desc.setAttributeNS(NS_XMP, "xmp:Label", data.label)
    }

    private fun childElements(parent: Element): List<Element> {
        val out = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element) out.add(node)
        }
        return out
    }

    private fun findChild(parent: Element, ns: String, local: String): Element? =
        childElements(parent).firstOrNull { it.namespaceURI == ns && it.localName == local }

    private fun setSimple(doc: Document, desc: Element, ns: String, qName: String, local: String, value: String) {
        val existing = findChild(desc, ns, local)
        if (value.isBlank()) {
            existing?.let { desc.removeChild(it) }
            return
        }
        val el = existing ?: doc.createElementNS(ns, qName).also { desc.appendChild(it) }
        clearChildren(el)
        el.appendChild(doc.createTextNode(value))
    }

    private fun setLangAlt(doc: Document, desc: Element, ns: String, qName: String, local: String, value: String) {
        val existing = findChild(desc, ns, local)
        if (value.isBlank()) {
            existing?.let { desc.removeChild(it) }
            return
        }
        val el = existing ?: doc.createElementNS(ns, qName).also { desc.appendChild(it) }
        clearChildren(el)
        val alt = doc.createElementNS(NS_RDF, "rdf:Alt")
        alt.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
        val li = doc.createElementNS(NS_RDF, "rdf:li")
        li.setAttributeNS(NS_XML, "xml:lang", "x-default")
        li.appendChild(doc.createTextNode(value))
        alt.appendChild(li)
        el.appendChild(alt)
    }

    private fun setSequence(doc: Document, desc: Element, ns: String, qName: String, local: String, values: List<String>) {
        val existing = findChild(desc, ns, local)
        if (values.isEmpty()) {
            existing?.let { desc.removeChild(it) }
            return
        }
        val el = existing ?: doc.createElementNS(ns, qName).also { desc.appendChild(it) }
        clearChildren(el)
        val seq = doc.createElementNS(NS_RDF, "rdf:Seq")
        seq.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
        seq.appendChild(doc.createTextNode("\n"))
        for (value in values) {
            val li = doc.createElementNS(NS_RDF, "rdf:li")
            li.appendChild(doc.createTextNode(value))
            seq.appendChild(li)
            seq.appendChild(doc.createTextNode("\n"))
        }
        el.appendChild(seq)
    }

    private fun setBag(doc: Document, desc: Element, ns: String, qName: String, local: String, values: List<String>) {
        val existing = findChild(desc, ns, local)
        if (values.isEmpty()) {
            existing?.let { desc.removeChild(it) }
            return
        }
        val el = existing ?: doc.createElementNS(ns, qName).also { desc.appendChild(it) }
        clearChildren(el)
        val bag = doc.createElementNS(NS_RDF, "rdf:Bag")
        bag.setAttributeNS(NS_XMLNS, "xmlns:rdf", NS_RDF)
        for (value in values) {
            val li = doc.createElementNS(NS_RDF, "rdf:li")
            li.appendChild(doc.createTextNode(value))
            bag.appendChild(li)
        }
        el.appendChild(bag)
    }

    private fun clearChildren(el: Element) {
        while (el.hasChildNodes()) el.removeChild(el.firstChild)
    }

    private fun serializeXmp(doc: Document): String {
        val transformer = TransformerFactory.newInstance().newTransformer()
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        val out = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(out))
        val xml = out.toString().trim()
        return "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n$xml\n<?xpacket end=\"w\"?>"
    }

    private fun readXmpPacket(xml: String): IptcXmpData? {
        val doc = runCatching { parseXmpDocumentReadOnly(xml) }.getOrNull() ?: return null
        val descriptions = doc.getElementsByTagNameNS(NS_RDF, "Description")
        if (descriptions.length == 0) return IptcXmpData()
        var title = ""
        var description = ""
        var creator = ""
        var copyright = ""
        var headline = ""
        var keywords = emptyList<String>()
        var credit = ""
        var source = ""
        var city = ""
        var sublocation = ""
        var country = ""
        var rating = ""
        var label = ""
        for (i in 0 until descriptions.length) {
            val desc = descriptions.item(i) as? Element ?: continue
            if (title.isEmpty()) title = readTextValues(desc, NS_DC, "title").firstOrNull().orEmpty()
            if (description.isEmpty()) description = readTextValues(desc, NS_DC, "description").firstOrNull().orEmpty()
            if (creator.isEmpty()) creator = readTextValues(desc, NS_DC, "creator").joinToString(", ")
            if (copyright.isEmpty()) copyright = readTextValues(desc, NS_DC, "rights").firstOrNull().orEmpty()
            if (keywords.isEmpty()) keywords = MetadataKeywords.parse(readTextValues(desc, NS_DC, "subject").joinToString(", "))
            if (headline.isEmpty()) headline = readTextValues(desc, NS_PHOTOSHOP, "Headline").firstOrNull().orEmpty()
            if (credit.isEmpty()) credit = readTextValues(desc, NS_PHOTOSHOP, "Credit").firstOrNull().orEmpty()
            if (source.isEmpty()) source = readTextValues(desc, NS_PHOTOSHOP, "Source").firstOrNull().orEmpty()
            if (city.isEmpty()) city = readTextValues(desc, NS_PHOTOSHOP, "City").firstOrNull().orEmpty()
            if (sublocation.isEmpty()) sublocation = readTextValues(desc, NS_IPTC, "Location").firstOrNull().orEmpty()
            if (country.isEmpty()) country = readTextValues(desc, NS_PHOTOSHOP, "Country").firstOrNull().orEmpty()
            if (rating.isEmpty()) rating = desc.getAttributeNS(NS_XMP, "Rating").trim().ifEmpty { readTextValues(desc, NS_XMP, "Rating").firstOrNull().orEmpty() }
            if (label.isEmpty()) label = desc.getAttributeNS(NS_XMP, "Label").trim().ifEmpty { readTextValues(desc, NS_XMP, "Label").firstOrNull().orEmpty() }
        }
        return IptcXmpData(
            title = title,
            description = description,
            creator = creator,
            copyright = copyright,
            headline = headline,
            keywords = keywords,
            credit = credit,
            source = source,
            city = city,
            sublocation = sublocation,
            country = country,
            rating = rating,
            label = label
        )
    }

    private fun parseXmpDocumentReadOnly(xml: String): Document {
        val clean = xml.trim()
        val start = clean.indexOf("<x:xmpmeta")
        val end = clean.lastIndexOf("</x:xmpmeta>")
        val documentXml = if (start >= 0 && end > start) {
            clean.substring(start, end + "</x:xmpmeta>".length)
        } else {
            val rdfStart = clean.indexOf("<rdf:RDF")
            val rdfEnd = clean.lastIndexOf("</rdf:RDF>")
            if (rdfStart < 0 || rdfEnd < rdfStart) throw JpegMetadataException("Existing XMP packet has no RDF data")
            "<x:xmpmeta xmlns:x=\"$NS_X\">${clean.substring(rdfStart, rdfEnd + "</rdf:RDF>".length)}</x:xmpmeta>"
        }
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(documentXml)))
    }

    private fun readTextValues(desc: Element, ns: String, local: String): List<String> {
        val el = findChild(desc, ns, local) ?: return emptyList()
        val lis = el.getElementsByTagNameNS(NS_RDF, "li")
        if (lis.length > 0) {
            val out = ArrayList<String>(lis.length)
            for (i in 0 until lis.length) {
                val text = lis.item(i).textContent?.trim().orEmpty()
                if (text.isNotEmpty()) out.add(text)
            }
            return out
        }
        val text = el.textContent?.trim().orEmpty()
        return if (text.isEmpty()) emptyList() else listOf(text)
    }

    private fun IptcXmpData.mergeIptcFallback(iptc: IptcXmpData): IptcXmpData = copy(
        title = title.ifBlank { iptc.title },
        description = description.ifBlank { iptc.description },
        creator = creator.ifBlank { iptc.creator },
        copyright = copyright.ifBlank { iptc.copyright },
        headline = headline.ifBlank { iptc.headline },
        keywords = if (keywords.isEmpty()) iptc.keywords else keywords,
        credit = credit.ifBlank { iptc.credit },
        source = source.ifBlank { iptc.source },
        city = city.ifBlank { iptc.city },
        sublocation = sublocation.ifBlank { iptc.sublocation },
        country = country.ifBlank { iptc.country }
    )

    // ── JPEG segment parsing ─────────────────────────────────────────────

    private fun parseJpeg(bytes: ByteArray): ParsedJpeg {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
            throw JpegMetadataException("Not a valid JPEG file")
        }
        var pos = 2
        val segments = ArrayList<JpegSegment>()
        var tail: ByteArray? = null
        while (pos + 1 < bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) throw JpegMetadataException("Damaged JPEG segment structure")
            val start = pos
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xDA || marker == 0xD9) {
                tail = bytes.copyOfRange(start, bytes.size)
                break
            }
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                segments.add(JpegSegment(marker, ByteArray(0), bytes.copyOfRange(start, pos)))
                continue
            }
            if (pos + 2 > bytes.size) throw JpegMetadataException("Truncated JPEG segment length")
            val length = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (length < 2 || pos + length > bytes.size) throw JpegMetadataException("Truncated JPEG segment")
            val payload = bytes.copyOfRange(pos + 2, pos + length)
            val raw = bytes.copyOfRange(start, pos + length)
            segments.add(JpegSegment(marker, payload, raw))
            pos += length
        }
        if (tail == null) {
            // JPEG without a scan or EOI marker: keep what is left as the tail.
            tail = ByteArray(0)
        }
        return ParsedJpeg(segments, tail)
    }

    private fun buildSegment(marker: Int, payload: ByteArray): JpegSegment {
        val length = payload.size + 2
        if (length > 0xFFFF) throw JpegMetadataException("Metadata segment is too large")
        val out = ByteArrayOutputStream(length + 2)
        out.write(0xFF)
        out.write(marker and 0xFF)
        out.write((length shr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(payload)
        return JpegSegment(marker, payload, out.toByteArray())
    }

    private fun startsWith(data: ByteArray, prefix: ByteArray): Boolean {
        if (data.size < prefix.size) return false
        for (i in prefix.indices) {
            if (data[i] != prefix[i]) return false
        }
        return true
    }
}
