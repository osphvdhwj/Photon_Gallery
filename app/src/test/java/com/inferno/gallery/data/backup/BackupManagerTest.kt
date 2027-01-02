package com.inferno.gallery.data.backup

import com.inferno.gallery.data.SettingsRepository
import com.inferno.gallery.data.SettingsRepository.TypedSettingValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupManagerTest {

    private fun sampleSettings() = linkedMapOf<String, TypedSettingValue>(
        "theme_mode" to TypedSettingValue.StringVal("DARK"),
        "use_amoled_black" to TypedSettingValue.BoolVal(true),
        "grid_cells_count" to TypedSettingValue.IntVal(4),
        "thumbnail_corner_radius" to TypedSettingValue.FloatVal(12.5f),
        "app_lock_timeout_seconds" to TypedSettingValue.LongVal(60L),
        "album_custom_covers" to TypedSettingValue.StringVal("{\"Trip\":\"content://cover\"}"),
        "pinned_folders" to TypedSettingValue.StringVal("[\"Camera\"]"),
        "excluded_folders" to TypedSettingValue.StringVal("[\"/storage/emulated/0/Secret\"]"),
        "ocr_indexing_enabled" to TypedSettingValue.BoolVal(true),
        "ai_smart_folder_mode" to TypedSettingValue.StringVal("INCLUDE")
    )

    @Test
    fun encodeDecodeRoundTripVerifiesChecksumAndCategories() {
        val encoded = BackupCodec.encode(
            settings = sampleSettings(),
            categories = setOf(BackupCategory.SETTINGS, BackupCategory.ORGANIZATION),
            appVersion = "4.4.5",
            appVersionCode = 23,
            createdAtMs = 1700000000000L
        )
        val decoded = BackupCodec.decode(encoded)
        assertTrue(decoded.checksumVerified)
        assertFalse(decoded.metadata.legacy)
        assertEquals(2, decoded.metadata.schemaVersion)
        assertEquals("4.4.5", decoded.metadata.appVersion)
        assertEquals(23, decoded.metadata.appVersionCode)
        assertEquals(1700000000000L, decoded.metadata.createdAtMs)
        assertEquals(setOf(BackupCategory.SETTINGS, BackupCategory.ORGANIZATION), decoded.metadata.categories)
        assertTrue(decoded.settings.containsKey("theme_mode"))
        assertTrue(decoded.settings.containsKey("album_custom_covers"))
        // Indexing settings were excluded by the selected categories.
        assertFalse(decoded.settings.containsKey("ocr_indexing_enabled"))
        assertFalse(decoded.settings.containsKey("excluded_folders"))
        assertEquals(TypedSettingValue.StringVal("DARK"), decoded.settings["theme_mode"])
    }

    @Test
    fun tamperedBackupFailsIntegrityCheck() {
        val encoded = BackupCodec.encode(sampleSettings(), BackupCategory.ALL, appVersion = "4.4.5", appVersionCode = 23)
        val tampered = encoded.replace("DARK", "LIGHT")
        val message = try {
            BackupCodec.decode(tampered)
            ""
        } catch (e: BackupException) {
            e.message ?: ""
        }
        assertTrue(message.contains("integrity", ignoreCase = true))
    }

    @Test
    fun rejectsInvalidAndUnsupportedBackups() {
        fun failMessage(json: String): String = try {
            BackupCodec.decode(json)
            ""
        } catch (e: BackupException) {
            e.message ?: ""
        }
        assertTrue(failMessage("not json").contains("valid JSON"))
        assertTrue(failMessage("""{"app":"OtherApp","settings":{}}""").contains("Photon Gallery"))
        assertTrue(
            failMessage(
                """{"app":"PhotonGallery","format":"photon-app-backup","schemaVersion":99,"settings":{}}"""
            ).contains("schema version")
        )
    }

    @Test
    fun legacySettingsBackupStillDecodes() {
        val legacy = SettingsRepository.encodeSettingsMapToJson(
            mapOf(
                "theme_mode" to "DARK",
                "grid_cells_count" to 4,
                SettingsRepository.ONBOARDING_COMPLETED.name to true
            ),
            exportedAtMs = 1600000000000L
        )
        val decoded = BackupCodec.decode(legacy)
        assertTrue(decoded.metadata.legacy)
        assertFalse(decoded.checksumVerified)
        assertEquals(1600000000000L, decoded.metadata.createdAtMs)
        assertEquals(TypedSettingValue.StringVal("DARK"), decoded.settings["theme_mode"])
        assertFalse(decoded.settings.containsKey(SettingsRepository.ONBOARDING_COMPLETED.name))
    }

    @Test
    fun categoryClassificationSeparatesOrganizationAndIndexing() {
        assertEquals(BackupCategory.ORGANIZATION, BackupCategoryClassifier.categoryOf("album_custom_covers"))
        assertEquals(BackupCategory.ORGANIZATION, BackupCategoryClassifier.categoryOf("pinned_folders"))
        assertEquals(BackupCategory.INDEXING, BackupCategoryClassifier.categoryOf("excluded_folders"))
        assertEquals(BackupCategory.INDEXING, BackupCategoryClassifier.categoryOf("ocr_indexing_enabled"))
        assertEquals(BackupCategory.INDEXING, BackupCategoryClassifier.categoryOf("ai_smart_folder_mode"))
        assertEquals(BackupCategory.SETTINGS, BackupCategoryClassifier.categoryOf("theme_mode"))
    }

    private fun info(name: String, ageDays: Int, sizeBytes: Long = 1000L): BackupFileInfo {
        val now = 1_700_000_000_000L
        return BackupFileInfo(
            file = File(name),
            name = name,
            sizeBytes = sizeBytes,
            modifiedAtMs = now - ageDays * 24L * 60L * 60L * 1000L,
            isSafety = name.startsWith(BackupManager.SAFETY_PREFIX)
        )
    }

    @Test
    fun retentionKeepsNewestProtectedAndConfiguredCount() {
        val now = 1_700_000_000_000L
        val files = listOf(
            info("photon-backup-4.json", 0),
            info("photon-backup-3.json", 1),
            info("photon-backup-2.json", 2),
            info("photon-backup-1.json", 3)
        )
        val deletions = BackupRetention.selectDeletions(
            files, RetentionPolicy(keepLatest = 2, maxAgeDays = 0, maxTotalBytes = 0), now,
            protectedName = "photon-backup-2.json"
        )
        assertFalse(deletions.contains("photon-backup-4.json"))
        assertFalse(deletions.contains("photon-backup-3.json"))
        assertFalse(deletions.contains("photon-backup-2.json"))
        assertTrue(deletions.contains("photon-backup-1.json"))
    }

    @Test
    fun retentionRemovesOldBackupsByAgeAndSize() {
        val now = 1_700_000_000_000L
        val files = listOf(
            info("photon-backup-new.json", 0, 400),
            info("photon-backup-old.json", 40, 400),
            info("photon-backup-mid.json", 5, 400)
        )
        val byAge = BackupRetention.selectDeletions(
            files, RetentionPolicy(keepLatest = 10, maxAgeDays = 30, maxTotalBytes = 0), now, null
        )
        assertEquals(listOf("photon-backup-old.json"), byAge)

        val bySize = BackupRetention.selectDeletions(
            listOf(
                info("new.json", 0, 400),
                info("mid.json", 1, 400),
                info("small.json", 2, 400)
            ),
            RetentionPolicy(keepLatest = 10, maxAgeDays = 0, maxTotalBytes = 500), now, null
        )
        assertFalse(bySize.contains("new.json"))
        assertTrue(bySize.contains("small.json"))
    }

    @Test
    fun retentionNeverDeletesNewestOrProtectedBackup() {
        val now = 1_700_000_000_000L
        val files = listOf(info("photon-backup-only.json", 100))
        val deletions = BackupRetention.selectDeletions(
            files, RetentionPolicy(keepLatest = 1, maxAgeDays = 1, maxTotalBytes = 1), now, null
        )
        assertTrue(deletions.isEmpty())

        val two = listOf(info("photon-backup-new.json", 0), info("safety-1.json", 200))
        val protectedDeletions = BackupRetention.selectDeletions(
            two, RetentionPolicy(keepLatest = 1, maxAgeDays = 1, maxTotalBytes = 1), now,
            protectedName = "safety-1.json"
        )
        assertFalse(protectedDeletions.contains("safety-1.json"))
        assertTrue(protectedDeletions.isEmpty())
    }
}
