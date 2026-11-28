package pl.jardol.e2stream

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal class AndroidRemotePairingSession(
    address: String,
    val client: AndroidTvRemoteTest,
    texts: PhilipsPairingServer.Texts,
    saveCredentials: (AndroidRemoteCredentials) -> Unit = {},
) {
    companion object {
        private var active: AndroidRemotePairingSession? = null
        fun pending(): AndroidRemotePairingSession? = active
    }

    private val ui = Handler(Looper.getMainLooper())
    private var listener: ((Boolean) -> Unit)? = null
    private var result: Boolean? = null
    private var cancelled = false
    @Volatile private var pinStarted = false
    private var expiresAt = 0L
    private val expiry = Runnable {
        val onExpired = if (result == null) listener else null
        if (result == null) result = false
        stop()
        onExpired?.invoke(false)
    }
    private val target = object : PhilipsPairingServer.PairingTarget {
        override val pinPattern = client.pinPattern
        override fun requestPin() = client.requestPin()
        override fun confirmPin(pin: String) {
            client.confirmPin(pin)
            saveCredentials(client.credentials())
        }
        override fun cancel() = client.cancel()
    }
    private val server = PhilipsPairingServer(address, target, texts, onPaired = {}, onFinished = { success ->
        ui.post {
            if (!cancelled) {
                result = success
                if (!success) release()
                listener?.invoke(success)
            }
        }
    }, onPinRequest = { pinStarted = true })
    val url: String get() = server.url
    val keepInBackground: Boolean get() = pinStarted && !cancelled
    val withinPairingWindow: Boolean get() = keepInBackground && SystemClock.elapsedRealtime() < expiresAt

    fun start() {
        active?.stop()
        active = this
        expiresAt = SystemClock.elapsedRealtime() + 180_000
        ui.postDelayed(expiry, 180_000)
        server.start()
    }

    fun attach(onFinished: (Boolean) -> Unit) {
        listener = onFinished
        result?.let(onFinished)
    }

    fun detach() { listener = null }

    fun release() {
        if (active === this) active = null
        ui.removeCallbacks(expiry)
    }

    fun stop() {
        cancelled = true
        listener = null
        release()
        server.stop()
    }
}
