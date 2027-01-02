package com.inferno.gallery.data.backup

import android.content.Context
import android.net.Uri
import com.inferno.gallery.BuildConfig
import com.inferno.gallery.data.SettingsRepository
import com.inferno.gallery.data.SettingsRepository.TypedSettingValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

enum class BackupCategory(val id: String) {
    SETTINGS("settings"),
    ORGANIZATION("organization"),
    INDEXING("indexing");

    companion object {
        fun fromId(id: String?): BackupCategory? = entries.firstOrNull { it.id == id }
        val ALL: Set<BackupCategory> = entries.toSet()
    }
}

object BackupCategoryClassifier {
    fun categoryOf(key: String): BackupCategory {
        val k = key.lowercase()
        return when {
            k.startsWith("ai_") ||
                k.startsWith("smart_search") ||
                k.startsWith("face_") ||
                k.startsWith("ocr_") ||
                k.startsWith("clip_aesthetic") ||
                k.startsWith("gemma") ||
                k.startsWith("doc_classifier") ||
                k == "parallel_scanning_enabled" ||
                k == "excluded_folders" ||
                k == "excluded_path_rules" ||
                k == "memories_excluded_folders" -> BackupCategory.INDEXING

            k.startsWith("album_") ||
                k.startsWith("albums_") ||
                k.startsWith("pinned_") ||
                k.startsWith("favorite") ||
                k.startsWith("photo_stack") ||
                k == "homepage_albums" ||
                k == "merge_duplicate_albums" ||
                k == "show_album_size" ||
                k == "show_empty_albums" ||
                k == "show_hidden_albums" ||
                k == "viewer_toolbar_actions" ||
                k == "selection_dock_actions" -> BackupCategory.ORGANIZATION

            else -> BackupCategory.SETTINGS
        }
    }

    fun filter(settings: Map<String, TypedSettingValue>, categories: Set<BackupCategory>): Map<String, TypedSettingValue> =
        settings.filterKeys { categoryOf(it) in categories }
}

class BackupException(message: String) : Exception(message)

data class BackupMetadata(
    val schemaVersion: Int,
    val appVersion: String,
    val appVersionCode: Int,
    val createdAtMs: Long,
    val categories: Set<BackupCategory>,
    val legacy: Boolean = false
)

data class DecodedBackup(
    val metadata: BackupMetadata,
    val settings: Map<String, TypedSettingValue>,
    val checksumVerified: Boolean
)

object BackupCodec {
    const val APP = "PhotonGallery"
    const val FORMAT = "photon-app-backup"
    const val SCHEMA_VERSION = 2

    private fun canonical(settings: Map<String, TypedSettingValue>): String {
        return settings.toSortedMap().entries.joinToString("\n") { (key, value) ->
            when (value) {
                is TypedSettingValue.BoolVal -> "$key=b:${value.value}"
                is TypedSettingValue.IntVal -> "$key=i:${value.value}"
                is TypedSettingValue.LongVal -> "$key=l:${value.value}"
                is TypedSettingValue.FloatVal -> "$key=f:${value.value}"
                is TypedSettingValue.StringVal -> "$key=s:${value.value.length}:${value.value}"
                is TypedSettingValue.StringSetVal ->
                    "$key=set:${value.value.sorted().joinToString("\u0001")}"
            }
        }
    }

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun settingsToJsonObject(settings: Map<String, TypedSettingValue>): JSONObject {
        val obj = JSONObject()
        for ((key, typed) in settings.toSortedMap()) {
            val item = JSONObject()
            when (typed) {
                is TypedSettingValue.BoolVal -> item.put("type", "boolean").put("value", typed.value)
                is TypedSettingValue.IntVal -> item.put("type", "int").put("value", typed.value)
                is TypedSettingValue.LongVal -> item.put("type", "long").put("value", typed.value)
                is TypedSettingValue.FloatVal -> item.put("type", "float").put("value", typed.value.toDouble())
                is TypedSettingValue.StringVal -> item.put("type", "string").put("value", typed.value)
                is TypedSettingValue.StringSetVal -> {
                    val arr = JSONArray()
                    typed.value.sorted().forEach { arr.put(it) }
                    item.put("type", "string_set").put("value", arr)
                }
            }
            obj.put(key, item)
        }
        return obj
    }

    fun encode(
        settings: Map<String, TypedSettingValue>,
        categories: Set<BackupCategory>,
        appVersion: String = BuildConfig.VERSION_NAME,
        appVersionCode: Int = BuildConfig.VERSION_CODE,
        createdAtMs: Long = System.currentTimeMillis()
    ): String {
        val filtered = BackupCategoryClassifier.filter(settings, categories)
        val categoriesJson = JSONArray()
        categories.sortedBy { it.id }.forEach { categoriesJson.put(it.id) }
        return JSONObject()
            .put("app", APP)
            .put("format", FORMAT)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("appVersion", appVersion)
            .put("appVersionCode", appVersionCode)
            .put("createdAt", createdAtMs)
            .put("categories", categoriesJson)
            .put("checksum", sha256(canonical(filtered)))
            .put("settings", settingsToJsonObject(filtered))
            .toString(2)
    }

    fun decode(json: String): DecodedBackup {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw BackupException("Backup file is not valid JSON")
        }
        if (root.optString("app") != APP) {
            throw BackupException("Not a Photon Gallery backup file")
        }
        val format = root.optString("format")
        if (format.isEmpty() || format == "photon-settings") {
            // Legacy settings-only export created by older Photon versions.
            val settings = try {
                SettingsRepository.decodeSettingsJsonToTypedMap(json)
            } catch (e: Exception) {
                throw BackupException(e.message ?: "Invalid legacy backup file")
            }
            return DecodedBackup(
                metadata = BackupMetadata(
                    schemaVersion = root.optInt("schemaVersion", 1),
                    appVersion = "Legacy",
                    appVersionCode = 0,
                    createdAtMs = root.optLong("exportedAt", 0L),
                    categories = BackupCategoryClassifier
                        .filter(settings, BackupCategory.ALL)
                        .keys
                        .map { BackupCategoryClassifier.categoryOf(it) }
                        .toSet(),
                    legacy = true
                ),
                settings = settings,
                checksumVerified = false
            )
        }
        if (format != FORMAT) {
            throw BackupException("Unsupported backup format")
        }
        val schema = root.optInt("schemaVersion", 0)
        if (schema != SCHEMA_VERSION) {
            throw BackupException("Backup schema version $schema is not supported by this app version")
        }
        val settingsObj = root.optJSONObject("settings")
            ?: throw BackupException("Backup is missing its settings data")
        val wrapper = JSONObject()
            .put("app", APP)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("settings", settingsObj)
        val settings = try {
            SettingsRepository.decodeSettingsJsonToTypedMap(wrapper.toString())
        } catch (e: Exception) {
            throw BackupException("Backup settings data is damaged")
        }
        val expected = root.optString("checksum")
        if (expected.isEmpty()) {
            throw BackupException("Backup is missing its integrity checksum")
        }
        val actual = sha256(canonical(settings))
        if (!actual.equals(expected, ignoreCase = true)) {
            throw BackupException("Backup integrity check failed. The file is corrupt or was modified.")
        }
        val categories = mutableSetOf<BackupCategory>()
        val arr = root.optJSONArray("categories")
        if (arr == null) {
            throw BackupException("Backup is missing its category list")
        }
        for (i in 0 until arr.length()) {
            BackupCategory.fromId(arr.optString(i))?.let { categories.add(it) }
        }
        if (categories.isEmpty()) {
            throw BackupException("Backup does not contain a valid category selection")
        }
        return DecodedBackup(
            metadata = BackupMetadata(
                schemaVersion = schema,
                appVersion = root.optString("appVersion", "Unknown"),
                appVersionCode = root.optInt("appVersionCode", 0),
                createdAtMs = root.optLong("createdAt", 0L),
                categories = categories,
                legacy = false
            ),
            settings = settings,
            checksumVerified = true
        )
    }
}

enum class RestoreMode { MERGE, REPLACE }

data class BackupFileInfo(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    val isSafety: Boolean
)

data class RetentionPolicy(
    val keepLatest: Int,
    val maxAgeDays: Int,
    val maxTotalBytes: Long
)

object BackupRetention {
    /**
     * Returns names of files to delete. It never deletes [protectedName], never deletes the newest
     * backup, and only removes files beyond the configured count/age/size limits.
     */
    fun selectDeletions(
        files: List<BackupFileInfo>,
        policy: RetentionPolicy,
        nowMs: Long,
        protectedName: String?
    ): List<String> {
        if (files.isEmpty()) return emptyList()
        val sorted = files.sortedByDescending { it.modifiedAtMs }
        val newest = sorted.first().name
        val toDelete = linkedSetOf<String>()
        val maxAgeMs = if (policy.maxAgeDays > 0) policy.maxAgeDays * 24L * 60L * 60L * 1000L else Long.MAX_VALUE

        for (file in sorted) {
            if (file.name == protectedName || file.name == newest) continue
            if (policy.keepLatest > 0 && sorted.indexOf(file) >= policy.keepLatest) {
                toDelete.add(file.name)
            } else if (nowMs - file.modifiedAtMs > maxAgeMs) {
                toDelete.add(file.name)
            }
        }

        val remaining = sorted.filter { it.name !in toDelete }
        var totalBytes = remaining.sumOf { it.sizeBytes }
        if (policy.maxTotalBytes > 0) {
            for (file in remaining.asReversed()) {
                if (totalBytes <= policy.maxTotalBytes) break
                if (file.name == protectedName || file.name == newest) continue
                toDelete.add(file.name)
                totalBytes -= file.sizeBytes
            }
        }
        return toDelete.toList()
    }
}

class BackupManager private constructor(private val context: Context) {
    private val repository = SettingsRepository.getInstance(context.applicationContext)
    private val backupDir: File get() = File(context.filesDir, "backups").apply { mkdirs() }

    companion object {
        @Volatile private var INSTANCE: BackupManager? = null

        fun getInstance(context: Context): BackupManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: BackupManager(context.applicationContext).also { INSTANCE = it }
            }

        const val SAFETY_PREFIX = "safety-"
        const val BACKUP_PREFIX = "photon-backup-"
        const val MAX_BACKUP_BYTES = 20 * 1024 * 1024
    }

    suspend fun typedSettingsSnapshot(): Map<String, TypedSettingValue> = withContext(Dispatchers.IO) {
        val raw = repository.snapshotSettingsEntries()
        val wrapper = JSONObject()
        val settingsObj = JSONObject()
        for ((key, value) in raw) {
            if (key in SettingsRepository.EXCLUDED_BACKUP_KEYS || value == null) continue
            val item = JSONObject()
            when (value) {
                is Boolean -> item.put("type", "boolean").put("value", value)
                is Int -> item.put("type", "int").put("value", value)
                is Long -> item.put("type", "long").put("value", value)
                is Float -> item.put("type", "float").put("value", value.toDouble())
                is Double -> item.put("type", "float").put("value", value)
                is String -> item.put("type", "string").put("value", value)
                is Set<*> -> {
                    val arr = JSONArray()
                    value.filterIsInstance<String>().sorted().forEach { arr.put(it) }
                    item.put("type", "string_set").put("value", arr)
                }
                else -> continue
            }
            settingsObj.put(key, item)
        }
        wrapper.put("app", BackupCodec.APP).put("settings", settingsObj)
        SettingsRepository.decodeSettingsJsonToTypedMap(wrapper.toString())
    }

    suspend fun encodeCurrentBackup(categories: Set<BackupCategory>): String = withContext(Dispatchers.IO) {
        if (categories.isEmpty()) {
            throw BackupException("Select at least one backup category")
        }
        val json = BackupCodec.encode(typedSettingsSnapshot(), categories)
        if (json.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            throw BackupException("Backup is too large to be safely restored (maximum 20 MB)")
        }
        json
    }

    suspend fun writeBackupToUri(uri: Uri, categories: Set<BackupCategory>): String = withContext(Dispatchers.IO) {
        val json = encodeCurrentBackup(categories)
        val decoded = BackupCodec.decode(json)
        if (decoded.settings.isEmpty() && categories.isNotEmpty()) {
            // An empty category selection is valid but warn the caller through the result.
        }
        val stream = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw BackupException("Could not open the backup destination")
        stream.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        // SAF providers may report a successful write while returning a truncated document.
        // Read the destination back and verify its checksum before reporting success.
        val written = readBackupFromUri(uri)
        if (!written.checksumVerified || written.settings != decoded.settings) {
            throw BackupException("Backup verification failed: the saved document does not match the export")
        }
        json
    }

    suspend fun readBackupFromUri(uri: Uri): DecodedBackup = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            // Enforce the limit while streaming. readBytes() would allocate the entire selected
            // document before checking its size, allowing an oversized file to exhaust app RAM.
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var totalBytes = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                totalBytes += count
                if (totalBytes > MAX_BACKUP_BYTES) {
                    throw BackupException("Backup file is too large")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        } ?: throw BackupException("Could not open the backup file")
        BackupCodec.decode(text)
    }

    suspend fun createInternalBackup(
        categories: Set<BackupCategory> = BackupCategory.ALL,
        isSafety: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        val json = encodeCurrentBackup(categories)
        // Verify before the file becomes visible as a known-good backup.
        val decoded = BackupCodec.decode(json)
        if (decoded.settings.isEmpty() && categories.isNotEmpty()) {
            throw BackupException("Nothing was selected to back up")
        }
        val prefix = if (isSafety) SAFETY_PREFIX else BACKUP_PREFIX
        val target = File(backupDir, "$prefix${System.currentTimeMillis()}.json")
        val temp = File(backupDir, "${target.name}.tmp")
        try {
            temp.writeText(json, Charsets.UTF_8)
            val verify = BackupCodec.decode(temp.readText(Charsets.UTF_8))
            if (!verify.checksumVerified) throw BackupException("Backup verification failed")
            if (!temp.renameTo(target)) {
                throw BackupException("Could not finalize the backup file")
            }
            target
        } catch (e: Exception) {
            temp.delete()
            target.delete()
            if (e is BackupException) throw e
            throw BackupException("Could not write backup: ${e.message ?: "unknown error"}")
        }
    }

    fun listBackups(includeSafety: Boolean = false): List<BackupFileInfo> {
        val files = backupDir.listFiles()?.filter { file ->
            file.isFile && file.name.endsWith(".json") && !file.name.endsWith(".tmp") &&
                (file.name.startsWith(BACKUP_PREFIX) || (includeSafety && file.name.startsWith(SAFETY_PREFIX)))
        } ?: emptyList()
        return files.map { file ->
            BackupFileInfo(
                file = file,
                name = file.name,
                sizeBytes = file.length(),
                modifiedAtMs = file.lastModified(),
                isSafety = file.name.startsWith(SAFETY_PREFIX)
            )
        }.sortedByDescending { it.modifiedAtMs }
    }

    fun readInternalBackup(file: File): DecodedBackup {
        if (!file.exists()) throw BackupException("Backup file no longer exists")
        if (file.length() > MAX_BACKUP_BYTES) throw BackupException("Backup file is too large")
        return BackupCodec.decode(file.readText(Charsets.UTF_8))
    }

    suspend fun createSafetyBackup(): File = createInternalBackup(BackupCategory.ALL, isSafety = true)

    suspend fun restore(
        decoded: DecodedBackup,
        selectedCategories: Set<BackupCategory>,
        mode: RestoreMode
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val incoming = BackupCategoryClassifier.filter(decoded.settings, selectedCategories)
        if (incoming.isEmpty()) throw BackupException("No settings match the selected categories")
        val safetyName: String? = if (mode == RestoreMode.REPLACE) {
            // Back up the current state before a destructive replace. Abort if that fails.
            createSafetyBackup().name
        } else null
        val removeKeys = if (mode == RestoreMode.REPLACE) {
            val current = repository.snapshotSettingsEntries().keys
            current.filter { key ->
                key !in SettingsRepository.EXCLUDED_BACKUP_KEYS &&
                    BackupCategoryClassifier.categoryOf(key) in selectedCategories &&
                    key !in incoming.keys
            }.toSet()
        } else emptySet()
        val applied = repository.applySettingsEntries(incoming, removeKeys)
        applied to safetyName
    }

    fun enforceRetention(
        keepLatest: Int,
        maxAgeDays: Int,
        maxTotalBytes: Long,
        protectedFile: File?,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        // User-configured retention applies only to routine automatic/manual backups.
        // Safety snapshots are created immediately before destructive restores and must not
        // be removed by an unrelated automatic-backup retention pass.
        val files = listBackups(includeSafety = false)
        val deletions = BackupRetention.selectDeletions(
            files = files,
            policy = RetentionPolicy(keepLatest, maxAgeDays, maxTotalBytes),
            nowMs = nowMs,
            protectedName = protectedFile?.name
        )
        var deleted = 0
        for (name in deletions) {
            val file = File(backupDir, name)
            if (file.exists() && file.delete()) deleted++
        }
        return deleted
    }
}
