package pl.jardol.e2stream

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.spongycastle.asn1.x500.X500Name
import org.spongycastle.cert.jcajce.JcaX509CertificateConverter
import org.spongycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.spongycastle.jce.provider.BouncyCastleProvider
import org.spongycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AndroidTvRemoteProtocolTest {
    internal fun servers(): Pair<SSLServerSocket, SSLServerSocket> {
        val provider = BouncyCastleProvider()
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Name("CN=Fake Android TV")
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().setProvider(provider).getCertificate(
            JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 1000), Date(now + 60000), name, key.public)
                .build(JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(key.private)))
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("tv", key.private, CharArray(0), arrayOf(cert))
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trust), SecureRandom()) }
        fun create() = (ctx.serverSocketFactory.createServerSocket(0) as SSLServerSocket).apply {
            needClientAuth = true
            soTimeout = 10000
        }
        return create() to create()
    }

    internal fun pin(client: X509Certificate, server: X509Certificate): String {
        val c = client.publicKey as RSAPublicKey
        val s = server.publicKey as RSAPublicKey
        val digest = MessageDigest.getInstance("SHA-256")
        for (n in listOf(c.modulus, c.publicExponent, s.modulus, s.publicExponent)) {
            val b = n.toByteArray()
            digest.update(if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b)
        }
        digest.update(byteArrayOf(0x12, 0x34))
        return "%02x1234".format(digest.digest()[0].toInt() and 255)
    }

    @Test fun pairsAndSendsPowerWhenDeviceReportsOn() = runSession(on = true, blocked = false)
    @Test fun doesNotSendPowerWhenDeviceReportsOff() = runSession(on = false, blocked = false)
    @Test fun recordingGuardPreventsPower() = runSession(on = true, blocked = true)
    @Test fun pairsAndSendsPowerThroughRelay() = runSession(on = true, blocked = false, withRelay = true)
    @Test fun restoredPairingSendsPowerThroughRelay() = runSession(on = true, blocked = false, withRelay = true, restore = true)
    @Test fun retriesWhenFirstPowerDoesNotSleep() = runSession(on = true, blocked = false, attempts = 2)
    @Test fun failsWithoutSendingWhenVirtualRemoteIsNotReady() = runSession(on = true, blocked = false, ready = false)
    @Test fun failsWhenBothAttemptsLeaveDeviceAwake() = runSession(on = true, blocked = false, attempts = 2, sleeps = false)
    @Test fun recordingGuardIsRecheckedBeforeRetry() = runSession(on = true, blocked = false, attempts = 1, blockRetry = true)
    @Test fun doesNotSendPowerIfDeviceSleepsWhileRemoteIsConnecting() =
        runSession(on = true, blocked = false, attempts = 0, sleeps = false, asleepAtCheck = 1)
    @Test fun doesNotRetryIfDeviceSleepsAfterFirstAttempt() =
        runSession(on = true, blocked = false, attempts = 1, sleeps = false, asleepAtCheck = 3)
    @Test fun rejectsPowerStateBeforeFeaturesAreActive() =
        runSession(on = true, blocked = false, attempts = 0, activate = false)

    @Test fun relayAuthenticatesBeforeStartingTls() {
        val relayServer = java.net.ServerSocket(0)
        relayServer.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        val token = "a".repeat(64)
        val client = AndroidTvRemoteTest("192.168.1.2", relay = {
            assertEquals(6467, it)
            AndroidRemoteRelay("127.0.0.1", relayServer.localPort, token)
        })
        try {
            val request = executor.submit { client.requestPin() }
            relayServer.accept().use { socket ->
                socket.soTimeout = 5000
                val input = socket.getInputStream()
                val header = ByteArray(65)
                java.io.DataInputStream(input).readFully(header)
                assertEquals("$token\n", header.toString(Charsets.US_ASCII))
                assertEquals(0x16, input.read())
            }
            try {
                request.get(5, TimeUnit.SECONDS)
                fail("Closed relay must not complete pairing")
            } catch (_: java.util.concurrent.ExecutionException) { }
        } finally {
            client.cancel()
            relayServer.close()
            executor.shutdownNow()
        }
    }

    @Test fun cancellationClosesSocketDuringTlsHandshake() {
        val server = java.net.ServerSocket(0)
        val accepted = ArrayBlockingQueue<java.net.Socket>(1)
        val executor = Executors.newFixedThreadPool(2)
        val client = AndroidTvRemoteTest("127.0.0.1", server.localPort)
        try {
            executor.submit { accepted.put(server.accept()) }
            val request = executor.submit { client.requestPin() }
            val socket = accepted.poll(5, TimeUnit.SECONDS) ?: error("No pairing connection")
            client.cancel()
            try {
                request.get(5, TimeUnit.SECONDS)
                fail("Cancelled pairing must not complete")
            } catch (_: java.util.concurrent.ExecutionException) { }
            socket.close()
        } finally {
            client.cancel()
            server.close()
            executor.shutdownNow()
        }
    }

    private fun runSession(
        on: Boolean, blocked: Boolean, withRelay: Boolean = false, restore: Boolean = false,
        attempts: Int = 1, ready: Boolean = true, sleeps: Boolean = true, blockRetry: Boolean = false,
        asleepAtCheck: Int = Int.MAX_VALUE, activate: Boolean = true,
    ) {
        val (pairServer, remoteServer) = servers()
        val executor = Executors.newSingleThreadExecutor()
        val relayExecutor = Executors.newCachedThreadPool()
        val relayServer = if (withRelay) java.net.ServerSocket(0).apply { soTimeout = 10000 } else null
        val targets = ArrayBlockingQueue<Int>(2)
        val token = "b".repeat(64)
        val relayRun = relayServer?.let { listener ->
            relayExecutor.submit {
                repeat(2) {
                    val target = targets.poll(5, TimeUnit.SECONDS) ?: error("No relay target")
                    val incoming = listener.accept()
                    val header = ByteArray(65)
                    java.io.DataInputStream(incoming.getInputStream()).readFully(header)
                    assertEquals("$token\n", header.toString(Charsets.US_ASCII))
                    val outgoing = java.net.Socket("127.0.0.1", target)
                    relayExecutor.submit {
                        try { incoming.getInputStream().copyTo(outgoing.getOutputStream()) }
                        finally { outgoing.close(); incoming.close() }
                    }
                    relayExecutor.submit {
                        try { outgoing.getInputStream().copyTo(incoming.getOutputStream()) }
                        finally { incoming.close(); outgoing.close() }
                    }
                }
            }
        }
        val code = ArrayBlockingQueue<String>(1)
        val run = executor.submit {
            (pairServer.accept() as SSLSocket).use { socket ->
                socket.startHandshake()
                val clientCert = socket.session.peerCertificates.first() as X509Certificate
                val serverCert = socket.session.localCertificates.first() as X509Certificate
                code.put(pin(clientCert, serverCert))
                fun receive(field: Int) {
                    val msg = Wire.parse(Wire.read(socket.inputStream))
                    assertEquals(200, msg.int(2))
                    assertTrue(field in msg)
                }
                fun send(field: Int) = Wire.write(socket.outputStream,
                    Wire.message { number(1, 2); number(2, 200); bytes(field, byteArrayOf()) })
                receive(10); send(11)
                receive(20); send(20)
                receive(30); send(31)
                receive(40); send(41)
            }
            (remoteServer.accept() as SSLSocket).use { socket ->
                socket.startHandshake()
                Wire.write(socket.outputStream, Wire.message {
                    bytes(1, Wire.message { number(1, 35) })
                })
                assertTrue(1 in Wire.parse(Wire.read(socket.inputStream)))
                if (activate) {
                    Wire.write(socket.outputStream, Wire.message { bytes(2, byteArrayOf()) })
                    assertTrue(2 in Wire.parse(Wire.read(socket.inputStream)))
                }
                Wire.write(socket.outputStream, Wire.message { bytes(40, Wire.message { number(1, if (on) 1 else 0) }) })
                repeat(if (on && !blocked && ready) attempts else 0) {
                    val message = Wire.parse(Wire.read(socket.inputStream))
                    val key = Wire.parse(message.getValue(10))
                    assertEquals(26, key.int(1))
                    assertEquals(3, key.int(2))
                }
                assertEquals(-1, socket.inputStream.read())
            }
        }
        try {
            val connector: ((Int) -> AndroidRemoteRelay)? = relayServer?.let { listener ->
                { port ->
                    targets.put(port)
                    AndroidRemoteRelay("127.0.0.1", listener.localPort, token)
                }
            }
            val client = AndroidTvRemoteTest("127.0.0.1", pairServer.localPort, remoteServer.localPort, connector)
            client.requestPin()
            client.confirmPin(code.poll(5, TimeUnit.SECONDS) ?: error("No pairing code"))
            val pairedClient = if (restore) AndroidTvRemoteTest("127.0.0.1", pairServer.localPort,
                remoteServer.localPort, connector, client.credentials()) else client
            var checked = 0
            var checks = 0
            var interactiveChecks = 0
            var closed = false
            val device = object : AndroidRemoteDevice {
                override fun awaitRemote() {
                    if (!ready) throw java.io.IOException("Not ready")
                }
                override fun isInteractive() = ++interactiveChecks < asleepAtCheck
                override fun awaitSleep(): Boolean {
                    checks++
                    return sleeps && !blockRetry && checks >= attempts
                }
                override fun close() { closed = true }
            }
            try {
                pairedClient.standby(device) {
                    checked++
                    if (blocked || (blockRetry && checked == 2)) throw IllegalStateException("Recording")
                }
                assertTrue(!blocked && ready && activate && (sleeps || asleepAtCheck != Int.MAX_VALUE) && !blockRetry)
            } catch (e: IllegalStateException) {
                assertTrue(blocked || blockRetry)
            } catch (e: java.io.IOException) {
                assertTrue(!ready || !sleeps || !activate)
            }
            assertEquals(if (!on || !ready || !activate || asleepAtCheck == 1) 0 else if (blockRetry) 2 else if (blocked) 1 else attempts, checked)
            assertTrue(closed)
            run.get(10, TimeUnit.SECONDS)
            relayRun?.get(10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            try { run.get(3, TimeUnit.SECONDS) } catch (server: Exception) { e.addSuppressed(server) }
            throw e
        } finally {
            pairServer.close()
            remoteServer.close()
            relayServer?.close()
            executor.shutdownNow()
            relayExecutor.shutdownNow()
        }
    }
}
