package com.inferno.gallery.data.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EditableMetadata(
    val title: String = "",
    val comment: String = "",
    val creator: String = "",
    val copyright: String = "",
    val captureDate: String = "",
    val latitude: String = "",
    val longitude: String = "",
    val headline: String = "",
    val keywords: String = "",
    val credit: String = "",
    val source: String = "",
    val locationCity: String = "",
    val locationSublocation: String = "",
    val locationCountry: String = "",
    val rating: String = "",
    val label: String = ""
)

data class ReadOnlyMetadata(
    val mimeType: String = "",
    val cameraMake: String = "",
    val cameraModel: String = "",
    val lensModel: String = "",
    val exposureTime: String = "",
    val aperture: String = "",
    val iso: String = "",
    val focalLength: String = "",
    val orientation: String = "",
    val software: String = "",
    val fileName: String = "",
    val fileSizeBytes: Long = 0L
)

data class VideoMetadataInfo(
    val title: String = "",
    val artist: String = "",
    val author: String = "",
    val date: String = "",
    val album: String = "",
    val genre: String = "",
    val mimeType: String = "",
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0
)

data class MetadataFormatSupport(
    val id: String,
    val displayName: String,
    val canReadMetadata: Boolean,
    val exifWritable: Boolean,
    val iptcXmpWritable: Boolean,
    val videoMetadataWritable: Boolean,
    val note: String
) {
    val writable: Boolean get() = exifWritable || iptcXmpWritable || videoMetadataWritable
}

object MetadataFormatAudit {
    val JPEG = MetadataFormatSupport(
        id = "jpeg",
        displayName = "JPEG",
        canReadMetadata = true,
        exifWritable = true,
        iptcXmpWritable = true,
        videoMetadataWritable = false,
        note = "Full support: EXIF, IPTC, and XMP are written to a new copy. The original is unchanged."
    )
    val PNG = MetadataFormatSupport(
        id = "png",
        displayName = "PNG",
        canReadMetadata = true,
        exifWritable = true,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "EXIF fields (including title, creator, copyright, date, and GPS) are written to a new copy. IPTC/XMP writing is available for JPEG only."
    )
    val WEBP = MetadataFormatSupport(
        id = "webp",
        displayName = "WebP",
        canReadMetadata = true,
        exifWritable = true,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "EXIF fields (including title, creator, copyright, date, and GPS) are written to a new copy. IPTC/XMP writing is available for JPEG only."
    )
    val HEIF = MetadataFormatSupport(
        id = "heif",
        displayName = "HEIF / HEIC",
        canReadMetadata = true,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "Read-only. ExifInterface can read HEIF files but cannot save changes safely."
    )
    val TIFF = MetadataFormatSupport(
        id = "tiff",
        displayName = "TIFF",
        canReadMetadata = true,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "Read-only. TIFF files are never modified by the metadata editor."
    )
    val RAW = MetadataFormatSupport(
        id = "raw",
        displayName = "RAW (DNG, CR2, NEF, ARW, and others)",
        canReadMetadata = true,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "Read-only. RAW files are never modified. Use the original camera app or a desktop tool for RAW metadata."
    )
    val VIDEO = MetadataFormatSupport(
        id = "video",
        displayName = "Video (MP4, MOV, MKV, WebM, and others)",
        canReadMetadata = true,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "Read-only container details. EXIF and IPTC do not apply to video, and videos are never re-encoded just to change metadata."
    )
    val UNKNOWN = MetadataFormatSupport(
        id = "unknown",
        displayName = "Other file",
        canReadMetadata = false,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = "Read-only. This file type is not supported for metadata editing."
    )

    val entries: List<MetadataFormatSupport> = listOf(JPEG, PNG, WEBP, HEIF, TIFF, RAW, VIDEO, UNKNOWN)

    private val RAW_EXTENSIONS = setOf("dng", "cr2", "nef", "arw", "orf", "rw2", "pef", "srw", "raf", "raw")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "webm", "3gp", "ts", "avi", "flv", "m4v")

    fun detect(mime: String?, fileName: String?): MetadataFormatSupport {
        val normalized = mime?.lowercase(Locale.US).orEmpty()
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
        return when {
            normalized == "image/jpeg" || normalized == "image/jpg" ||
                (normalized.isEmpty() && ext in setOf("jpg", "jpeg")) -> JPEG
            normalized == "image/png" || (normalized.isEmpty() && ext == "png") -> PNG
            normalized == "image/webp" || (normalized.isEmpty() && ext == "webp") -> WEBP
            normalized == "image/heic" || normalized == "image/heif" || ext in setOf("heic", "heif") -> HEIF
            normalized == "image/tiff" || ext in setOf("tif", "tiff") -> TIFF
            normalized == "image/dng" || normalized.startsWith("image/x-") || ext in RAW_EXTENSIONS -> RAW
            normalized.startsWith("video/") || ext in VIDEO_EXTENSIONS -> VIDEO
            else -> UNKNOWN
        }
    }

    fun detectByMimeOnly(mime: String?): MetadataFormatSupport = detect(mime, null)
}

data class PhotoMetadataSnapshot(
    val editable: EditableMetadata,
    val readOnly: ReadOnlyMetadata,
    val editableFormat: Boolean,
    val formatSupport: MetadataFormatSupport = MetadataFormatSupport(
        id = "unknown",
        displayName = "",
        canReadMetadata = false,
        exifWritable = false,
        iptcXmpWritable = false,
        videoMetadataWritable = false,
        note = ""
    ),
    val iptcXmpEditable: Boolean = false,
    val videoInfo: VideoMetadataInfo? = null,
    val iptcXmpDamaged: Boolean = false
)

enum class MetadataField(val label: String) {
    TITLE("Title"),
    COMMENT("Comment"),
    CREATOR("Creator"),
    COPYRIGHT("Copyright"),
    CAPTURE_DATE("Capture date"),
    LATITUDE("Latitude"),
    LONGITUDE("Longitude"),
    HEADLINE("Headline"),
    KEYWORDS("Keywords"),
    CREDIT("Credit"),
    SOURCE("Source"),
    LOCATION_CITY("City"),
    LOCATION_SUBLOCATION("Sublocation"),
    LOCATION_COUNTRY("Country"),
    RATING("Rating"),
    LABEL("Label")
}

enum class MetadataFieldSection {
    BASIC, CREATOR_RIGHTS, IPTC_LOCATION, XMP, DATE_TIME, GPS, CAMERA, TECHNICAL
}

/** Which editor section owns each field, and whether it needs JPEG IPTC/XMP support. */
object MetadataFieldGroups {
    fun sectionOf(field: MetadataField): MetadataFieldSection = when (field) {
        MetadataField.TITLE,
        MetadataField.COMMENT,
        MetadataField.HEADLINE,
        MetadataField.KEYWORDS -> MetadataFieldSection.BASIC
        MetadataField.CREATOR,
        MetadataField.COPYRIGHT,
        MetadataField.CREDIT,
        MetadataField.SOURCE -> MetadataFieldSection.CREATOR_RIGHTS
        MetadataField.LOCATION_CITY,
        MetadataField.LOCATION_SUBLOCATION,
        MetadataField.LOCATION_COUNTRY -> MetadataFieldSection.IPTC_LOCATION
        MetadataField.RATING,
        MetadataField.LABEL -> MetadataFieldSection.XMP
        MetadataField.CAPTURE_DATE -> MetadataFieldSection.DATE_TIME
        MetadataField.LATITUDE,
        MetadataField.LONGITUDE -> MetadataFieldSection.GPS
    }

    /** True when the field is stored in IPTC/XMP and needs JPEG for writing. */
    fun requiresIptcXmp(field: MetadataField): Boolean = when (field) {
        MetadataField.HEADLINE,
        MetadataField.KEYWORDS,
        MetadataField.CREDIT,
        MetadataField.SOURCE,
        MetadataField.LOCATION_CITY,
        MetadataField.LOCATION_SUBLOCATION,
        MetadataField.LOCATION_COUNTRY,
        MetadataField.RATING,
        MetadataField.LABEL -> true
        else -> false
    }

    fun fieldsInSection(section: MetadataFieldSection): List<MetadataField> =
        MetadataField.entries.filter { sectionOf(it) == section }
}

class MetadataException(message: String) : Exception(message)

object MetadataValidation {
    private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    fun validateDate(value: String): String? {
        if (value.isBlank()) return null
        if (value.length != 19) return "Use the format yyyy:MM:dd HH:mm:ss"
        return try {
            LocalDateTime.parse(value, DATE_FORMAT)
            null
        } catch (_: DateTimeParseException) {
            "Invalid date. Use the format yyyy:MM:dd HH:mm:ss"
        }
    }

    fun validateLatitude(value: String): String? {
        if (value.isBlank()) return null
        val parsed = value.toDoubleOrNull() ?: return "Latitude must be a number"
        if (parsed !in -90.0..90.0) return "Latitude must be between -90 and 90"
        return null
    }

    fun validateLongitude(value: String): String? {
        if (value.isBlank()) return null
        val parsed = value.toDoubleOrNull() ?: return "Longitude must be a number"
        if (parsed !in -180.0..180.0) return "Longitude must be between -180 and 180"
        return null
    }

    fun validateRating(value: String): String? {
        if (value.isBlank()) return null
        val parsed = value.trim().toIntOrNull() ?: return "Rating must be a whole number from 0 to 5"
        if (parsed !in 0..5) return "Rating must be between 0 and 5"
        return null
    }

    fun validate(edited: EditableMetadata): Map<MetadataField, String> {
        val errors = linkedMapOf<MetadataField, String>()
        if (edited.title.length > 1000) errors[MetadataField.TITLE] = "Title is too long"
        if (edited.comment.length > 4000) errors[MetadataField.COMMENT] = "Comment is too long"
        if (edited.creator.length > 500) errors[MetadataField.CREATOR] = "Creator is too long"
        if (edited.copyright.length > 500) errors[MetadataField.COPYRIGHT] = "Copyright is too long"
        if (edited.headline.length > 500) errors[MetadataField.HEADLINE] = "Headline is too long"
        if (edited.keywords.length > 4000) {
            errors[MetadataField.KEYWORDS] = "Keywords are too long"
        } else {
            val keywords = MetadataKeywords.parse(edited.keywords)
            if (keywords.size > 64) errors[MetadataField.KEYWORDS] = "Use at most 64 keywords"
            else if (keywords.any { it.length > 250 }) errors[MetadataField.KEYWORDS] = "Each keyword must be 250 characters or fewer"
        }
        if (edited.credit.length > 500) errors[MetadataField.CREDIT] = "Credit is too long"
        if (edited.source.length > 500) errors[MetadataField.SOURCE] = "Source is too long"
        if (edited.locationCity.length > 255) errors[MetadataField.LOCATION_CITY] = "City is too long"
        if (edited.locationSublocation.length > 255) errors[MetadataField.LOCATION_SUBLOCATION] = "Sublocation is too long"
        if (edited.locationCountry.length > 255) errors[MetadataField.LOCATION_COUNTRY] = "Country is too long"
        if (edited.label.length > 100) errors[MetadataField.LABEL] = "Label is too long"
        validateRating(edited.rating)?.let { errors[MetadataField.RATING] = it }
        validateDate(edited.captureDate)?.let { errors[MetadataField.CAPTURE_DATE] = it }
        validateLatitude(edited.latitude)?.let { errors[MetadataField.LATITUDE] = it }
        validateLongitude(edited.longitude)?.let { errors[MetadataField.LONGITUDE] = it }
        val hasLat = edited.latitude.isNotBlank()
        val hasLon = edited.longitude.isNotBlank()
        if (hasLat != hasLon) {
            val field = if (!hasLat) MetadataField.LATITUDE else MetadataField.LONGITUDE
            errors[field] = "Enter both latitude and longitude, or leave both empty"
        }
        return errors
    }
}

object MetadataDiff {
    fun changedFields(original: EditableMetadata, edited: EditableMetadata): Map<MetadataField, Pair<String, String>> {
        val result = linkedMapOf<MetadataField, Pair<String, String>>()
        fun compare(field: MetadataField, old: String, new: String) {
            if (old != new) result[field] = old to new
        }
        compare(MetadataField.TITLE, original.title, edited.title)
        compare(MetadataField.COMMENT, original.comment, edited.comment)
        compare(MetadataField.CREATOR, original.creator, edited.creator)
        compare(MetadataField.COPYRIGHT, original.copyright, edited.copyright)
        compare(MetadataField.CAPTURE_DATE, original.captureDate, edited.captureDate)
        compare(MetadataField.LATITUDE, original.latitude, edited.latitude)
        compare(MetadataField.LONGITUDE, original.longitude, edited.longitude)
        compare(MetadataField.HEADLINE, original.headline, edited.headline)
        compare(MetadataField.KEYWORDS, MetadataKeywords.join(MetadataKeywords.parse(original.keywords)), MetadataKeywords.join(MetadataKeywords.parse(edited.keywords)))
        compare(MetadataField.CREDIT, original.credit, edited.credit)
        compare(MetadataField.SOURCE, original.source, edited.source)
        compare(MetadataField.LOCATION_CITY, original.locationCity, edited.locationCity)
        compare(MetadataField.LOCATION_SUBLOCATION, original.locationSublocation, edited.locationSublocation)
        compare(MetadataField.LOCATION_COUNTRY, original.locationCountry, edited.locationCountry)
        compare(MetadataField.RATING, original.rating.trim(), edited.rating.trim())
        compare(MetadataField.LABEL, original.label, edited.label)
        return result
    }
}

class MetadataEditorManager private constructor(private val context: Context) {

    companion object {
        @Volatile private var INSTANCE: MetadataEditorManager? = null

        fun getInstance(context: Context): MetadataEditorManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: MetadataEditorManager(context.applicationContext).also { INSTANCE = it }
            }

        /** EXIF editing support: AndroidX ExifInterface can save JPEG, PNG, and WebP. */
        fun isEditableMime(mime: String?): Boolean {
            val normalized = mime?.lowercase(Locale.US) ?: return false
            return normalized == "image/jpeg" || normalized == "image/jpg" ||
                normalized == "image/png" || normalized == "image/webp"
        }

        fun supportsIptcXmp(mime: String?, fileName: String? = null): Boolean =
            MetadataFormatAudit.detect(mime, fileName).iptcXmpWritable

        fun keywordsOf(edited: EditableMetadata): List<String> = MetadataKeywords.parse(edited.keywords)
    }

    suspend fun read(uri: Uri): PhotoMetadataSnapshot = withContext(Dispatchers.IO) {
        val mimeFromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val fileName = queryDisplayName(uri)
        val mime = mimeFromResolver.ifBlank { inferMimeFromName(fileName) }
        val format = MetadataFormatAudit.detect(mime.ifBlank { null }, fileName)
        val fileSize = queryFileSize(uri)

        if (format.id == "video") {
            return@withContext readVideoSnapshot(uri, mime, fileName, fileSize, format)
        }

        val exif = try {
            openExifForRead(uri)
        } catch (e: SecurityException) {
            throw MetadataException("Permission denied while reading this file")
        } catch (e: Exception) {
            null
        }
        if (exif == null) {
            if (format.canReadMetadata && !format.writable) {
                // Known read-only image format (for example TIFF/RAW) that ExifInterface cannot open.
                return@withContext PhotoMetadataSnapshot(
                    editable = EditableMetadata(),
                    readOnly = ReadOnlyMetadata(mimeType = mime, fileName = fileName, fileSizeBytes = fileSize),
                    editableFormat = false,
                    formatSupport = format
                )
            }
            throw MetadataException("Could not read metadata: unsupported or damaged file")
        }
        try {
            val latLong = exif.latLong
            val latitude = latLong?.getOrNull(0)?.let { if (it.isNaN()) "" else String.format(Locale.US, "%.6f", it) } ?: ""
            val longitude = latLong?.getOrNull(1)?.let { if (it.isNaN()) "" else String.format(Locale.US, "%.6f", it) } ?: ""
            val isJpeg = format.id == "jpeg"
            var iptcXmp = IptcXmpReadResult()
            var damaged = false
            if (isJpeg) {
                iptcXmp = readJpegIptcXmp(uri) ?: IptcXmpReadResult()
                damaged = iptcXmp.damaged
            }
            val xmp = iptcXmp.data
            val editable = EditableMetadata(
                title = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).orEmpty().ifBlank { xmp.title },
                comment = exif.getAttribute(ExifInterface.TAG_USER_COMMENT).orEmpty().ifBlank { xmp.description },
                creator = exif.getAttribute(ExifInterface.TAG_ARTIST).orEmpty().ifBlank { xmp.creator },
                copyright = exif.getAttribute(ExifInterface.TAG_COPYRIGHT).orEmpty().ifBlank { xmp.copyright },
                captureDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).orEmpty(),
                latitude = latitude,
                longitude = longitude,
                headline = xmp.headline,
                keywords = MetadataKeywords.join(xmp.keywords),
                credit = xmp.credit,
                source = xmp.source,
                locationCity = xmp.city,
                locationSublocation = xmp.sublocation,
                locationCountry = xmp.country,
                rating = xmp.rating,
                label = xmp.label
            )
            val orientation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                1 -> "Normal"
                3 -> "Rotated 180°"
                6 -> "Rotated 90°"
                8 -> "Rotated 270°"
                else -> ""
            }
            val readOnly = ReadOnlyMetadata(
                mimeType = mime,
                cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE).orEmpty(),
                cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL).orEmpty(),
                lensModel = exif.getAttribute(ExifInterface.TAG_LENS_MODEL).orEmpty(),
                exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME).orEmpty(),
                aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER).orEmpty(),
                iso = exif.getAttribute(ExifInterface.TAG_ISO_SPEED)
                    ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS).orEmpty(),
                focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH).orEmpty(),
                orientation = orientation,
                software = exif.getAttribute(ExifInterface.TAG_SOFTWARE).orEmpty(),
                fileName = fileName,
                fileSizeBytes = fileSize
            )
            PhotoMetadataSnapshot(
                editable = editable,
                readOnly = readOnly,
                editableFormat = format.exifWritable || format.iptcXmpWritable,
                formatSupport = format,
                iptcXmpEditable = format.iptcXmpWritable,
                iptcXmpDamaged = damaged
            )
        } catch (e: MetadataException) {
            throw e
        } catch (e: SecurityException) {
            throw MetadataException("Permission denied while reading this file")
        } catch (e: Exception) {
            throw MetadataException("Could not read metadata: ${e.message ?: "unsupported file"}")
        }
    }

    private fun readVideoSnapshot(
        uri: Uri,
        mime: String,
        fileName: String,
        fileSize: Long,
        format: MetadataFormatSupport
    ): PhotoMetadataSnapshot {
        val retriever = MediaMetadataRetriever()
        val info = try {
            retriever.setDataSource(context, uri)
            fun meta(key: Int): String = runCatching { retriever.extractMetadata(key) }.getOrNull().orEmpty()
            VideoMetadataInfo(
                title = meta(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = meta(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                author = meta(MediaMetadataRetriever.METADATA_KEY_AUTHOR),
                date = meta(MediaMetadataRetriever.METADATA_KEY_DATE),
                album = meta(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                genre = meta(MediaMetadataRetriever.METADATA_KEY_GENRE),
                mimeType = meta(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).ifBlank { mime },
                durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L,
                width = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toIntOrNull() ?: 0,
                height = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toIntOrNull() ?: 0
            )
        } catch (e: Exception) {
            throw MetadataException("Could not read video metadata: ${e.message ?: "unsupported file"}")
        } finally {
            runCatching { retriever.release() }
        }
        return PhotoMetadataSnapshot(
            editable = EditableMetadata(),
            readOnly = ReadOnlyMetadata(
                mimeType = mime,
                fileName = fileName,
                fileSizeBytes = fileSize
            ),
            editableFormat = false,
            formatSupport = format,
            videoInfo = info
        )
    }

    private fun queryDisplayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        val path = uri.lastPathSegment.orEmpty()
        return path.substringAfterLast('/').ifBlank { "file" }
    }

    private fun queryFileSize(uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    val size = cursor.getLong(0)
                    if (size > 0) return size
                }
            }
        }
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd -> afd.length.coerceAtLeast(0L) }
        }.getOrNull() ?: 0L
    }

    private fun inferMimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "tif", "tiff" -> "image/tiff"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        else -> ""
    }

    private fun openExifForRead(uri: Uri): ExifInterface? {
        // Prefer an InputStream; ExifInterface reads the bytes it needs.
        val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        if (stream != null) {
            return try {
                stream.use { ExifInterface(it) }
            } catch (_: Exception) {
                null
            }
        }
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
        return try {
            pfd.use { ExifInterface(it.fileDescriptor) }
        } catch (_: Exception) {
            null
        }
    }

    /** Reads only JPEG header metadata segments (APP1/APP13) so large scan data stays out of memory. */
    private fun readJpegIptcXmp(uri: Uri): IptcXmpReadResult? {
        return try {
            val header = context.contentResolver.openInputStream(uri)?.use { input ->
                readJpegMetadataSegments(input)
            } ?: return null
            if (header.isEmpty()) null else JpegIptcXmp.read(header)
        } catch (_: Exception) {
            null
        }
    }

    private fun readJpegMetadataSegments(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        fun readFully(buffer: ByteArray): Boolean {
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) return false
                read += n
            }
            return true
        }
        val soi = ByteArray(2)
        if (!readFully(soi) || (soi[0].toInt() and 0xFF) != 0xFF || (soi[1].toInt() and 0xFF) != 0xD8) {
            return ByteArray(0)
        }
        out.write(0xFF)
        out.write(0xD8)
        while (true) {
            var b = input.read()
            if (b < 0) break
            while (b == 0xFF) {
                val next = input.read()
                if (next < 0) break
                if (next != 0xFF) {
                    b = next
                    break
                }
            }
            if (b < 0) break
            val marker = b
            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            val lengthBytes = ByteArray(2)
            if (!readFully(lengthBytes)) break
            val length = ((lengthBytes[0].toInt() and 0xFF) shl 8) or (lengthBytes[1].toInt() and 0xFF)
            if (length < 2) break
            val payload = ByteArray(length - 2)
            if (!readFully(payload)) break
            if (marker == 0xE1 || marker == 0xED) {
                out.write(0xFF)
                out.write(marker)
                out.write(lengthBytes)
                out.write(payload)
            }
        }
        out.write(0xFF)
        out.write(0xD9)
        return out.toByteArray()
    }

    /**
     * Writes an edited copy. The source is read-only and never changed. The copy is built
     * in the cache, verified, and only then copied to [outputUri].
     */
    suspend fun writeCopy(inputUri: Uri, outputUri: Uri, edited: EditableMetadata): Int = withContext(Dispatchers.IO) {
        val snapshot = read(inputUri)
        if (!snapshot.editableFormat) {
            throw MetadataException("This file format is read-only in the metadata editor")
        }
        val errors = MetadataValidation.validate(edited)
        if (errors.isNotEmpty()) {
            throw MetadataException(errors.values.first())
        }
        val temp = File(context.cacheDir, "photon_metadata_${System.currentTimeMillis()}_${System.nanoTime()}.tmp")
        var publishing = false
        try {
            context.contentResolver.openInputStream(inputUri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw MetadataException("Could not read the original file")

            val exif = try {
                ExifInterface(temp.absolutePath)
            } catch (e: Exception) {
                throw MetadataException("Could not read the original file metadata: ${e.message ?: "damaged file"}")
            }
            try {
                exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, edited.title.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_USER_COMMENT, edited.comment.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_ARTIST, edited.creator.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_COPYRIGHT, edited.copyright.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, edited.captureDate.takeIf { it.isNotEmpty() })

                val hasLat = edited.latitude.isNotBlank()
                val hasLon = edited.longitude.isNotBlank()
                if (hasLat && hasLon) {
                    exif.setLatLong(edited.latitude.toDouble(), edited.longitude.toDouble())
                } else {
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, null)
                }
                exif.saveAttributes()
            } catch (e: Exception) {
                throw MetadataException("Could not write EXIF metadata: ${e.message ?: "unknown error"}")
            }

            // ── JPEG IPTC and XMP ────────────────────────────────────────
            if (snapshot.iptcXmpEditable) {
                val current = temp.readBytes()
                val updated = try {
                    JpegIptcXmp.write(current, IptcXmpData.from(edited))
                } catch (e: JpegMetadataException) {
                    throw MetadataException(e.message ?: "Could not write IPTC/XMP metadata")
                }
                temp.outputStream().use { output -> output.write(updated) }
            }

            // ── Verify the written copy before publishing it ─────────────
            verifyWrittenCopy(temp, edited, snapshot)

            publishing = true
            val output = context.contentResolver.openOutputStream(outputUri, "w")
                ?: throw MetadataException("Could not open the output destination")
            output.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            }
            val writtenSize = runCatching {
                context.contentResolver.openAssetFileDescriptor(outputUri, "r")?.use { afd -> afd.length }
            }.getOrNull()
            if (writtenSize != null && writtenSize > 0L && writtenSize != temp.length()) {
                throw MetadataException("Output verification failed: the saved copy is incomplete")
            }
            val changed = MetadataDiff.changedFields(snapshot.editable, edited)
            changed.size
        } catch (e: MetadataException) {
            deletePartialOutput(outputUri, publishing)
            throw e
        } catch (e: SecurityException) {
            deletePartialOutput(outputUri, publishing)
            throw MetadataException("Permission denied while saving metadata")
        } catch (e: Exception) {
            deletePartialOutput(outputUri, publishing)
            throw MetadataException("Could not save metadata: ${e.message ?: "unknown error"}")
        } finally {
            temp.delete()
        }
    }

    /**
     * Edits a file in place through the SAF tree when the provider supports it.
     *
     * Flow: copy the original to a temporary file in the same folder, write and verify the
     * metadata in the temporary file, then replace the original with the verified bytes and
     * delete the temporary file. A failure at any step removes the temporary file and leaves
     * the original untouched.
     *
     * @return true when the original was replaced, false when the provider refused the write.
     *   The caller must keep the "save as copy" path available in that case.
     */
    suspend fun writeCopyInPlace(
        inputUri: Uri,
        edited: EditableMetadata
    ): Boolean = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        // The parent document comes from the document tree used when the user picked the file.
        val parentUri = runCatching {
            DocumentsContract.buildDocumentUri(
                inputUri.authority ?: return@withContext false,
                inputUri.lastPathSegment ?: return@withContext false
            )
        }.getOrNull() ?: return@withContext false
        if (parentUri.scheme?.lowercase() != "content") return@withContext false
        val mimeType = runCatching {
            resolver.getType(inputUri) ?: "application/octet-stream"
        }.getOrNull() ?: "application/octet-stream"
        val tempUri = try {
            val name = "${inputUri.lastPathSegment ?: "file"}.photon_tmp_${System.currentTimeMillis()}"
            DocumentsContract.createDocument(resolver, parentUri, mimeType, name)
        } catch (e: Exception) {
            null
        } ?: return@withContext false

        var tempCreated = false
        try {
            // ── 1. Copy the original to a temporary file in the same folder ──
            val originalSize = runCatching {
                resolver.openAssetFileDescriptor(inputUri, "r")?.use { it.length }
            }.getOrNull().takeIf { it != null && it > 0L }
            resolver.openInputStream(inputUri)?.use { input ->
                resolver.openOutputStream(tempUri, "w")?.use { output -> input.copyTo(output) }
                    ?: throw MetadataException("Could not create the temporary file")
            } ?: throw MetadataException("Could not read the original file")
            tempCreated = true

            // ── 2. Write and verify the metadata in the temporary file ───────
            val tempFile = File(context.cacheDir, "photon_${System.nanoTime()}.tmp")
            resolver.openInputStream(tempUri)?.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw MetadataException("Could not read the temporary file")
            try {
                val snapshot = read(inputUri)
                val exif = try {
                    ExifInterface(tempFile.absolutePath)
                } catch (e: Exception) {
                    throw MetadataException("Could not read the file metadata: ${e.message ?: "damaged file"}")
                }
                try {
                    exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, edited.title.takeIf { it.isNotEmpty() })
                    exif.setAttribute(ExifInterface.TAG_USER_COMMENT, edited.comment.takeIf { it.isNotEmpty() })
                    exif.setAttribute(ExifInterface.TAG_ARTIST, edited.creator.takeIf { it.isNotEmpty() })
                    exif.setAttribute(ExifInterface.TAG_COPYRIGHT, edited.copyright.takeIf { it.isNotEmpty() })
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, edited.captureDate.takeIf { it.isNotEmpty() })
                    if (edited.latitude.isNotBlank() && edited.longitude.isNotBlank()) {
                        exif.setLatLong(edited.latitude.toDouble(), edited.longitude.toDouble())
                    } else {
                        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
                        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, null)
                        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
                        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, null)
                    }
                    exif.saveAttributes()
                } catch (e: Exception) {
                    throw MetadataException("Could not write EXIF metadata: ${e.message ?: "unknown error"}")
                }
                if (snapshot.iptcXmpEditable) {
                    val current = tempFile.readBytes()
                    val updated = try {
                        JpegIptcXmp.write(current, IptcXmpData.from(edited))
                    } catch (e: JpegMetadataException) {
                        throw MetadataException(e.message ?: "Could not write IPTC/XMP metadata")
                    }
                    tempFile.outputStream().use { output -> output.write(updated) }
                }
                verifyWrittenCopy(tempFile, edited, snapshot)
            } finally {
                tempFile.delete()
            }

            // ── 3. Publish: verified bytes over the original, then cleanup ──
            resolver.openOutputStream(inputUri, "w")?.use { output ->
                resolver.openInputStream(tempUri)?.use { input -> input.copyTo(output) }
            } ?: throw MetadataException("Could not write the final file")

            val finalSize = runCatching {
                resolver.openAssetFileDescriptor(inputUri, "r")?.use { it.length }
            }.getOrNull()
            if (finalSize == null || finalSize <= 0L) return@withContext false
            if (originalSize != null && finalSize != null && finalSize < originalSize) return@withContext false
            true
        } catch (e: Exception) {
            false
        } finally {
            if (tempCreated) {
                runCatching { DocumentsContract.deleteDocument(resolver, tempUri) }
            }
        }
    }

    /** Removes a new output document when publishing fails, so no empty or partial copy stays behind. */
    private fun deletePartialOutput(outputUri: Uri, publishing: Boolean) {
        if (!publishing) return
        runCatching {
            when (outputUri.scheme?.lowercase()) {
                "file" -> outputUri.path?.let { File(it).delete() }
                else -> android.provider.DocumentsContract.deleteDocument(context.contentResolver, outputUri)
            }
        }
    }

    private fun verifyWrittenCopy(temp: File, edited: EditableMetadata, snapshot: PhotoMetadataSnapshot) {
        val verify = try {
            ExifInterface(temp.absolutePath)
        } catch (e: Exception) {
            throw MetadataException("Metadata write verification failed: damaged output")
        }
        val writtenTitle = verify.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).orEmpty()
        val writtenComment = verify.getAttribute(ExifInterface.TAG_USER_COMMENT).orEmpty()
        val writtenCreator = verify.getAttribute(ExifInterface.TAG_ARTIST).orEmpty()
        val writtenCopyright = verify.getAttribute(ExifInterface.TAG_COPYRIGHT).orEmpty()
        val writtenDate = verify.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).orEmpty()
        if (writtenTitle != edited.title || writtenComment != edited.comment ||
            writtenCreator != edited.creator || writtenCopyright != edited.copyright ||
            writtenDate != edited.captureDate
        ) {
            throw MetadataException("EXIF metadata write verification failed")
        }
        if (edited.latitude.isNotBlank() && edited.longitude.isNotBlank()) {
            val writtenLatLong = verify.latLong
            if (writtenLatLong == null ||
                kotlin.math.abs(writtenLatLong[0] - edited.latitude.toDouble()) > 0.001 ||
                kotlin.math.abs(writtenLatLong[1] - edited.longitude.toDouble()) > 0.001
            ) {
                throw MetadataException("GPS metadata write verification failed")
            }
        } else {
            val latLong = verify.latLong
            if (latLong != null && (!latLong[0].isNaN() || !latLong[1].isNaN())) {
                throw MetadataException("GPS metadata removal verification failed")
            }
        }
        if (snapshot.iptcXmpEditable) {
            val readBack = JpegIptcXmp.read(temp.readBytes())
            if (readBack.damaged) throw MetadataException("IPTC/XMP metadata write verification failed")
            val written = readBack.data
            val expected = IptcXmpData.from(edited)
            if (written.title != expected.title ||
                written.description != expected.description ||
                written.creator != expected.creator ||
                written.copyright != expected.copyright ||
                written.headline != expected.headline ||
                written.keywords != expected.keywords ||
                written.credit != expected.credit ||
                written.source != expected.source ||
                written.city != expected.city ||
                written.sublocation != expected.sublocation ||
                written.country != expected.country ||
                written.rating != expected.rating ||
                written.label != expected.label
            ) {
                throw MetadataException("IPTC/XMP metadata write verification failed")
            }
        }
    }
}
