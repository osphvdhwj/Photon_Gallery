package com.inferno.gallery.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class PhotoSphereHelperTest {

    private fun jpegWithXmp(vararg tags: String): ByteArray {
        val metadata = tags.joinToString(" ").toByteArray(StandardCharsets.ISO_8859_1)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()) + metadata
    }

    private fun detects(bytes: ByteArray): Boolean =
        PhotoSphereHelper.isEquirectangularSphere(ByteArrayInputStream(bytes), bytes.size.toLong())

    @Test
    fun equirectangularProjectionIsRecognized() {
        val jpeg = jpegWithXmp("GPano:ProjectionType=\"equirectangular\"")
        assertTrue(detects(jpeg))
    }

    @Test
    fun panoramaViewerFlagIsRecognizedWhenProjectionIsNotSpecified() {
        val jpeg = jpegWithXmp("GPano:UsePanoramaViewer=\"True\"")
        assertTrue(detects(jpeg))
    }

    @Test
    fun explicitCylindricalProjectionIsNotRecognizedEvenWithViewerFlag() {
        val jpeg = jpegWithXmp(
            "GPano:UsePanoramaViewer=\"True\"",
            "GPano:ProjectionType=\"cylindrical\""
        )
        assertFalse(detects(jpeg))
    }

    @Test
    fun ordinaryJpegWithoutGpanoMetadataIsNotRecognized() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            "JFIF".toByteArray(StandardCharsets.US_ASCII)
        assertFalse(detects(jpeg))
    }

    @Test
    fun nonJpegDataIsNotRecognizedAsPhotoSphere() {
        assertFalse(detects("GPano:ProjectionType=\"equirectangular\"".toByteArray()))
    }

    @Test
    fun explicitPhotoSphereNamingIsRecognized() {
        assertTrue(PhotoSphereHelper.hasPhotoSphereNaming("/storage/emulated/0/DCIM/PhotoSphere/IMG_001.jpg"))
        assertTrue(PhotoSphereHelper.hasPhotoSphereNaming("IMG_360_photo.jpg"))
    }

    @Test
    fun ordinaryPhotoNamingIsNotRecognized() {
        assertFalse(PhotoSphereHelper.hasPhotoSphereNaming("/storage/emulated/0/DCIM/Camera/IMG_001.jpg"))
    }
}
