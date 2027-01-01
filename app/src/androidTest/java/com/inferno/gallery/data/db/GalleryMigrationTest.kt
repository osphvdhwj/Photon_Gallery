package com.inferno.gallery.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        GalleryDatabase::class.java
    )

    private fun insertCoreMediaRow(db: SupportSQLiteDatabase, id: Long = 1L) {
        db.execSQL(
            """
            INSERT OR REPLACE INTO core_media (
                id, uriString, filePath, bucketName, dateAdded, dateModified, size,
                name, mimeType, isVideo, durationMs, is_indexed_ocr
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>(
                id,
                "content://media/external/images/media/$id",
                "/storage/emulated/0/DCIM/Camera/IMG_$id.jpg",
                "Camera",
                1700000000L,
                1700000001L,
                12345L,
                "IMG_$id.jpg",
                "image/jpeg",
                0,
                null,
                false
            )
        )
    }

    @Test
    fun migrateFrom8To35_preservesCoreVaultAndEmbeddingRows() {
        helper.createDatabase(TEST_DB, 8).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                """
                INSERT INTO vault_media (
                    originalUri, originalPath, originalBucket, originalRelativePath,
                    fileName, vaultFileName, mimeType, isVideo, durationMs, size,
                    dateAdded, dateModified, dateHidden
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    "content://media/external/images/media/2",
                    "/storage/emulated/0/DCIM/Camera/IMG_2.jpg",
                    "Camera",
                    "DCIM/Camera",
                    "IMG_2.jpg",
                    "vault_IMG_2.jpg",
                    "image/jpeg",
                    0,
                    null,
                    2048L,
                    1700000100L,
                    1700000101L,
                    1700000200L
                )
            )
            db.execSQL(
                "INSERT INTO media_embeddings (mediaId, embedding) VALUES (?, ?)",
                arrayOf<Any?>(1L, byteArrayOf(1, 2, 3, 4))
            )
            db.execSQL(
                """
                INSERT INTO telegram_backups (
                    mediaId, telegramFileId, telegramThumbFileId, telegramMessageId,
                    backupStatus, backupTimestamp
                ) VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(1L, "tg-file-1", null, null, "DONE", 1700000300L)
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 35, true, *DatabaseProvider.allMigrations()).use { db ->
            db.query(
                """
                SELECT id, uriString, filePath, bucketName, dateAdded, dateModified, size,
                       name, is_indexed_faces, trashedAt, faceFocalX, faceFocalY
                FROM core_media WHERE id = 1
                """.trimIndent()
            ).use { cursor ->
                assertTrue("core_media row must survive migration", cursor.moveToFirst())
                assertEquals("content://media/external/images/media/1", cursor.getString(1))
                assertEquals("/storage/emulated/0/DCIM/Camera/IMG_1.jpg", cursor.getString(2))
                assertEquals("Camera", cursor.getString(3))
                assertEquals(1700000000L, cursor.getLong(4))
                assertEquals(1700000001L, cursor.getLong(5))
                assertEquals(12345L, cursor.getLong(6))
                assertEquals("IMG_1.jpg", cursor.getString(7))
                assertEquals(0, cursor.getInt(8))
                assertEquals(0L, cursor.getLong(9))
                assertTrue(cursor.isNull(10))
                assertTrue(cursor.isNull(11))
            }

            db.query(
                """
                SELECT originalUri, originalRelativePath, fileName, size, dateModified
                FROM vault_media LIMIT 1
                """.trimIndent()
            ).use { cursor ->
                assertTrue("vault_media row must survive migration", cursor.moveToFirst())
                assertEquals("content://media/external/images/media/2", cursor.getString(0))
                assertEquals("DCIM/Camera", cursor.getString(1))
                assertEquals("IMG_2.jpg", cursor.getString(2))
                assertEquals(2048L, cursor.getLong(3))
                assertEquals(1700000101L, cursor.getLong(4))
            }

            db.query("SELECT embedding, dateModified, size FROM media_embeddings WHERE mediaId = 1").use { cursor ->
                assertTrue("media_embeddings row must survive migration", cursor.moveToFirst())
                assertEquals(listOf<Byte>(1, 2, 3, 4), cursor.getBlob(0).toList())
                assertEquals(0L, cursor.getLong(1))
                assertEquals(0L, cursor.getLong(2))
            }

            assertTableExists(db, "geocoded_locations")
            assertTableExists(db, "aesthetic_scores")
            assertTableExists(db, "cloud_media")
            assertTableExists(db, "image_fts")
            assertTriggerExists(db, "core_media_fts_delete")
            assertTriggerExists(db, "core_media_gemma2_embeddings_delete")
            assertTriggerExists(db, "core_media_doc_classifications_delete")
        }
    }

    @Test
    fun migrateFrom13To16_addsTelegramColumnsAndPreservesRows() {
        helper.createDatabase(TEST_DB, 13).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                """
                INSERT INTO telegram_backups (
                    mediaId, telegramFileId, telegramThumbFileId, telegramMessageId,
                    backupStatus, backupTimestamp
                ) VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(1L, "tg-file-1", "tg-thumb-1", 42L, "DONE", 1700000300L)
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 16, true, *DatabaseProvider.allMigrations()).use { db ->
            db.query(
                """
                SELECT telegramFileId, backupStatus, viewCount, lastViewedAt, retryCount, nextRetryAt
                FROM telegram_backups WHERE mediaId = 1
                """.trimIndent()
            ).use { cursor ->
                assertTrue("telegram_backups row must survive migration", cursor.moveToFirst())
                assertEquals("tg-file-1", cursor.getString(0))
                assertEquals("DONE", cursor.getString(1))
                assertEquals(0L, cursor.getLong(2))
                assertEquals(0L, cursor.getLong(3))
                assertEquals(0L, cursor.getLong(4))
                assertEquals(0L, cursor.getLong(5))
            }
            db.query("SELECT name FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
            }
        }
    }

    @Test
    fun migrateFrom14To16_keepsExistingTelegramColumnsAndValues() {
        helper.createDatabase(TEST_DB, 14).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                """
                INSERT INTO telegram_backups (
                    mediaId, telegramFileId, telegramThumbFileId, telegramMessageId,
                    backupStatus, backupTimestamp, viewCount, lastViewedAt
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(1L, "tg-file-1", null, null, "DONE", 1700000300L, 7L, 8L)
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 16, true, *DatabaseProvider.allMigrations()).use { db ->
            db.query(
                "SELECT viewCount, lastViewedAt, retryCount, nextRetryAt FROM telegram_backups WHERE mediaId = 1"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7L, cursor.getLong(0))
                assertEquals(8L, cursor.getLong(1))
                assertEquals(0L, cursor.getLong(2))
                assertEquals(0L, cursor.getLong(3))
            }
        }
    }

    @Test
    fun migrateFrom18To19_addsFaceAndLocationSchemaAndPreservesData() {
        helper.createDatabase(TEST_DB, 18).use { db ->
            insertCoreMediaRow(db, 1L)
        }

        helper.runMigrationsAndValidate(TEST_DB, 19, true, *DatabaseProvider.allMigrations()).use { db ->
            assertTableExists(db, "faces")
            assertTableExists(db, "geocoded_locations")
            val columns = columnNames(db, "core_media")
            assertTrue(columns.contains("faceFocalX"))
            assertTrue(columns.contains("faceFocalY"))
            db.query("SELECT name FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
            }
        }
    }

    @Test
    fun migrateFrom18To35_preservesDataAndHealsLegacySchema() {
        helper.createDatabase(TEST_DB, 18).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                "INSERT INTO media_embeddings (mediaId, embedding, dateModified, size) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(1L, byteArrayOf(9, 8, 7), 1700000001L, 12345L)
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 35, true, *DatabaseProvider.allMigrations()).use { db ->
            val columns = columnNames(db, "core_media")
            assertTrue(columns.contains("faceFocalX"))
            assertTrue(columns.contains("faceFocalY"))
            assertTableExists(db, "geocoded_locations")
            db.query("SELECT name, size FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
                assertEquals(12345L, cursor.getLong(1))
            }
            db.query("SELECT embedding FROM media_embeddings WHERE mediaId = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(listOf<Byte>(9, 8, 7), cursor.getBlob(0).toList())
            }
            assertTriggerExists(db, "core_media_fts_delete")
            assertTriggerExists(db, "core_media_ocr_layouts_delete")
        }
    }

    @Test
    fun migrateFrom33To35_createsCloudAndAestheticTablesAndPreservesCore() {
        helper.createDatabase(TEST_DB, 33).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                "UPDATE core_media SET bucketName = 'Trash', trashedAt = 0 WHERE id = 1"
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 35, true, *DatabaseProvider.allMigrations()).use { db ->
            assertTableExists(db, "cloud_media")
            assertTableExists(db, "cloud_transfer_queue")
            assertTableExists(db, "cloud_album_rules")
            assertTableExists(db, "aesthetic_scores")
            db.query("SELECT name, bucketName, trashedAt FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
                assertEquals("Trash", cursor.getString(1))
                assertEquals(0L, cursor.getLong(2))
            }
        }
    }

    @Test
    fun migrateFrom33To34_createsCloudSchemaAndPreservesCore() {
        helper.createDatabase(TEST_DB, 33).use { db ->
            insertCoreMediaRow(db, 1L)
        }

        helper.runMigrationsAndValidate(TEST_DB, 34, true, *DatabaseProvider.allMigrations()).use { db ->
            assertTableExists(db, "cloud_media")
            assertTableExists(db, "cloud_transfer_queue")
            assertTableExists(db, "cloud_album_rules")
            db.query("SELECT name, size FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
                assertEquals(12345L, cursor.getLong(1))
            }
        }
    }

    @Test
    fun migrateFrom34To35_preservesCloudRowsAndCreatesAestheticScores() {
        helper.createDatabase(TEST_DB, 34).use { db ->
            insertCoreMediaRow(db, 1L)
            db.execSQL(
                """
                INSERT INTO cloud_media (
                    cloudId, syntheticMediaId, remotePath, bucketName, fileName, isVideo,
                    sizeBytes, dateAdded, dateModified, previewSizeBytes,
                    cachedOriginalSizeBytes, cachedLastAccessedAt, syncState, isPinned,
                    lastSyncedAt, retryCount
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    "cloud-1", -1001L, "/Photos/Camera/IMG_1.jpg", "Camera", "IMG_1.jpg", 0,
                    12345L, 1700000000L, 1700000001L, 100L,
                    0L, 0L, "SYNCED", 0,
                    1700000300L, 0
                )
            )
            db.execSQL(
                """
                INSERT INTO cloud_transfer_queue (
                    cloudId, transferType, localPath, remotePath, totalBytes,
                    bytesTransferred, status, priority, retryCount, nextRetryAt,
                    createdAt, updatedAt
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    "cloud-1", "UPLOAD", "/tmp/IMG_1.jpg", "/Photos/Camera/IMG_1.jpg", 12345L,
                    12345L, "COMPLETED", 0, 0, 0L,
                    1700000300L, 1700000301L
                )
            )
            db.execSQL(
                "INSERT INTO cloud_album_rules (bucketName, syncEnabled, isPinnedOffline) VALUES (?, ?, ?)",
                arrayOf<Any?>("Camera", 1, 0)
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 35, true, *DatabaseProvider.allMigrations()).use { db ->
            assertTableExists(db, "aesthetic_scores")
            db.query("SELECT remotePath, sizeBytes, syncState FROM cloud_media WHERE cloudId = 'cloud-1'").use { cursor ->
                assertTrue("cloud_media row must survive migration", cursor.moveToFirst())
                assertEquals("/Photos/Camera/IMG_1.jpg", cursor.getString(0))
                assertEquals(12345L, cursor.getLong(1))
                assertEquals("SYNCED", cursor.getString(2))
            }
            db.query("SELECT transferType, status FROM cloud_transfer_queue WHERE cloudId = 'cloud-1'").use { cursor ->
                assertTrue("cloud_transfer_queue row must survive migration", cursor.moveToFirst())
                assertEquals("UPLOAD", cursor.getString(0))
                assertEquals("COMPLETED", cursor.getString(1))
            }
            db.query("SELECT syncEnabled FROM cloud_album_rules WHERE bucketName = 'Camera'").use { cursor ->
                assertTrue("cloud_album_rules row must survive migration", cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            db.query("SELECT name FROM core_media WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("IMG_1.jpg", cursor.getString(0))
            }
        }
    }

    @Test
    fun everyExportedSchemaVersion_upgradesTo35AndPreservesRecords() {
        val exportedVersions = (8..14) + (16..35)
        for (version in exportedVersions) {
            val dbName = "gallery-migration-$version.db"
            try {
                helper.createDatabase(dbName, version).use { db ->
                    seedPreservedRows(db, version)
                }

                helper.runMigrationsAndValidate(
                    dbName,
                    35,
                    true,
                    *DatabaseProvider.allMigrations()
                ).use { db ->
                    verifyPreservedRows(db, version)
                    if (version < 35) {
                        assertTableExists(db, "image_fts")
                        assertTriggerExists(db, "core_media_fts_delete")
                        assertTriggerExists(db, "core_media_spheres_delete")
                        assertTriggerExists(db, "core_media_doc_classifications_delete")
                        assertTriggerExists(db, "core_media_ocr_layouts_delete")
                        assertTriggerExists(db, "core_media_gemma2_embeddings_delete")
                    }
                }
            } finally {
                InstrumentationRegistry.getInstrumentation().context.deleteDatabase(dbName)
            }
        }
    }

    @Test
    fun shortcutMigrationsFrom22And23_removeRemovedFaceTablesAndPreserveRecords() {
        val cases = listOf(22 to 24, 23 to 24, 22 to 25, 23 to 25)
        for ((from, to) in cases) {
            val dbName = "gallery-migration-shortcut-$from-$to.db"
            try {
                helper.createDatabase(dbName, from).use { db ->
                    insertCoreMediaRow(db, 1L)
                    db.execSQL(
                        "INSERT INTO media_embeddings (mediaId, embedding, dateModified, size) VALUES (?, ?, ?, ?)",
                        arrayOf<Any?>(1L, byteArrayOf(1, 2, 3), 1700000001L, 12345L)
                    )
                }

                helper.runMigrationsAndValidate(
                    dbName,
                    to,
                    true,
                    *DatabaseProvider.allMigrations()
                ).use { db ->
                    assertTableDoesNotExist(db, "faces")
                    assertTableDoesNotExist(db, "person_clusters")
                    db.query("SELECT name, size FROM core_media WHERE id = 1").use { cursor ->
                        assertTrue("core_media row must survive $from->$to", cursor.moveToFirst())
                        assertEquals("IMG_1.jpg", cursor.getString(0))
                        assertEquals(12345L, cursor.getLong(1))
                    }
                    db.query("SELECT embedding FROM media_embeddings WHERE mediaId = 1").use { cursor ->
                        assertTrue("media_embeddings row must survive $from->$to", cursor.moveToFirst())
                        assertEquals(listOf<Byte>(1, 2, 3), cursor.getBlob(0).toList())
                    }
                }
            } finally {
                InstrumentationRegistry.getInstrumentation().context.deleteDatabase(dbName)
            }
        }
    }

    private fun seedPreservedRows(db: SupportSQLiteDatabase, version: Int) {
        insertCoreMediaRow(db, 1L)
        db.execSQL(
            """
            INSERT INTO vault_media (
                originalUri, originalPath, originalBucket, originalRelativePath,
                fileName, vaultFileName, mimeType, isVideo, durationMs, size,
                dateAdded, dateModified, dateHidden
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>(
                "content://media/external/images/media/2",
                "/storage/emulated/0/DCIM/Camera/IMG_2.jpg",
                "Camera",
                "DCIM/Camera",
                "IMG_2.jpg",
                "vault_IMG_2.jpg",
                "image/jpeg",
                0,
                null,
                2048L,
                1700000100L,
                1700000101L,
                1700000200L
            )
        )
        if (version >= 11) {
            db.execSQL(
                "INSERT INTO media_embeddings (mediaId, embedding, dateModified, size) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(1L, byteArrayOf(1, 2, 3), 1700000001L, 12345L)
            )
        } else {
            db.execSQL(
                "INSERT INTO media_embeddings (mediaId, embedding) VALUES (?, ?)",
                arrayOf<Any?>(1L, byteArrayOf(1, 2, 3))
            )
        }
        if (version >= 12) {
            db.execSQL(
                "INSERT INTO media_embedding_status (mediaId, status, dateModified, size, updatedAt) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>(1L, "INDEXED", 1700000001L, 12345L, 1700000400L)
            )
        }
        if (version >= 19) {
            db.execSQL(
                "INSERT INTO geocoded_locations (mediaId, placeName, adminArea, timestampMs) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(1L, "Paris", "Ile-de-France", 1700000600L)
            )
        }
        if (version >= 26) {
            db.execSQL(
                "INSERT INTO photo_spheres (mediaId, isSphere) VALUES (?, ?)",
                arrayOf<Any?>(1L, 1)
            )
        }
        if (version >= 27) {
            db.execSQL(
                "INSERT INTO persons (id, name, isHidden, isFavorite, isPromoted, faceCount, createdAt) VALUES (?, ?, 0, 0, 0, ?, ?)",
                arrayOf<Any?>(10L, "Alice", 1, 1700000700L)
            )
            db.execSQL(
                "INSERT INTO persons (id, name, isHidden, isFavorite, isPromoted, faceCount, createdAt) VALUES (?, ?, 0, 0, 0, ?, ?)",
                arrayOf<Any?>(11L, "Bob", 0, 1700000701L)
            )
            db.execSQL(
                """
                INSERT INTO faces (
                    mediaId, personId, bboxLeft, bboxTop, bboxRight, bboxBottom,
                    qualityScore, isExemplar, embedding
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(1L, 10L, 0.1, 0.2, 0.3, 0.4, 0.9, 1, byteArrayOf(4, 5, 6))
            )
            db.execSQL(
                "INSERT INTO media_face_status (mediaId, faceCount, scannedAt) VALUES (?, ?, ?)",
                arrayOf<Any?>(1L, 2, 1700000500L)
            )
        }
        if (version >= 28) {
            db.execSQL(
                "INSERT INTO person_merge_suggestions (personIdA, personIdB, similarity, status, createdAt) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>(10L, 11L, 0.75, "PENDING", 1700000800L)
            )
        }
        if (version >= 29) {
            db.execSQL(
                "INSERT INTO document_classifications (mediaId, category) VALUES (?, ?)",
                arrayOf<Any?>(1L, "Receipt")
            )
        }
        if (version >= 30) {
            db.execSQL(
                "INSERT INTO ignored_face_exemplars (embedding, createdAt) VALUES (?, ?)",
                arrayOf<Any?>(byteArrayOf(7, 8), 1700000900L)
            )
        }
        if (version >= 31) {
            db.execSQL(
                """
                INSERT INTO ocr_layouts (
                    mediaId, dateModified, imageWidth, imageHeight, layoutBlob, updatedAtMs
                ) VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(1L, 1700000001L, 100, 200, byteArrayOf(9, 10), 1700001000L)
            )
        }
        if (version >= 32) {
            db.execSQL(
                "INSERT INTO media_embeddings_gemma2 (mediaId, embedding, dateModified, size) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(1L, byteArrayOf(11, 12), 1700000001L, 12345L)
            )
        }
    }

    private fun verifyPreservedRows(db: SupportSQLiteDatabase, version: Int) {
        db.query("SELECT name, size, dateAdded, dateModified FROM core_media WHERE id = 1").use { cursor ->
            assertTrue("core_media row must survive $version->35", cursor.moveToFirst())
            assertEquals("IMG_1.jpg", cursor.getString(0))
            assertEquals(12345L, cursor.getLong(1))
            assertEquals(1700000000L, cursor.getLong(2))
            assertEquals(1700000001L, cursor.getLong(3))
        }
        db.query(
            "SELECT originalUri, originalRelativePath, fileName, size, dateModified FROM vault_media WHERE fileName = 'IMG_2.jpg'"
        ).use { cursor ->
            assertTrue("vault_media row must survive $version->35", cursor.moveToFirst())
            assertEquals("content://media/external/images/media/2", cursor.getString(0))
            assertEquals("DCIM/Camera", cursor.getString(1))
            assertEquals("IMG_2.jpg", cursor.getString(2))
            assertEquals(2048L, cursor.getLong(3))
            assertEquals(1700000101L, cursor.getLong(4))
        }
        db.query("SELECT embedding, dateModified, size FROM media_embeddings WHERE mediaId = 1").use { cursor ->
            assertTrue("media_embeddings row must survive $version->35", cursor.moveToFirst())
            assertEquals(listOf<Byte>(1, 2, 3), cursor.getBlob(0).toList())
            if (version >= 11) {
                assertEquals(1700000001L, cursor.getLong(1))
                assertEquals(12345L, cursor.getLong(2))
            } else {
                assertEquals(0L, cursor.getLong(1))
                assertEquals(0L, cursor.getLong(2))
            }
        }
        if (version >= 12) {
            db.query("SELECT status, dateModified, size, updatedAt FROM media_embedding_status WHERE mediaId = 1").use { cursor ->
                assertTrue("media_embedding_status row must survive $version->35", cursor.moveToFirst())
                assertEquals("INDEXED", cursor.getString(0))
                assertEquals(1700000001L, cursor.getLong(1))
                assertEquals(12345L, cursor.getLong(2))
                assertEquals(1700000400L, cursor.getLong(3))
            }
        }
        if (version >= 19) {
            db.query("SELECT placeName, adminArea, timestampMs FROM geocoded_locations WHERE mediaId = 1").use { cursor ->
                assertTrue("geocoded_locations row must survive $version->35", cursor.moveToFirst())
                assertEquals("Paris", cursor.getString(0))
                assertEquals("Ile-de-France", cursor.getString(1))
                assertEquals(1700000600L, cursor.getLong(2))
            }
        }
        if (version >= 26) {
            db.query("SELECT isSphere FROM photo_spheres WHERE mediaId = 1").use { cursor ->
                assertTrue("photo_spheres row must survive $version->35", cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        if (version >= 27) {
            db.query("SELECT name FROM persons WHERE id = 10").use { cursor ->
                assertTrue("persons row must survive $version->35", cursor.moveToFirst())
                assertEquals("Alice", cursor.getString(0))
            }
            db.query("SELECT embedding, personId FROM faces WHERE mediaId = 1").use { cursor ->
                assertTrue("faces row must survive $version->35", cursor.moveToFirst())
                assertEquals(listOf<Byte>(4, 5, 6), cursor.getBlob(0).toList())
                assertEquals(10L, cursor.getLong(1))
            }
            db.query("SELECT faceCount, scannedAt FROM media_face_status WHERE mediaId = 1").use { cursor ->
                assertTrue("media_face_status row must survive $version->35", cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
                assertEquals(1700000500L, cursor.getLong(1))
            }
        }
        if (version >= 28) {
            db.query("SELECT similarity, status FROM person_merge_suggestions WHERE personIdA = 10 AND personIdB = 11").use { cursor ->
                assertTrue("person_merge_suggestions row must survive $version->35", cursor.moveToFirst())
                assertEquals(0.75, cursor.getDouble(0), 0.0001)
                assertEquals("PENDING", cursor.getString(1))
            }
        }
        if (version >= 29) {
            db.query("SELECT COUNT(*) FROM document_classifications WHERE mediaId = 1 AND category = 'Receipt'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("document_classifications row must survive $version->35", 1, cursor.getInt(0))
            }
        }
        if (version >= 30) {
            db.query("SELECT embedding FROM ignored_face_exemplars LIMIT 1").use { cursor ->
                assertTrue("ignored_face_exemplars row must survive $version->35", cursor.moveToFirst())
                assertEquals(listOf<Byte>(7, 8), cursor.getBlob(0).toList())
            }
        }
        if (version >= 31) {
            db.query("SELECT imageWidth, layoutBlob FROM ocr_layouts WHERE mediaId = 1").use { cursor ->
                assertTrue("ocr_layouts row must survive $version->35", cursor.moveToFirst())
                assertEquals(100, cursor.getInt(0))
                assertEquals(listOf<Byte>(9, 10), cursor.getBlob(1).toList())
            }
        }
        if (version >= 32) {
            db.query("SELECT embedding, dateModified, size FROM media_embeddings_gemma2 WHERE mediaId = 1").use { cursor ->
                assertTrue("media_embeddings_gemma2 row must survive $version->35", cursor.moveToFirst())
                assertEquals(listOf<Byte>(11, 12), cursor.getBlob(0).toList())
                assertEquals(1700000001L, cursor.getLong(1))
                assertEquals(12345L, cursor.getLong(2))
            }
        }
    }

    @Test
    fun everyExportedSchemaVersionMigratesTo35AndPreservesCoreMedia() {
        // Version 15 has no exported Room schema asset. Exercise every other
        // checked-in historical schema so migration paths cannot silently rot.
        val exportedVersions = (8..14).toList() + (16..35).toList()
        exportedVersions.forEach { startVersion ->
            val databaseName = "gallery-migration-${startVersion}-to-35.db"
            helper.createDatabase(databaseName, startVersion).use { db ->
                insertCoreMediaRow(db, 1L)
            }
            helper.runMigrationsAndValidate(
                databaseName,
                35,
                true,
                *DatabaseProvider.allMigrations()
            ).use { db ->
                assertTableExists(db, "aesthetic_scores")
                assertTableExists(db, "cloud_media")
                assertTableExists(db, "cloud_transfer_queue")
                assertTableExists(db, "photo_spheres")
                assertTableExists(db, "document_classifications")
                assertTableExists(db, "ocr_layouts")
                if (startVersion < 35) {
                    assertTableExists(db, "image_fts")

                    assertTriggerExists(db, "core_media_fts_delete")
                    assertTriggerExists(db, "core_media_spheres_delete")
                    assertTriggerExists(db, "core_media_doc_classifications_delete")
                    assertTriggerExists(db, "core_media_ocr_layouts_delete")
                    assertTriggerExists(db, "core_media_gemma2_embeddings_delete")
                }

                db.query("SELECT name FROM core_media WHERE id = 1").use { cursor ->
                    assertTrue("core_media row must survive migration from v$startVersion", cursor.moveToFirst())
                    assertEquals("IMG_1.jpg", cursor.getString(0))
                }
            }
        }
    }

    private fun columnNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                names.add(cursor.getString(nameIndex))
            }
        }
        return names
    }

    private fun assertTableExists(db: SupportSQLiteDatabase, table: String) {
        db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf<Any?>(table)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Table $table must exist", 1, cursor.getInt(0))
        }
    }

    private fun assertTableDoesNotExist(db: SupportSQLiteDatabase, table: String) {
        db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf<Any?>(table)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Table $table must not exist", 0, cursor.getInt(0))
        }
    }

    private fun assertTriggerExists(db: SupportSQLiteDatabase, trigger: String) {
        db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name = ?",
            arrayOf<Any?>(trigger)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Trigger $trigger must exist", 1, cursor.getInt(0))
        }
    }

    companion object {
        private const val TEST_DB = "gallery-migration-test.db"
    }
}
