package app.snaptok.download

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import app.snaptok.R
import app.snaptok.data.DownloadPreferences
import app.snaptok.ui.EXTRA_DOWNLOAD_DETAILS_ID
import app.snaptok.ui.EXTRA_PLAY_DOWNLOAD_ID
import app.snaptok.ui.MainActivity

class DownloadNotifications(private val context: Context, private val preferences: DownloadPreferences) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    init {
        manager.createNotificationChannel(NotificationChannel("downloads", "Download progress", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("completed", "Completed downloads", NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(NotificationChannel("failures", "Downloads needing attention", NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun id(jobId: String) = (jobId.hashCode() and 0x3fffffff) + 1
    private fun openDownload(jobId: String, play: Boolean = false): PendingIntent {
        val route = if (play) "play" else "details"
        val extra = if (play) EXTRA_PLAY_DOWNLOAD_ID else EXTRA_DOWNLOAD_DETAILS_ID
        // PendingIntent matching ignores extras. The full job ID and route distinguish each action.
        val identity = Uri.Builder().scheme("snaptok").authority("download").appendPath(route).appendPath(jobId).build()
        val intent = Intent(context, MainActivity::class.java).setData(identity).putExtra(extra, jobId)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(jobId: String, action: String, workId: String? = null, uri: String? = null): PendingIntent {
        val identity = Uri.Builder().scheme("snaptok").authority("notification")
            .appendPath(workId ?: java.util.UUID.randomUUID().toString()).appendPath(jobId).build()
        val intent = Intent(context, DownloadActionActivity::class.java).setAction(action).setData(identity)
            .putExtra("uri", uri).putExtra("workId", workId)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun progressNotification(jobId: String, percent: Int, saving: Boolean = false, workId: String? = null): Notification {
        val settings = preferences.snapshot()
        val detailed = settings.notificationsEnabled && settings.showProgress
        val builder = NotificationCompat.Builder(context, "downloads")
            .setSmallIcon(R.drawable.ic_download).setContentTitle("SnapTok")
            .setContentText(when {
                !detailed -> "Download running in the background"
                saving -> "Finishing and verifying your saved file…"
                percent < 0 -> "Preparing your download…"
                percent >= 100 -> "Finishing media…"
                else -> "Downloading · $percent%"
            })
            .setContentIntent(openDownload(jobId)).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .addExtras(android.os.Bundle().apply { putString("jobId", jobId); putBoolean("saving", saving); putString("workId", workId) })
        if (!saving && workId != null) builder.addAction(0, "Cancel", action(jobId, "cancel", workId))
        if (detailed) builder.setProgress(100, percent.coerceIn(0, 100), percent < 0 || saving)
        return builder.build()
    }
    fun foreground(jobId: String, workId: String? = null): ForegroundInfo = ForegroundInfo(id(workId ?: jobId),
        progressNotification(jobId, -1, workId = workId), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    fun exportForeground(outputId: String, source: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, "downloads")
            .setSmallIcon(R.drawable.ic_download).setContentTitle("SnapTok")
            .setContentText("Exporting media copy…").setOngoing(true).setSilent(true)
            .setContentIntent(openDownload(source)).setProgress(0, 0, true).build()
        return ForegroundInfo(id(outputId), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    fun progress(jobId: String, percent: Int, workId: String? = null) {
        if (allowed()) manager.notify(id(workId ?: jobId), progressNotification(jobId, percent, workId = workId))
    }
    fun saving(jobId: String, workId: String? = null) {
        if (allowed()) manager.notify(id(workId ?: jobId), progressNotification(jobId, 100, saving = true, workId = workId))
    }
    fun completed(jobId: String, title: String, uri: String, destination: String) {
        val settings = preferences.snapshot()
        if (!allowed() || manager.getNotificationChannel("completed").importance == NotificationManager.IMPORTANCE_NONE || !settings.notificationsEnabled || !settings.showCompletion) return
        val play = openDownload(jobId, play = true)
        manager.notify("completed-$jobId", 0, NotificationCompat.Builder(context, "completed")
            .setSmallIcon(R.drawable.ic_download).setContentTitle("Download complete")
            .setContentText(title).setStyle(NotificationCompat.BigTextStyle().bigText("$title\nSaved to $destination"))
            .setContentIntent(play).addAction(0, "Open", play)
            .addAction(0, "Share file", action(jobId, "share", uri = uri)).setAutoCancel(true).build())
    }
    fun failed(jobId: String, message: String, retryWorkId: String? = null) {
        val settings = preferences.snapshot()
        if (!allowed() || manager.getNotificationChannel("failures").importance == NotificationManager.IMPORTANCE_NONE || !settings.notificationsEnabled || !settings.showErrors) return
        val details = openDownload(jobId)
        manager.notify("failed-$jobId", 0, NotificationCompat.Builder(context, "failures")
            .setSmallIcon(R.drawable.ic_download).setContentTitle("Download failed")
            .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(details).addAction(0, "View download", details)
            .apply { if (retryWorkId != null) addAction(0, "Retry", action(jobId, "retry", retryWorkId)) }
            .setAutoCancel(true).build())
    }
    fun clearProgress(jobId: String) {
        manager.cancel(id(jobId))
    }
    fun clearFailure(jobId: String) {
        manager.cancel("failed-$jobId", 0)
        manager.cancel(id(jobId) + 0x40000000) // Also clear v0.1 failure notices.
    }
    fun refreshPreferences() {
        val settings = preferences.snapshot()
        manager.activeNotifications.forEach { active ->
            when {
                active.tag?.startsWith("completed-") == true && (!settings.notificationsEnabled || !settings.showCompletion) -> manager.cancel(active.tag, active.id)
                active.tag?.startsWith("failed-") == true && (!settings.notificationsEnabled || !settings.showErrors) -> manager.cancel(active.tag, active.id)
                active.tag == null && active.notification.extras.getString("jobId") != null && allowed() -> {
                    val jobId = active.notification.extras.getString("jobId")!!
                    manager.notify(active.id, progressNotification(jobId, active.notification.extras.getInt(Notification.EXTRA_PROGRESS, -1),
                        active.notification.extras.getBoolean("saving"), active.notification.extras.getString("workId")))
                }
            }
        }
    }
    private fun allowed() = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
}
