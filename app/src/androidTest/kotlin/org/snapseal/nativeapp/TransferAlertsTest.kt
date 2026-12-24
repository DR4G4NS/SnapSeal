package org.snapseal.nativeapp

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferAlertsTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun progressAndCompletedCanBeConfiguredSeparately() {
        ctx.prepareDownloadChannels()
        val manager = ctx.getSystemService(NotificationManager::class.java)
        for (id in listOf(DOWNLOAD_PROGRESS, DOWNLOAD_COMPLETE)) {
            assertNotNull(manager.getNotificationChannel(id))
            val intent = ctx.notificationPreferences(id)
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
            assertEquals(ctx.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
            assertEquals(id, intent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.settingsPage()
                a.press(a.uiText("Notificaciones"))
                listOf("Progreso de descarga", "Archivos guardados", "Descargas completadas").forEach {
                    assertNotNull(a.controlNamed(a.uiText(it)))
                }
            }
        }
    }

    @Test fun onlyPublicFilesCanBeHighlightedAndAlertsCarryNoRemoteUrls() {
        val task = Transfer(UUID.randomUUID().toString(), "Synthetic", "https://example.org/sample",
            Format("mp4", "144", false), stage = Stage.DONE, uri = "content://example.org/demo.mp4")
        val privateFile = task.copy(privateDownload = true)
        val intent = ctx.completedDestination(task)
        assertEquals(task.id, intent.identifier)
        assertEquals("${ctx.packageName}.FILES", intent.action)
        assertNull(intent.data)
        assertNull(intent.extras)
        val public = ctx.completedNotification(task)
        val other = ctx.completedNotification(task.copy(id = UUID.randomUUID().toString()))
        assertNotEquals(public.contentIntent, other.contentIntent)
        assertEquals(1, public.actions.size)
        assertEquals(task.title, public.extras.getCharSequence(Notification.EXTRA_TEXT))
        val vault = ctx.completedDestination(privateFile)
        assertEquals("${ctx.packageName}.VAULT", vault.action)
        assertNull(vault.identifier)
        assertFalse(vault.toUri(Intent.URI_INTENT_SCHEME).contains(task.title))
        val locked = ctx.completedNotification(privateFile)
        assertNotEquals(public.contentIntent, locked.contentIntent)
        assertEquals(Notification.VISIBILITY_PRIVATE, locked.visibility)
        assertEquals(ctx.uiText("Descarga privada"), locked.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(locked.actions.isNullOrEmpty())
        assertFalse(locked.extras.toString().contains(task.url))
        assertFalse(locked.extras.toString().contains(task.title))
    }
}
