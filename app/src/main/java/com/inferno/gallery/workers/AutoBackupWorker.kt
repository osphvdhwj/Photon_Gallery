package com.inferno.gallery.workers

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.inferno.gallery.R
import com.inferno.gallery.data.SettingsRepository
import com.inferno.gallery.data.backup.BackupCategory
import com.inferno.gallery.data.backup.BackupManager
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class AutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val repo = SettingsRepository.getInstance(applicationContext)
        val manager = BackupManager.getInstance(applicationContext)
        return try {
            val categories = repo.backupCategoriesFlow.first()
                .mapNotNull { BackupCategory.fromId(it) }
                .toSet()
            if (categories.isEmpty()) {
                if (repo.backupNotificationsEnabledFlow.first()) {
                    AutoBackupNotifications.notify(applicationContext, success = false, error = "No backup categories selected")
                }
                return Result.failure()
            }
            val file = manager.createInternalBackup(categories)
            val keepLatest = repo.backupKeepLatestFlow.first()
            val maxAgeDays = repo.backupMaxAgeDaysFlow.first()
            val maxBytes = repo.backupMaxStorageMbFlow.first().toLong() * 1024L * 1024L
            manager.enforceRetention(
                keepLatest = keepLatest,
                maxAgeDays = maxAgeDays,
                maxTotalBytes = maxBytes,
                protectedFile = file
            )
            if (repo.backupNotificationsEnabledFlow.first()) {
                AutoBackupNotifications.notify(applicationContext, success = true, fileName = file.name)
            }
            Result.success()
        } catch (e: Exception) {
            if (repo.backupNotificationsEnabledFlow.first()) {
                AutoBackupNotifications.notify(applicationContext, success = false, error = e.message)
            }
            Result.retry()
        }
    }
}

object AutoBackupNotifications {
    private const val CHANNEL_ID = "photon_backup"
    private const val NOTIFICATION_ID = 4201

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Automatic backups",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    fun notify(context: Context, success: Boolean, fileName: String? = null, error: String? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val text = if (success) {
            "Backup created: ${fileName ?: "app data"}"
        } else {
            "Automatic backup failed: ${error ?: "unknown error"}"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ms_save)
            .setContentTitle(context.getString(R.string.setting_backup_restore_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }
}

object AutoBackupScheduler {
    private const val WORK_NAME = "AutoBackupWorkerPeriodic"

    fun schedule(context: Context, frequencyDays: Int) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            frequencyDays.coerceAtLeast(1).toLong(), TimeUnit.DAYS
        )
            .setConstraints(constraints)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }

    suspend fun syncFromSettings(context: Context) {
        val repo = SettingsRepository.getInstance(context.applicationContext)
        if (repo.backupAutoEnabledFlow.first()) {
            schedule(context, repo.backupFrequencyDaysFlow.first())
        } else {
            cancel(context)
        }
    }
}
