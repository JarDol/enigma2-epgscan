package pl.jardol.e2stream

import android.content.Context
import android.os.PowerManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AndroidRemoteDeviceTest {
    @Test fun waitsForNewRemoteRatherThanAnExistingOne() {
        var time = 0L
        val device = LocalAndroidRemoteDevice(RuntimeEnvironment.getApplication(),
            devices = { if (time < 100) setOf(1) else setOf(1, 2) },
            now = { time }, pause = { time += it })
        device.use { it.awaitRemote() }
        assertEquals(100L, time)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun failsIfNoNewRemoteAppearsAndReleasesWakeLock() {
        var time = 0L
        val device = LocalAndroidRemoteDevice(RuntimeEnvironment.getApplication(),
            devices = { setOf(1) }, now = { time }, pause = { time += it })
        try {
            device.use { it.awaitRemote() }
            fail("An existing remote must not be accepted")
        } catch (_: IOException) { }
        assertEquals(3000L, time)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun confirmsSleepOnlyWhenSystemStopsBeingInteractive() {
        var time = 0L
        val context = RuntimeEnvironment.getApplication()
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(power).setIsInteractive(true)
        val device = LocalAndroidRemoteDevice(context, devices = { emptySet() },
            now = { time }, pause = {
                time += it
                if (time >= 100) shadowOf(power).setIsInteractive(false)
            })
        device.use { assertTrue(it.awaitSleep()) }
        assertEquals(100L, time)
    }

    @Test fun doesNotConfirmSleepWhileSystemStaysInteractive() {
        var time = 0L
        val context = RuntimeEnvironment.getApplication()
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(power).setIsInteractive(true)
        val device = LocalAndroidRemoteDevice(context, devices = { emptySet() },
            now = { time }, pause = { time += it })
        device.use { assertFalse(it.awaitSleep()) }
        assertEquals(2000L, time)
    }
}
