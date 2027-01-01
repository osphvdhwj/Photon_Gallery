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
                assertTableExists(db, "image_fts")

                assertTriggerExists(db, "core_media_fts_delete")
                assertTriggerExists(db, "core_media_spheres_delete")
                assertTriggerExists(db, "core_media_doc_classifications_delete")
                assertTriggerExists(db, "core_media_ocr_layouts_delete")
                assertTriggerExists(db, "core_media_gemma2_embeddings_delete")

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
