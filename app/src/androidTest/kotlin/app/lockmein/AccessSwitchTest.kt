package app.lockmein

import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.FileInputStream

/** Other apps' accessibility services go off on entering a chosen app and come back on leaving it (with the adb grant). */
class AccessSwitchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = "com.example.reader/com.example.reader.ReaderService"
    private val chosen = "com.example.picky"
    private var before: String? = null

    private fun shell(cmd: String): String {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        return FileInputStream(ui.executeShellCommand(cmd).fileDescriptor).bufferedReader().use { it.readText() }
    }

    private fun enabled() = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()

    @Before
    fun setUp() {
        shell("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        LockState(context).bankPause = null
        context.getSharedPreferences("lock_access_switch", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        before = enabled()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            listOf(before.orEmpty(), fake).filter { it.isNotBlank() }.joinToString(":"))
        AccessSwitch.setTracked(context, fake, true)
        AccessSwitch.setApp(context, chosen, true)
    }

    @After
    fun tearDown() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, before.orEmpty())
        context.getSharedPreferences("lock_access_switch", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun enteringAChosenAppSwitchesTrackedServicesOffAndLeavingBringsThemBack() {
        AccessSwitch.onForeground(context, chosen)
        assertFalse("off while the chosen app is in front", enabled().contains(fake))
        AccessSwitch.onForeground(context, chosen) // the same app again changes nothing
        assertFalse(enabled().contains(fake))
        AccessSwitch.onForeground(context, "com.android.settings")
        assertTrue("back on after leaving", enabled().contains(fake))
        assertTrue(AccessSwitch.waitingToComeBack(context).isEmpty())
    }

    @Test
    fun aSwitchCutShortComesBackOnTheNextBeat() {
        AccessSwitch.onForeground(context, chosen)
        assertFalse(enabled().contains(fake))
        // The app process died while the chosen app was in front: the active app is forgotten, the services wait to come back.
        context.getSharedPreferences("lock_access_switch", android.content.Context.MODE_PRIVATE).edit().remove("active_app").commit()
        AccessSwitch.restoreIfIdle(context)
        assertTrue(enabled().contains(fake))
    }

    @Test
    fun untrackedServicesAreLeftAlone() {
        AccessSwitch.setTracked(context, fake, false)
        AccessSwitch.onForeground(context, chosen)
        assertTrue(enabled().contains(fake))
    }
}
