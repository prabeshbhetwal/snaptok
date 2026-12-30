package app.snaptok.download

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.snaptok.data.DownloadPreferences
import app.snaptok.ui.EXTRA_DOWNLOAD_DETAILS_ID
import app.snaptok.ui.EXTRA_PLAY_DOWNLOAD_ID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadNotificationsTest {
    private lateinit var app: Application
    private lateinit var settings: DownloadPreferences
    private lateinit var notifications: DownloadNotifications
    private lateinit var manager: NotificationManager
    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("download-settings", 0).edit().clear().commit()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings = DownloadPreferences(app)
        notifications = DownloadNotifications(app, settings)
        manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
    }
    @Test fun notificationActionsAreBoundToOneAttemptOrSavedFile() {
        val first = notifications.foreground("job", "attempt-a")
        val next = notifications.foreground("job", "attempt-b")
        assertNotEquals(first.notificationId, next.notificationId)
        val cancel = first.notification.actions.single()
        assertEquals("Cancel", cancel.title)
        assertEquals("attempt-a", shadowOf(cancel.actionIntent).savedIntent.getStringExtra("workId"))
        assertNotEquals(cancel.actionIntent, next.notification.actions.single().actionIntent)
        notifications.saving("job", "attempt-a")
        assertTrue(manager.activeNotifications.single().notification.actions.isNullOrEmpty())
        notifications.failed("job", "Temporary failure", "attempt-b")
        val retry = manager.activeNotifications.single { it.tag == "failed-job" }.notification.actions.last()
        assertEquals("Retry", retry.title)
        assertEquals("attempt-b", shadowOf(retry.actionIntent).savedIntent.getStringExtra("workId"))
        notifications.completed("job", "Test", "content://fixture/one", "Gallery")
        val share = manager.activeNotifications.single { it.tag == "completed-job" }.notification.actions.last()
        assertEquals("Share file", share.title)
        assertEquals("content://fixture/one", shadowOf(share.actionIntent).savedIntent.getStringExtra("uri"))
    }

    @Test fun percentageProgressAndSavingHaveDistinctStates() {
        notifications.progress("job", 42)
        val progress = manager.activeNotifications.single().notification
        assertEquals(42, progress.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(100, progress.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        notifications.saving("job")
        assertTrue(manager.activeNotifications.single().notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }
    @Test fun completionAndFailureArePostedAndCanBeDisabled() = runBlocking {
        notifications.completed("saved", "Video", "content://media/1", "Gallery")
        notifications.failed("failed", "Unavailable")
        assertEquals(2, manager.activeNotifications.size)
        settings.update { it.copy(notificationsEnabled = false) }
        notifications.refreshPreferences()
        assertEquals(0, manager.activeNotifications.size)
        notifications.completed("new", "Video", "content://media/2", "Gallery")
        notifications.failed("new-failed", "Unavailable")
        assertEquals(0, manager.activeNotifications.size)
    }
    @Test fun notificationTargetsDistinguishJobsAndPlaybackEvenWithEqualHashCodes() {
        val first = "Aa"
        val second = "BB"
        assertEquals(first.hashCode(), second.hashCode())

        val firstProgress = notifications.foreground(first).notification.contentIntent
        val secondProgress = notifications.foreground(second).notification.contentIntent
        notifications.failed(first, "Retry later")
        notifications.failed(second, "Source unavailable")
        notifications.completed(first, "First video", "content://media/1", "Gallery")
        notifications.completed(second, "Second video", "content://media/2", "Gallery")
        fun posted(tag: String) = manager.activeNotifications.single { it.tag == tag }.notification.contentIntent

        val targets = listOf(firstProgress, secondProgress, posted("completed-$first"), posted("completed-$second"))
        assertEquals(4, targets.toSet().size)
        assertEquals(firstProgress, posted("failed-$first"))
        assertEquals(secondProgress, posted("failed-$second"))
        assertEquals(first, shadowOf(firstProgress).savedIntent.getStringExtra(EXTRA_DOWNLOAD_DETAILS_ID))
        assertEquals(second, shadowOf(secondProgress).savedIntent.getStringExtra(EXTRA_DOWNLOAD_DETAILS_ID))
        assertEquals(first, shadowOf(targets[2]).savedIntent.getStringExtra(EXTRA_PLAY_DOWNLOAD_ID))
        assertEquals(second, shadowOf(targets[3]).savedIntent.getStringExtra(EXTRA_PLAY_DOWNLOAD_ID))
    }

    @Test fun optionalProgressOffStillBuildsRequiredServiceIndicator() = runBlocking {
        settings.update { it.copy(showProgress = false, showCompletion = false) }
        val notification = notifications.foreground("job").notification
        assertEquals(0, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals("Download running in the background", notification.extras.getString(Notification.EXTRA_TEXT))
        notifications.completed("saved", "Video", "content://media/1", "Gallery")
        assertEquals(0, manager.activeNotifications.size)
    }
    @Test fun preferencesPersistAcrossInstances() = runBlocking {
        settings.update { it.copy(showErrors = false, options = it.options.copy(qualityHeight = 480, destinationTreeUri = "content://folder/tree/test", destinationLabel = "My folder")) }
        val restored = DownloadPreferences(app).snapshot()
        assertEquals(480, restored.options.qualityHeight)
        assertEquals("My folder", restored.options.destinationLabel)
        assertFalse(restored.showErrors)
    }
}
