package pl.jardol.e2stream.desktop

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TimeshiftTest {
    @Test
    fun failedTimedBatchDoesNotAdvanceTotalAndPreservesEarlierRecording() {
        val dir = Files.createTempDirectory("e2stream-ts-batch-error").toFile()
        val recordingDir = dir.resolve("recording")
        var now = 1_000L
        val done = CountDownLatch(1)
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0, writeBatchBytes = 256 * 1024,
            openOutput = { file ->
                val delegate = file.outputStream()
                object : java.io.OutputStream() {
                    var writes = 0
                    override fun write(b: Int) = delegate.write(b)
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (++writes > 1) throw java.io.IOException("disk full")
                        delegate.write(bytes, offset, length)
                    }
                    override fun close() = delegate.close()
                }
            },
        )
        try {
            val data = packets(20)
            buffer.write(data, 0, data.size)
            assertTrue(buffer.startRecording(recordingDir, 0, Long.MAX_VALUE, 10_000_000) { done.countDown() })
            assertEquals(data.size.toLong(), buffer.total)
            now += 1_000
            buffer.write(data, 0, data.size)
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertNotNull(buffer.failed)
            assertEquals(data.size.toLong(), buffer.total)
            assertTrue(recordingDir.resolve("00000.ts").readBytes().contentEquals(data))
        } finally {
            buffer.close()
            recordingDir.listFiles()?.forEach { it.delete() }
            recordingDir.delete()
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun batchesBecomeReadableAfterTimeoutAndAtRotation() {
        val dir = Files.createTempDirectory("e2stream-ts-batch").toFile()
        var now = 0L
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0, writeBatchBytes = 256 * 1024)
        try {
            val data = packets(20)
            buffer.write(data, 0, data.size)
            assertEquals(0, buffer.total)
            assertTrue(buffer.await(0, 3_000) { false })
            assertEquals(data.size.toLong(), buffer.total)
            buffer.write(data, 0, data.size)
            now = 60_000
            buffer.write(data, 0, data.size)
            assertEquals(data.size * 2L, buffer.total)
            assertTrue(buffer.await(buffer.total, 3_000) { false })
            val actual = ByteArray(data.size * 3)
            var position = 0
            while (position < actual.size) {
                val count = buffer.read(position.toLong(), actual, position, actual.size - position)
                assertTrue(count > 0)
                position += count
            }
            assertTrue(actual.contentEquals(data + data + data))
        } finally {
            buffer.close()
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun pendingBatchIsIncludedWhenRecordingStops() {
        val dir = Files.createTempDirectory("e2stream-ts-batch-rec").toFile()
        var now = 1000L
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0, writeBatchBytes = 256 * 1024)
        val recordingDir = dir.resolve("recording")
        try {
            val data = packets(20)
            buffer.write(data, 0, data.size)
            assertTrue(buffer.startRecording(recordingDir, 0, Long.MAX_VALUE, 10_000_000) {})
            buffer.write(data, 0, data.size)
            now += 1_000
            buffer.stopRecording("test")
            assertEquals(data.size * 2L, recordingDir.listFiles()!!.filter { it.extension == "ts" }.sumOf { it.length() })
        } finally {
            buffer.close()
            recordingDir.listFiles()?.forEach { it.delete() }
            recordingDir.delete()
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun recordingSeekAccumulatesPendingStepsAndRespectsBounds() {
        assertEquals(40_000, recordingSeekTarget(10_000, 20_000, 20_000, 100_000))
        assertEquals(0, recordingSeekTarget(10_000, null, -20_000, 100_000))
        assertEquals(99_000, recordingSeekTarget(80_000, null, 30_000, 100_000))
        assertEquals(0, recordingSeekTarget(0, null, 1_000, 500))
        assertEquals(40_000, recordingSeekTarget(10_000, null, 30_000, -1))
    }

    private fun packets(count: Int, first: Int = 0): ByteArray = ByteArray(count * TimeshiftBuffer.PACKET).also { bytes ->
        for (index in 0 until count) {
            bytes[index * TimeshiftBuffer.PACKET] = 0x47
            bytes[index * TimeshiftBuffer.PACKET + 1] = (first + index).toByte()
        }
    }

    @Test
    fun refusesWritesWhenDiskReserveIsExhausted() {
        val dir = Files.createTempDirectory("e2stream-ts-reserve").toFile()
        val buffer = TimeshiftBuffer(dir, 30, reserveBytes = 1_000, freeBytes = { 999 })
        try {
            val data = packets(10)
            buffer.write(data, 0, data.size)
            assertNotNull(buffer.failed)
            assertEquals(0L, buffer.total)
        } finally {
            buffer.close()
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun storageProbeRequiresReserveAndRemovesItsTemporaryFile() {
        val dir = Files.createTempDirectory("e2stream-ts-storage").toFile().resolve("timeshift")
        try {
            assertTrue(TimeshiftBuffer.storageWritable(dir, reserveBytes = 100) { 100 })
            assertTrue(dir.isDirectory)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
            assertTrue(!TimeshiftBuffer.storageWritable(dir, reserveBytes = 100) { 99 })
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            dir.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun concurrentBuffersKeepEachOthersFilesDuringCleanup() {
        val dir = Files.createTempDirectory("e2stream-ts-shared").toFile()
        val first = TimeshiftBuffer(dir, 30)
        val second = TimeshiftBuffer(dir, 30)
        try {
            val data = packets(10)
            first.write(data, 0, data.size)
            val firstFile = dir.listFiles()!!.single { it.name.endsWith(".ts") }
            second.write(data, 0, data.size)
            val stale = dir.resolve("ts-stale-0.ts").apply { writeBytes(data) }
            TimeshiftBuffer.cleanupAsync(dir)
            val deadline = System.currentTimeMillis() + 5_000
            while (stale.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue(!stale.exists())
            assertEquals(2, dir.listFiles()?.count { it.name.endsWith(".ts") })
            first.close()
            val closeDeadline = System.currentTimeMillis() + 5_000
            while (firstFile.exists() && System.currentTimeMillis() < closeDeadline) Thread.sleep(10)
            assertTrue(!firstFile.exists())
            second.write(data, 0, data.size)
            val read = ByteArray(data.size)
            assertEquals(data.size, second.read(0, read, 0, read.size))
            assertEquals(data.size * 2L, second.total)
            first.write(data, 0, data.size)
            assertEquals(0L, first.total)
        } finally {
            first.close()
            second.close()
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun dropsLeadingGarbageAndKeepsWholePacketsAcrossWrites() {
        val dir = Files.createTempDirectory("e2stream-ts-test").toFile()
        var now = 1_000_000L
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0)
        try {
            val data = byteArrayOf(1, 2, 3) + packets(4)
            buffer.write(data, 0, 100)
            buffer.write(data, 100, data.size - 100)
            assertEquals(4L * TimeshiftBuffer.PACKET, buffer.total)

            val read = ByteArray(TimeshiftBuffer.PACKET)
            assertEquals(TimeshiftBuffer.PACKET, buffer.read(TimeshiftBuffer.PACKET.toLong(), read, 0, read.size))
            assertEquals(0x47.toByte(), read[0])
            assertEquals(1.toByte(), read[1])
        } finally {
            buffer.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun mapsTimeToPacketAlignedOffsetsAcrossMinuteSegments() {
        val dir = Files.createTempDirectory("e2stream-ts-test").toFile()
        var now = 0L
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0)
        try {
            buffer.write(packets(2000), 0, 2000 * TimeshiftBuffer.PACKET)
            now = 60_000
            buffer.write(packets(2000, 2000), 0, 2000 * TimeshiftBuffer.PACKET)
            now = 120_000
            assertEquals(1_000L, buffer.seekMarginMs())

            assertEquals(0L, buffer.offsetAt(-5_000))
            assertEquals(2000L * TimeshiftBuffer.PACKET, buffer.offsetAt(60_000))
            val middle = buffer.offsetAt(30_000)
            assertEquals(0L, middle % TimeshiftBuffer.PACKET)
            assertEquals(1000L * TimeshiftBuffer.PACKET, middle)
            assertEquals(30_000L, buffer.wallAt(1000L * TimeshiftBuffer.PACKET))
            assertEquals(120_000L, buffer.spanMs())
        } finally {
            buffer.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun dropsOldestMinuteBeyondWindow() {
        val dir = Files.createTempDirectory("e2stream-ts-test").toFile()
        var now = 0L
        val buffer = TimeshiftBuffer(dir, 1, clock = { now }, reserveBytes = 0)
        try {
            repeat(4) { minute ->
                now = minute * 60_000L
                buffer.write(packets(10), 0, 10 * TimeshiftBuffer.PACKET)
            }
            assertTrue(buffer.trimmed)
            assertEquals(10_000L, buffer.seekMarginMs())
            assertEquals(120_000L, buffer.oldestWall)
            assertEquals(-1, buffer.read(0, ByteArray(TimeshiftBuffer.PACKET), 0, TimeshiftBuffer.PACKET))
        } finally {
            buffer.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun resolvesSeekTargets() {
        assertEquals(TimeshiftTarget.Live, timeshiftTarget(target = 98_000, now = 100_000, oldestWall = 0))
        assertEquals(TimeshiftTarget.At(50_000, false), timeshiftTarget(target = 50_000, now = 100_000, oldestWall = 0))
        assertEquals(TimeshiftTarget.At(30_000, true), timeshiftTarget(target = 10_000, now = 100_000, oldestWall = 20_000))
        assertEquals(TimeshiftTarget.At(21_000, true), timeshiftTarget(target = 10_000, now = 100_000, oldestWall = 20_000, marginMs = 1_000))
        assertEquals(TimeshiftTarget.Live, timeshiftTarget(target = 0, now = 25_000, oldestWall = 20_000))
        assertEquals("1:05", formatDuration(65_000))
        assertEquals("1:01:01", formatDuration(3_661_000))
    }

    @Test
    fun usesSeparateShortAndHeldSeekSteps() {
        val config = DesktopConfig(tsStepSec = 2, tsStepSecLong = 15, tsStepUdSec = 90, tsStepUdLongMin = 6)
        assertEquals(2_000L, timeshiftSeekStep(config, horizontal = true, held = false))
        assertEquals(15_000L, timeshiftSeekStep(config, horizontal = true, held = true))
        assertEquals(90_000L, timeshiftSeekStep(config, horizontal = false, held = false))
        assertEquals(360_000L, timeshiftSeekStep(config, horizontal = false, held = true))
    }

    @Test
    fun savesBufferFromChosenMomentToFile() {
        val dir = Files.createTempDirectory("e2stream-ts-test").toFile()
        var now = 0L
        val buffer = TimeshiftBuffer(dir, 30, clock = { now }, reserveBytes = 0)
        try {
            buffer.write(packets(2000), 0, 2000 * TimeshiftBuffer.PACKET)
            now = 60_000
            buffer.write(packets(2000, 2000), 0, 2000 * TimeshiftBuffer.PACKET)
            now = 120_000
            val all = java.io.File(dir, "all.ts")
            assertEquals(4000L * TimeshiftBuffer.PACKET, buffer.saveTo(all, -1))
            assertEquals(4000L * TimeshiftBuffer.PACKET, all.length())
            val part = java.io.File(dir, "part.ts")
            assertEquals(2000L * TimeshiftBuffer.PACKET, buffer.saveTo(part, 60_000))
            assertEquals(0x47.toByte(), part.readBytes()[0])
        } finally {
            buffer.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordingNameIsSafeForWindows() {
        val name = TimeshiftBuffer.recordingName("TVP 1 HD", "Piłka nożna: Rumunia / Polska?", java.time.LocalDateTime.of(2026, 11, 14, 21, 5))
        assertEquals("TVP 1 HD – Piłka nożna_ Rumunia _ Polska_ – 2026-11-14 21.05.ts", name)
    }
}
