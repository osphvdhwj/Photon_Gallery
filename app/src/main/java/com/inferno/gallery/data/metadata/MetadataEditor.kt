package com.inferno.gallery.data.metadata

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class EditableMetadata(
    val title: String = "",
    val comment: String = "",
    val creator: String = "",
    val copyright: String = "",
    val captureDate: String = "",
    val latitude: String = "",
    val longitude: String = ""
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
    val software: String = ""
)

data class PhotoMetadataSnapshot(
    val editable: EditableMetadata,
    val readOnly: ReadOnlyMetadata,
    val editableFormat: Boolean
)

enum class MetadataField(val label: String) {
    TITLE("Title"),
    COMMENT("Comment"),
    CREATOR("Creator"),
    COPYRIGHT("Copyright"),
    CAPTURE_DATE("Capture date"),
    LATITUDE("Latitude"),
    LONGITUDE("Longitude")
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

    fun validate(edited: EditableMetadata): Map<MetadataField, String> {
        val errors = linkedMapOf<MetadataField, String>()
        if (edited.title.length > 1000) errors[MetadataField.TITLE] = "Title is too long"
        if (edited.comment.length > 4000) errors[MetadataField.COMMENT] = "Comment is too long"
        if (edited.creator.length > 500) errors[MetadataField.CREATOR] = "Creator is too long"
        if (edited.copyright.length > 500) errors[MetadataField.COPYRIGHT] = "Copyright is too long"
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

        fun isEditableMime(mime: String?): Boolean {
            val normalized = mime?.lowercase() ?: return false
            return normalized == "image/jpeg" || normalized == "image/jpg" ||
                normalized == "image/png" || normalized == "image/webp"
        }
    }

    suspend fun read(uri: Uri): PhotoMetadataSnapshot = withContext(Dispatchers.IO) {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        val editableFormat = isEditableMime(mime) || mime.isEmpty()
        val exif = (try {
            openExifForRead(uri)
        } catch (e: Exception) {
            throw MetadataException("Could not read metadata: ${e.message ?: "unsupported file"}")
        }) ?: throw MetadataException("Could not open this file")
        try {
            val latLong = exif.latLong
            val latitude = latLong?.getOrNull(0)?.let { if (it.isNaN()) "" else String.format(java.util.Locale.US, "%.6f", it) } ?: ""
            val longitude = latLong?.getOrNull(1)?.let { if (it.isNaN()) "" else String.format(java.util.Locale.US, "%.6f", it) } ?: ""
            val editable = EditableMetadata(
                title = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).orEmpty(),
                comment = exif.getAttribute(ExifInterface.TAG_USER_COMMENT).orEmpty(),
                creator = exif.getAttribute(ExifInterface.TAG_ARTIST).orEmpty(),
                copyright = exif.getAttribute(ExifInterface.TAG_COPYRIGHT).orEmpty(),
                captureDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).orEmpty(),
                latitude = latitude,
                longitude = longitude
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
                software = exif.getAttribute(ExifInterface.TAG_SOFTWARE).orEmpty()
            )
            PhotoMetadataSnapshot(editable, readOnly, editableFormat)
        } catch (e: MetadataException) {
            throw e
        } catch (e: Exception) {
            throw MetadataException("Could not read metadata: ${e.message ?: "unsupported file"}")
        }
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

    /**
     * Writes an edited copy. The source file is opened read-only and is never changed.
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
        val temp = File(context.cacheDir, "photon_metadata_${System.currentTimeMillis()}.tmp")
        try {
            context.contentResolver.openInputStream(inputUri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw MetadataException("Could not read the original file")

            val exif = ExifInterface(temp.absolutePath)
            try {
                exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, edited.title.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_USER_COMMENT, edited.comment.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_ARTIST, edited.creator.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_COPYRIGHT, edited.copyright.takeIf { it.isNotEmpty() })
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, edited.captureDate.takeIf { it.isNotEmpty() })

                val hasLat = edited.latitude.isNotBlank()
                val hasLon = edited.longitude.isNotBlank()
                if (hasLat && hasLon) {
                    val lat = edited.latitude.toDouble()
                    val lon = edited.longitude.toDouble()
                    exif.setLatLong(lat, lon)
                } else {
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, null)
                }
                exif.saveAttributes()
            } catch (e: Exception) {
                throw MetadataException("Could not write metadata: ${e.message ?: "unknown error"}")
            }

            // Verify the written copy before publishing it to the destination.
            val verify = ExifInterface(temp.absolutePath)
            val writtenTitle = verify.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).orEmpty()
            val writtenComment = verify.getAttribute(ExifInterface.TAG_USER_COMMENT).orEmpty()
            if (writtenTitle != edited.title || writtenComment != edited.comment) {
                throw MetadataException("Metadata write verification failed")
            }
            if (edited.latitude.isNotBlank() && edited.longitude.isNotBlank()) {
                val writtenLatLong = verify.latLong
                if (writtenLatLong == null ||
                    kotlin.math.abs(writtenLatLong[0] - edited.latitude.toDouble()) > 0.001 ||
                    kotlin.math.abs(writtenLatLong[1] - edited.longitude.toDouble()) > 0.001
                ) {
                    throw MetadataException("GPS metadata write verification failed")
                }
            }

            val output = context.contentResolver.openOutputStream(outputUri, "w")
                ?: throw MetadataException("Could not open the output destination")
            output.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            }
            val changed = MetadataDiff.changedFields(snapshot.editable, edited)
            changed.size
        } catch (e: Exception) {
            if (e is MetadataException) throw e
            throw MetadataException("Could not save metadata: ${e.message ?: "unknown error"}")
        } finally {
            temp.delete()
        }
    }
}
