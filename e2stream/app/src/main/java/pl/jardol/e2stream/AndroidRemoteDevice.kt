package pl.jardol.e2stream

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import java.io.Closeable
import java.io.IOException

internal interface AndroidRemoteDevice : Closeable {
    fun awaitRemote()
    fun isInteractive(): Boolean
    fun awaitSleep(): Boolean
}

internal class LocalAndroidRemoteDevice(
    context: Context,
    private val devices: () -> Set<Int> = ::remoteDevices,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val pause: (Long) -> Unit = Thread::sleep,
) : AndroidRemoteDevice {
    companion object {
        internal fun isRemoteInput(name: String, vendorId: Int, productId: Int): Boolean =
            name in setOf("virtual-remote", "virtual-remote-2") &&
                vendorId == 0x18d1 && productId == 0x0100

        private fun remoteDevices(): Set<Int> = InputDevice.getDeviceIds().filter { id ->
            InputDevice.getDevice(id)?.let {
                isRemoteInput(it.name, it.vendorId, it.productId)
            } == true
        }.toSet()
    }

    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val initialDevices = devices()
    private val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "e2stream:remote-sleep").apply {
        acquire(30_000)
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = now() + timeoutMs
        while (true) {
            if (condition()) return true
            if (now() >= deadline) return false
            try {
                pause(25)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while checking Android TV", e)
            }
        }
    }

    override fun awaitRemote() {
        if (!waitUntil(3_000) { (devices() - initialDevices).isNotEmpty() }) {
            throw IOException("Android TV virtual remote did not become ready")
        }
    }

    override fun isInteractive() = power.isInteractive

    override fun awaitSleep() = waitUntil(2_000) { !isInteractive() }

    override fun close() {
        if (wakeLock.isHeld) wakeLock.release()
    }
}
