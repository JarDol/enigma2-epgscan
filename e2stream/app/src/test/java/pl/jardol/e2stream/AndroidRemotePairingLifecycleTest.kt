package pl.jardol.e2stream

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AndroidRemotePairingLifecycleTest {
    @Test fun activePairingSurvivesSettingsRecreation() = runPairing(finishForBackground = false)

    @Test fun systemPairingReturnsWithoutAskingForSettingsPin() =
        runPairing(finishForBackground = true)

    @Test fun systemPairingWithUserLeaveHintReturnsWithoutSettingsPin() =
        runPairing(finishForBackground = true, userLeaves = true)

    @Test fun screenOffDuringPairingStillRequiresSettingsPin() =
        runPairing(finishForBackground = true, userLeaves = true, screenOff = true)

    @Test fun pairingExceptionExpiresAtSettingsPinTimeout() =
        runPairing(finishForBackground = true, userLeaves = true, expireUnlock = true)

    @Test fun pairingExceptionExpiresWithPairingSession() =
        runPairing(finishForBackground = true, userLeaves = true, expireSession = true)

    private fun runPairing(finishForBackground: Boolean, userLeaves: Boolean = false,
                           screenOff: Boolean = false, expireUnlock: Boolean = false,
                           expireSession: Boolean = false) {
        val application = RuntimeEnvironment.getApplication()
        val prefs = Prefs(application)
        if (finishForBackground) {
            prefs.pin = "1234"
            prefs.pinMin = if (expireSession) 5 else 1
            PinLock.unlock(prefs)
            PinLock.watch(application)
        }
        var controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val texts = PhilipsPairingServer.Texts("Test", "Show PIN", "Enter PIN", "Pair", "Retry", "Error", "Paired")
        val protocol = AndroidTvRemoteProtocolTest()
        val (pairServer, remoteServer) = protocol.servers()
        val executor = Executors.newSingleThreadExecutor()
        val pin = ArrayBlockingQueue<String>(1)
        val server = executor.submit {
            (pairServer.accept() as SSLSocket).use { socket ->
                socket.startHandshake()
                pin.put(protocol.pin(socket.session.peerCertificates.first() as X509Certificate,
                    socket.session.localCertificates.first() as X509Certificate))
                fun exchange(request: Int, response: Int) {
                    assertTrue(request in Wire.parse(Wire.read(socket.inputStream)))
                    Wire.write(socket.outputStream,
                        Wire.message { number(1, 2); number(2, 200); bytes(response, byteArrayOf()) })
                }
                exchange(10, 11)
                exchange(20, 20)
                exchange(30, 31)
                exchange(40, 41)
            }
        }
        val saved = ArrayBlockingQueue<AndroidRemoteCredentials>(1)
        val session = AndroidRemotePairingSession("127.0.0.1",
            AndroidTvRemoteTest("127.0.0.1", pairServer.localPort, remoteServer.localPort), texts) { saved.put(it) }
        val field = SettingsActivity::class.java.getDeclaredField("androidRemoteSession").apply { isAccessible = true }
        val clientField = SettingsActivity::class.java.getDeclaredField("androidRemoteTest").apply { isAccessible = true }
        val show = SettingsActivity::class.java.getDeclaredMethod("showAndroidRemotePairing",
            AndroidRemotePairingSession::class.java).apply { isAccessible = true }
        fun post(path: String, body: String): String {
            val conn = URL(session.url + path).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            return try {
                conn.outputStream.use { it.write(body.toByteArray()) }
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally { conn.disconnect() }
        }
        try {
            val before = controller.get()
            field.set(before, session)
            show.invoke(before, session)
            session.start()
            val start = post("/start", "")
            if (!start.contains("Enter PIN")) server.get(5, TimeUnit.SECONDS)
            assertTrue(start, start.contains("Enter PIN"))
            val code = pin.poll(5, TimeUnit.SECONDS) ?: error("No pairing PIN")
            if (finishForBackground) {
                if (userLeaves) SettingsActivity::class.java.getDeclaredMethod("onUserLeaveHint")
                    .apply { isAccessible = true }.invoke(before)
                controller.pause().stop()
                assertFalse(before.isFinishing)
                assertFalse(PinLock.isUnlocked(prefs))
                assertSame(session, AndroidRemotePairingSession.pending())
                if (screenOff) {
                    application.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
                    shadowOf(Looper.getMainLooper()).idle()
                }
            } else {
                controller.recreate()
                val after = controller.get()
                assertNotSame(before, after)
                assertSame(session, field.get(after))
                assertTrue(TvDialog.top()!!.isShowing)
            }
            assertTrue(post("/pin", "pin=$code").contains("Paired"))
            assertTrue(saved.poll(5, TimeUnit.SECONDS)!!.privateKey.isNotEmpty())
            server.get(5, TimeUnit.SECONDS)
            if (finishForBackground) {
                if (expireUnlock || expireSession) {
                    val result = AndroidRemotePairingSession::class.java.getDeclaredField("result").apply { isAccessible = true }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (result.get(session) == null && System.nanoTime() < deadline) {
                        Thread.sleep(20)
                        shadowOf(Looper.getMainLooper()).idle()
                    }
                    assertEquals(true, result.get(session))
                }
                if (expireUnlock) shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)
                if (expireSession) shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.SECONDS)
                controller.restart().start().resume().visible()
                assertSame(before, controller.get())
                if (screenOff || expireUnlock || expireSession) {
                    assertFalse(PinLock.isUnlocked(prefs))
                    val dialog = TvDialog.top() ?: error("Settings PIN prompt missing")
                    for (key in listOf(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4)) {
                        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                    }
                }
                assertTrue(PinLock.isUnlocked(prefs))
            }
            val after = controller.get()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (clientField.get(after) == null && System.nanoTime() < deadline) {
                Thread.sleep(20)
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertSame(session.client, clientField.get(after))
            assertEquals(null, field.get(after))
            assertNull(AndroidRemotePairingSession.pending())
        } finally {
            controller.pause().stop().destroy()
            session.stop()
            TvDialog.dismissAll()
            prefs.pin = ""
            PinLock.lock()
            pairServer.close()
            remoteServer.close()
            executor.shutdownNow()
        }
    }

    @Test fun leavingBeforePinRequestCancelsPairing() {
        val application = RuntimeEnvironment.getApplication()
        PinLock.watch(application)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val texts = PhilipsPairingServer.Texts("Test", "Show PIN", "Enter PIN", "Pair", "Retry", "Error", "Paired")
        val session = AndroidRemotePairingSession("127.0.0.1", AndroidTvRemoteTest("127.0.0.1"), texts)
        try {
            val activity = controller.get()
            SettingsActivity::class.java.getDeclaredField("androidRemoteSession")
                .apply { isAccessible = true }.set(activity, session)
            SettingsActivity::class.java.getDeclaredMethod("showAndroidRemotePairing", AndroidRemotePairingSession::class.java)
                .apply { isAccessible = true }.invoke(activity, session)
            session.start()
            SettingsActivity::class.java.getDeclaredMethod("onUserLeaveHint")
                .apply { isAccessible = true }.invoke(activity)
            controller.pause().stop()
            assertTrue(activity.isFinishing)
            controller.destroy()
            assertNull(AndroidRemotePairingSession.pending())
        } finally {
            session.stop()
            TvDialog.dismissAll()
        }
    }

    @Test fun expiryClearsSessionAndNotifiesOnlyOnce() {
        val texts = PhilipsPairingServer.Texts("Test", "Show PIN", "Enter PIN", "Pair", "Retry", "Error", "Paired")
        val session = AndroidRemotePairingSession("127.0.0.1", AndroidTvRemoteTest("127.0.0.1"), texts)
        val results = mutableListOf<Boolean>()
        try {
            session.attach { results += it }
            session.start()
            shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.SECONDS)
            assertEquals(listOf(false), results)
            assertNull(AndroidRemotePairingSession.pending())
            session.stop()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(false), results)
        } finally {
            session.stop()
        }
    }

    @Test fun expiryWhileDetachedIsReportedOnReturn() {
        val texts = PhilipsPairingServer.Texts("Test", "Show PIN", "Enter PIN", "Pair", "Retry", "Error", "Paired")
        val session = AndroidRemotePairingSession("127.0.0.1", AndroidTvRemoteTest("127.0.0.1"), texts)
        val results = mutableListOf<Boolean>()
        try {
            session.start()
            shadowOf(Looper.getMainLooper()).idleFor(180, TimeUnit.SECONDS)
            session.attach { results += it }
            assertEquals(listOf(false), results)
            assertNull(AndroidRemotePairingSession.pending())
        } finally {
            session.stop()
        }
    }
}
