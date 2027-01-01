package com.inferno.gallery.data

import android.provider.MediaStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaRepositoryTest {

    @Test
    fun `explicit mediaType image and video are respected`() {
        assertEquals(
            false,
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
                null,
                "IMG_001.jpg",
                "/storage/emulated/0/DCIM/Camera/.trashed-123-IMG_001.jpg"
            )
        )
        assertEquals(
            true,
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                null,
                "VID_001.mp4",
                "/storage/emulated/0/DCIM/Camera/.trashed-123-VID_001.mp4"
            )
        )
    }

    @Test
    fun `trashed video with reset mediaType 0 is still classified as video`() {
        assertEquals(
            true,
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                "video/mp4",
                ".trashed-1731690000-VID_001.mp4",
                "/storage/emulated/0/DCIM/Camera/.trashed-1731690000-VID_001.mp4"
            )
        )
        assertEquals(
            true,
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                null,
                ".trashed-1731690000-clip.mkv",
                ""
            )
        )
    }

    @Test
    fun `trashed image with reset mediaType 0 is classified as image`() {
        assertEquals(
            false,
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                null,
                ".trashed-1731690000-photo.heic",
                ""
            )
        )
    }

    @Test
    fun `trashed non-media files are excluded`() {
        assertNull(
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                "application/pdf",
                ".trashed-1731690000-invoice.pdf",
                "/storage/emulated/0/Download/.trashed-1731690000-invoice.pdf"
            )
        )
        assertNull(
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO,
                "audio/mpeg",
                ".trashed-1731690000-song.mp3",
                ""
            )
        )
        assertNull(
            LocalMediaRepository.classifyTrashedMedia(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                null,
                "app-release.apk",
                "/storage/emulated/0/Download/app-release.apk"
            )
        )
    }

    @Test
    fun `decideTrashedEntry rejects pending, hidden-dir, dead-file, and unreadable ghosts`() {
        // 1. IS_PENDING = 1 is never admitted
        assertNull(
            LocalMediaRepository.decideTrashedEntry(
                mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
                mimeType = "image/jpeg",
                name = ".trashed-1-IMG.jpg",
                path = "/storage/emulated/0/DCIM/Camera/.trashed-1-IMG.jpg",
                isPending = 1,
                size = 2048L,
                ownerPackage = "com.inferno.gallery",
                appPackage = "com.inferno.gallery",
                hasAllFilesAccess = true,
                showHiddenAlbums = false,
                isDirHidden = { false },
                fileExistsNonEmpty = { true },
                uriReadable = { true }
            )
        )

        // 2. Trashed file inside a .nomedia/hidden folder is excluded when showHiddenAlbums=false
        assertNull(
            LocalMediaRepository.decideTrashedEntry(
                mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
                mimeType = "image/jpeg",
                name = ".trashed-1-status.jpg",
                path = "/storage/emulated/0/WhatsApp/Media/.Statuses/.trashed-1-status.jpg",
                isPending = 0,
                size = 2048L,
                ownerPackage = "com.whatsapp",
                appPackage = "com.inferno.gallery",
                hasAllFilesAccess = true,
                showHiddenAlbums = false,
                isDirHidden = { true },
                fileExistsNonEmpty = { true },
                uriReadable = { true }
            )
        )

        // 3. Another app's MEDIA_TYPE=0 trashed row without All-Files access or readable URI is rejected
        assertNull(
            LocalMediaRepository.decideTrashedEntry(
                mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                mimeType = "image/jpeg",
                name = ".trashed-1-IMG.jpg",
                path = "",
                isPending = 0,
                size = 2048L,
                ownerPackage = "com.other.app",
                appPackage = "com.inferno.gallery",
                hasAllFilesAccess = false,
                showHiddenAlbums = false,
                isDirHidden = { false },
                fileExistsNonEmpty = { false },
                uriReadable = { false }
            )
        )

        // 4. Dead/missing file on disk with All-Files access is rejected even when MEDIA_TYPE=1
        assertNull(
            LocalMediaRepository.decideTrashedEntry(
                mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
                mimeType = "image/jpeg",
                name = ".trashed-1-gone.jpg",
                path = "/storage/emulated/0/DCIM/Camera/.trashed-1-gone.jpg",
                isPending = 0,
                size = 2048L,
                ownerPackage = "com.inferno.gallery",
                appPackage = "com.inferno.gallery",
                hasAllFilesAccess = true,
                showHiddenAlbums = false,
                isDirHidden = { false },
                fileExistsNonEmpty = { false },
                uriReadable = { true }
            )
        )

        // 5. Unreadable or zero-byte row is rejected
        assertNull(
            LocalMediaRepository.decideTrashedEntry(
                mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
                mimeType = "image/jpeg",
                name = ".trashed-1-unreadable.jpg",
                path = "",
                isPending = 0,
                size = 0L,
                ownerPackage = "com.other.app",
                appPackage = "com.inferno.gallery",
                hasAllFilesAccess = false,
                showHiddenAlbums = false,
                isDirHidden = { false },
                fileExistsNonEmpty = { false },
                uriReadable = { false }
            )
        )
    }

    @Test
    fun `decideTrashedEntry maps valid OEM type-0 trashed files to FILE URI and readable type-0 rows to canonical URIs`() {
        val oemImageOnDisk = LocalMediaRepository.decideTrashedEntry(
            mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
            mimeType = "image/jpeg",
            name = ".trashed-1-IMG.jpg",
            path = "/storage/emulated/0/DCIM/Camera/.trashed-1-IMG.jpg",
            isPending = 0,
            size = 4096L,
            ownerPackage = "com.other.app",
            appPackage = "com.inferno.gallery",
            hasAllFilesAccess = true,
            showHiddenAlbums = false,
            isDirHidden = { false },
            fileExistsNonEmpty = { true },
            uriReadable = { false }
        )
        assertEquals(
            LocalMediaRepository.TrashedDecision(isVideo = false, uriKind = LocalMediaRepository.TrashedUriKind.FILE),
            oemImageOnDisk
        )

        val standardVideo = LocalMediaRepository.decideTrashedEntry(
            mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
            mimeType = "video/mp4",
            name = ".trashed-1-VID.mp4",
            path = "",
            isPending = 0,
            size = 8192L,
            ownerPackage = "com.other.app",
            appPackage = "com.inferno.gallery",
            hasAllFilesAccess = false,
            showHiddenAlbums = false,
            isDirHidden = { false },
            fileExistsNonEmpty = { false },
            uriReadable = { it == LocalMediaRepository.TrashedUriKind.VIDEO }
        )
        assertEquals(
            LocalMediaRepository.TrashedDecision(isVideo = true, uriKind = LocalMediaRepository.TrashedUriKind.VIDEO),
            standardVideo
        )

        // OEM type-0 row without All-Files access but readable via images/media/<id> must remain visible in Trash.
        val unownedReadableType0 = LocalMediaRepository.decideTrashedEntry(
            mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
            mimeType = "image/jpeg",
            name = ".trashed-1-IMG_001.jpg",
            path = "",
            isPending = 0,
            size = 4096L,
            ownerPackage = "com.motorola.camera3",
            appPackage = "com.inferno.gallery",
            hasAllFilesAccess = false,
            showHiddenAlbums = false,
            isDirHidden = { false },
            fileExistsNonEmpty = { false },
            uriReadable = { it == LocalMediaRepository.TrashedUriKind.IMAGE }
        )
        assertEquals(
            LocalMediaRepository.TrashedDecision(isVideo = false, uriKind = LocalMediaRepository.TrashedUriKind.IMAGE),
            unownedReadableType0
        )

        val unownedReadableType0Video = LocalMediaRepository.decideTrashedEntry(
            mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
            mimeType = null,
            name = ".trashed-1-clip.mp4",
            path = "",
            isPending = 0,
            size = 4096L,
            ownerPackage = "com.motorola.camera3",
            appPackage = "com.inferno.gallery",
            hasAllFilesAccess = false,
            showHiddenAlbums = false,
            isDirHidden = { false },
            fileExistsNonEmpty = { false },
            uriReadable = { it == LocalMediaRepository.TrashedUriKind.VIDEO }
        )
        assertEquals(
            LocalMediaRepository.TrashedDecision(isVideo = true, uriKind = LocalMediaRepository.TrashedUriKind.VIDEO),
            unownedReadableType0Video
        )
    }

    @Test
    fun `stripTrashedPrefix recovers original filename`() {
        assertEquals("IMG_20260101.jpg", MediaUriUtils.stripTrashedPrefix(".trashed-1767225600-IMG_20260101.jpg"))
        assertNull(MediaUriUtils.stripTrashedPrefix("IMG_20260101.jpg"))
    }

    @Test
    fun `NoMediaUtils allows system trash storage root while keeping dot subfolders hidden`() {
        assertFalse(
            NoMediaUtils.isDirectoryHiddenByNoMedia(File("/storage/emulated/0/.trash-storage/Download"))
        )
        assertTrue(
            NoMediaUtils.isDirectoryHiddenByNoMedia(File("/storage/emulated/0/.trash-storage/.Secret"))
        )
    }

    @Test
    fun `buildMediaSyncSelection includes trashed rows for all-media sync`() {
        val allSelection = LocalMediaRepository.buildMediaSyncSelection(null)
        org.junit.Assert.assertTrue(allSelection != null && allSelection.contains(MediaStore.MediaColumns.IS_TRASHED))
        org.junit.Assert.assertTrue(allSelection != null && allSelection.contains(MediaStore.MediaColumns.MIME_TYPE))
        org.junit.Assert.assertTrue(allSelection != null && allSelection.contains("image/%"))
        org.junit.Assert.assertTrue(allSelection != null && allSelection.contains("video/%"))
        assertNull(LocalMediaRepository.buildMediaSyncSelection("Trash"))
        val folderSelection = LocalMediaRepository.buildMediaSyncSelection("Camera")
        org.junit.Assert.assertTrue(folderSelection != null && !folderSelection.contains(MediaStore.MediaColumns.IS_TRASHED))
        org.junit.Assert.assertTrue(folderSelection != null && folderSelection.contains(MediaStore.MediaColumns.MIME_TYPE))

        val activeIdsSelection = LocalMediaRepository.buildActiveMediaIdsSelection()
        org.junit.Assert.assertTrue(activeIdsSelection.contains(MediaStore.MediaColumns.IS_PENDING))
        org.junit.Assert.assertTrue(activeIdsSelection.contains(MediaStore.MediaColumns.MIME_TYPE))
        org.junit.Assert.assertTrue(activeIdsSelection.contains("%.jpg"))
        org.junit.Assert.assertTrue(activeIdsSelection.contains("%.mp4"))
    }

    @Test
    fun `trashed rw2 pef srw raw photos with reset mediaType 0 are classified as images`() {
        for (ext in listOf("rw2", "pef", "srw")) {
            assertEquals(
                false,
                LocalMediaRepository.classifyTrashedMedia(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_NONE,
                    null,
                    ".trashed-1731690000-raw.$ext",
                    ""
                )
            )
        }
    }
}
