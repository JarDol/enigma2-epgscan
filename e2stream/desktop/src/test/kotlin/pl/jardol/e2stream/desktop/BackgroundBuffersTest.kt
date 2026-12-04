package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackgroundBuffersTest {
    @Test
    fun replacingAnUnprotectedRecordingSavesItsData() {
        val root = java.nio.file.Files.createTempDirectory("background-recording").toFile()
        var now = 1000L
        val recording = TimeshiftBuffer(root.resolve("buffer"), 5, clock = { now }, reserveBytes = 0)
        val next = TimeshiftBuffer(root.resolve("other"), 5, clock = { now }, reserveBytes = 0)
        val recDir = root.resolve("saved")
        try {
            val data = ByteArray(TimeshiftBuffer.PACKET * 10)
            for (i in 0 until 10) data[i * TimeshiftBuffer.PACKET] = 0x47
            recording.write(data, 0, data.size)
            assertTrue(recording.startRecording(recDir, 0, Long.MAX_VALUE, 1_000_000) {})
            val buffers = BackgroundBuffers<TimeshiftBuffer> { false }
            buffers.park("old", recording, 1)
            now += 1_000
            buffers.park("new", next, 1).forEach { it.close() }
            assertTrue(recDir.resolve("00000.ts").readBytes().contentEquals(data))
            assertEquals(listOf("new"), buffers.snapshot().map { it.first })
        } finally {
            recording.close()
            next.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordingProtectionFollowsSettingsAndAlwaysKeepsPip() {
        assertTrue(protectedBackground(true, false, null, false, false))
        assertTrue(protectedBackground(false, true, "audycja", false, true))
        assertTrue(protectedBackground(false, true, "do-zamkniecia-bufora", true, false))
        assertTrue(protectedBackground(false, true, null, false, false))
        assertFalse(protectedBackground(false, true, "do-zamkniecia-bufora", false, true))
        assertFalse(protectedBackground(false, true, "audycja", false, false))
        assertFalse(protectedBackground(false, false, null, true, true))
    }

    private data class Buffer(val name: String, var recording: Boolean = false, var pip: Boolean = false)

    @Test
    fun evictsOldestAndPromotesWithoutClosingIt() {
        val buffers = BackgroundBuffers<Buffer> { it.recording }
        val first = Buffer("first")
        val second = Buffer("second")
        val third = Buffer("third")
        assertEquals(emptyList(), buffers.park("a", first, 2))
        assertEquals(emptyList(), buffers.park("b", second, 2))
        assertEquals(listOf(first), buffers.park("c", third, 2))
        assertEquals(second, buffers.take("b"))
        assertNull(buffers.take("b"))
        assertEquals(listOf("c" to third), buffers.snapshot())
    }

    @Test
    fun capacityAndStorageCleanupNeverDiscardRecordings() {
        val buffers = BackgroundBuffers<Buffer> { it.recording }
        val recording = Buffer("recording", true)
        val disposable = Buffer("disposable")
        buffers.park("recording", recording, 1)
        assertEquals(listOf(disposable), buffers.park("disposable", disposable, 1))
        assertEquals(emptyList(), buffers.trim(0))
        assertEquals(listOf("recording" to recording), buffers.snapshot())
        recording.recording = false
        assertEquals(listOf(recording), buffers.trim(0))
    }

    @Test
    fun pipBuffersRemainProtectedUntilPipCloses() {
        val buffers = BackgroundBuffers<Buffer> { it.recording || it.pip }
        val pip = Buffer("pip", pip = true)
        val ordinary = Buffer("ordinary")
        buffers.park("pip", pip, 2)
        buffers.park("ordinary", ordinary, 2)
        assertEquals(listOf(ordinary), buffers.trim(0))
        assertEquals(listOf("pip" to pip), buffers.snapshot())
        pip.pip = false
        assertEquals(listOf(pip), buffers.trim(0))
    }

    @Test
    fun protectedBuffersNeverExceedPhysicalCapacity() {
        val buffers = BackgroundBuffers<Buffer> { it.recording || it.pip }
        val recording = Buffer("recording", recording = true)
        repeat(3) { buffers.park("pip$it", Buffer("pip$it", pip = true), 3) }
        assertFalse(buffers.canPark(recording))
        assertTrue(buffers.canPark(recording, removedKey = "pip1"))
        assertFailsWith<IllegalStateException> { buffers.park("recording", recording, 3) }
        assertEquals(3, buffers.snapshot().size)
        buffers.take("pip1")
        buffers.park("recording", recording, 3)
        assertEquals(3, buffers.snapshot().size)
    }
}
