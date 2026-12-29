package pl.jardol.e2stream.desktop

import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class NativeVlcPreviewTest {
    @Test
    fun timeshiftStillPlaysAfterReopeningAtAnOffset() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val source = System.getenv("E2STREAM_TEST_TS")?.let { java.io.File(it) }
        assumeTrue(source?.isFile == true)
        val root = Files.createTempDirectory("e2stream-timeshift-seek").toFile()
        val originalLog = AppLog.directory()
        AppLog.setDirectory(root.toPath().resolve("logs"))
        VlcRuntime.preferInternal = System.getenv("E2STREAM_TEST_BUNDLED") == "1"
        val buffer = TimeshiftBuffer(root.resolve("buffer"), 3, reserveBytes = 0)
        val bytes = source!!.readBytes()
        buffer.write(bytes, 0, bytes.size)
        val server = TimeshiftServer(buffer)
        val session = VlcSession(audioEnabled = false) { }
        val config = DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off")
        fun waitForFrames(previous: Long) {
            val deadline = System.currentTimeMillis() + 15_000
            while (session.frames.count.get() <= previous && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(session.frames.count.get() > previous, "Timeshift did not render after reopening")
        }
        try {
            session.play(server.url(0, 0), config)
            waitForFrames(0)
            val previous = session.frames.count.get()
            val offset = (bytes.size / 2 / 188 * 188).toLong()
            session.play(server.url(offset, 1), config)
            waitForFrames(previous)
        } finally {
            session.close()
            server.close()
            buffer.close()
            AppLog.setDirectory(originalLog)
            root.deleteRecursively()
        }
    }

    private fun verifyRecordingSeek(url: String, config: DesktopConfig) {
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val session = VlcSession(audioEnabled = false) { errors.add(it) }
        fun waitFor(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 25_000
            while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(condition(), "VLC time=${session.time()} length=${session.length()} frames=${session.frames.count.get()} errors=$errors")
        }
        try {
            session.play(url, config, recording = true)
            waitFor { session.length() > 60_000 && session.frames.count.get() > 0 }
            session.seekTo(30_000)
            waitFor { session.time() in 27_000..40_000 }
            val frames = session.frames.count.get()
            waitFor { session.frames.count.get() > frames }
            session.pause()
            val preview = VlcSession(audioEnabled = false) { errors.add(it) }
            try {
                preview.play(url, config, 45_000, recording = true)
                waitFor { preview.frames.count.get() > 0 && preview.time() in 42_000..55_000 }
                session.seekTo(10_000)
                waitFor { session.time() in 7_000..20_000 }
                assertTrue(session.isPaused)
            } finally {
                preview.close()
            }
            session.resume()
            val resumedFrames = session.frames.count.get()
            waitFor { session.frames.count.get() > resumedFrames }
            session.play(url, config, 45_000, recording = true)
            waitFor { session.time() in 42_000..55_000 }
        } finally {
            session.close()
        }
    }

    @Test
    fun realLocalAndDecoderRecordingsSeekWhenExplicitlyEnabled() {
        assumeTrue(System.getenv("E2STREAM_TEST_REAL_RECORDINGS") == "1")
        val config = DesktopConfig.load().copy(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off")
        val root = Files.createTempDirectory("e2stream-real-seek").toFile()
        val originalLog = AppLog.directory()
        AppLog.setDirectory(root.toPath())
        VlcRuntime.preferInternal = System.getenv("E2STREAM_TEST_BUNDLED") == "1"
        val server = LocalRecordingServer { LocalRecordings.root(config) }
        try {
            val local = LocalRecordings.list(config).first { it.lengthSec > 60 }
            verifyRecordingSeek(server.url(local), config)
            val decoder = DecoderClient(config)
            val recording = decoder.movies("").second.first { !it.isDir && it.path.endsWith(".ts") && it.lengthSec > 60 }
            verifyRecordingSeek(decoder.recordingUrl(recording.path), config)
        } finally {
            server.close()
            AppLog.setDirectory(originalLog)
            root.deleteRecursively()
        }
    }

    @Test
    fun segmentedRecordingSeeksAndResumesOverLocalHttp() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val source = System.getenv("E2STREAM_TEST_TS")?.let { java.io.File(it) }
        assumeTrue(source?.isFile == true)
        val root = Files.createTempDirectory("e2stream-recording-seek").toFile()
        val originalLog = AppLog.directory()
        AppLog.setDirectory(root.toPath().resolve("logs"))
        VlcRuntime.preferInternal = System.getenv("E2STREAM_TEST_BUNDLED") == "1"
        val dir = root.resolve("recording").apply { mkdir() }
        val bytes = source!!.readBytes()
        val split = (bytes.size / 2 / 188) * 188
        dir.resolve("00000.ts").writeBytes(bytes.copyOfRange(0, split))
        dir.resolve("00001.ts").writeBytes(bytes.copyOfRange(split, bytes.size))
        val server = LocalRecordingServer { root }
        val session = VlcSession(audioEnabled = false) { }
        if (VlcRuntime.preferInternal) assertEquals(VlcRuntime.Source.INTERNAL, VlcRuntime.loaded?.source)
        val config = DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off")
        fun waitFor(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 15_000
            while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(condition(), "VLC time=${session.time()} length=${session.length()} frames=${session.frames.count.get()}")
        }
        try {
            val url = server.url(Recording(LOCAL_PREFIX + dir.name, "test"))
            session.play(url, config, recording = true)
            waitFor { session.length() > 90_000 && session.frames.count.get() > 0 }
            session.seekTo(60_000)
            waitFor { session.time() in 58_000..70_000 }
            val frames = session.frames.count.get()
            waitFor { session.frames.count.get() > frames }
            session.seekTo(15_000)
            waitFor { session.time() in 13_000..25_000 }
            session.play(url, config, 45_000, recording = true)
            waitFor { session.time() in 43_000..55_000 }
        } finally {
            session.close()
            server.close()
            AppLog.setDirectory(originalLog)
            root.deleteRecursively()
        }
    }

    @Test
    fun automaticDeinterlaceFollowsFrameFlagsAcrossChannelChanges() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val progressive = System.getenv("E2STREAM_TEST_PROGRESSIVE")?.let { java.io.File(it) }
        val interlaced = System.getenv("E2STREAM_TEST_INTERLACED")?.let { java.io.File(it) }
        assumeTrue(progressive?.isFile == true && interlaced?.isFile == true)
        VlcRuntime.preferInternal = false
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val session = VlcSession { errors.add(it) }
        val messages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val log = VlcRuntime.factory().application().newLog().apply {
            setLevel(uk.co.caprica.vlcj.log.LogLevel.DEBUG)
            addLogListener { _, _, _, _, _, _, _, message -> messages.add(message) }
        }
        val automatic = DesktopConfig(
            vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "yadif2x",
            lightDecode = "off", skipProgressiveDeinterlace = true,
        )
        fun playAndCheck(file: java.io.File, config: DesktopConfig, expected: String, filter: String?) {
            messages.clear()
            val url = java.net.URI("file", "", file.toURI().path, null).toASCIIString()
            javax.swing.SwingUtilities.invokeAndWait { session.play(url, config) }
            val before = session.frames.count.get()
            val deadline = System.currentTimeMillis() + 10_000
            fun currentLogs() = messages.toList().dropWhile { "successfully opened" !in it }
            fun filterActive(lines: List<String>) = if (filter == "*") {
                lines.any { "using video filter module \"deinterlace\"" in it }
            } else lines.any { "using $filter deinterlace method" in it }
            while (System.currentTimeMillis() < deadline &&
                (currentLogs().none { expected in it } || session.frames.count.get() < before + 15 ||
                    (filter != null && !filterActive(currentLogs())))
            ) Thread.sleep(50)
            val current = currentLogs()
            val diagnostics = "VLC logs: ${current.filter { "deinterlac" in it || "interlaced" in it }}; errors: $errors"
            assertTrue(current.any { expected in it }, "Expected $expected; $diagnostics")
            assertTrue(session.frames.count.get() >= before + 15, "No rendered frames; $diagnostics")
            if (filter != null) {
                assertTrue(filterActive(current), "Filter not active; $diagnostics")
            } else {
                assertTrue(current.none { "using video filter module \"deinterlace\"" in it }, "Unexpected filter; $diagnostics")
            }
        }
        try {
            playAndCheck(progressive!!, automatic, "deinterlace -1, mode yadif2x, is_needed 0", null)
            session.uhdHint = true
            playAndCheck(interlaced!!, automatic.copy(lightDecode = "uhd"), "deinterlace -1, mode yadif2x, is_needed 1", "yadif2x")
            session.uhdHint = false
            playAndCheck(progressive, automatic, "deinterlace -1, mode yadif2x, is_needed 0", null)
            playAndCheck(interlaced, automatic.copy(vlcDeint = "bob"), "deinterlace -1, mode bob, is_needed 1", "bob")
            playAndCheck(interlaced, automatic.copy(vlcDeint = "auto"), "deinterlace -1, mode auto, is_needed 1", "*")
            session.uhdHint = true
            playAndCheck(progressive, automatic.copy(skipProgressiveDeinterlace = false, lightDecode = "uhd"), "deinterlace 1, mode yadif2x", "yadif2x")
            session.uhdHint = false
            playAndCheck(interlaced, automatic.copy(vlcDeint = "off"), "deinterlace 0, mode", null)
            assertTrue(errors.isEmpty(), errors.toString())
        } finally {
            session.close()
            log.release()
        }
    }

    @Test
    fun uhdHintAndDetectionKeepSelectedDeinterlaceWithLightDecoding() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val directory = Files.createTempDirectory("e2stream-vlc-uhd").toFile()
        val uhd = directory.resolve("uhd.png")
        val hd = directory.resolve("hd.png")
        ImageIO.write(BufferedImage(3840, 2160, BufferedImage.TYPE_INT_RGB), "png", uhd)
        ImageIO.write(BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB), "png", hd)
        VlcRuntime.preferInternal = false
        val session = VlcSession { }
        val mode = VlcSession::class.java.getDeclaredField("lastDeinterlace").apply { isAccessible = true }
        val detected = VlcSession::class.java.getDeclaredField("uhdDetected").apply { isAccessible = true }
        val options = VlcSession::class.java.getDeclaredField("lastOptions").apply { isAccessible = true }
        val config = DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "yadif2x", lightDecode = "uhd")
        fun url(file: java.io.File) = java.net.URI("file", "", file.toURI().path, null).toASCIIString()
        try {
            javax.swing.SwingUtilities.invokeAndWait {
                session.uhdHint = true
                session.play(url(hd), config)
            }
            assertEquals(uk.co.caprica.vlcj.player.base.DeinterlaceMode.YADIF2X, mode.get(session))
            assertTrue((options.get(session) as List<*>).contains(":avcodec-skiploopfilter=4"))
            javax.swing.SwingUtilities.invokeAndWait {
                session.resetFallbacks()
                session.uhdHint = false
                session.play(url(uhd), config)
            }
            val deadline = System.currentTimeMillis() + 20_000
            while ((!detected.getBoolean(session) || !(options.get(session) as List<*>).contains(":avcodec-skiploopfilter=4")) &&
                System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue(detected.getBoolean(session), "4K video was not detected")
            assertTrue((options.get(session) as List<*>).contains(":avcodec-skiploopfilter=4"))
            javax.swing.SwingUtilities.invokeAndWait { }
            Thread.sleep(500)
            assertEquals(uk.co.caprica.vlcj.player.base.DeinterlaceMode.YADIF2X, mode.get(session))
        } finally {
            session.close()
            uhd.delete()
            hd.delete()
            directory.delete()
        }
    }

    @Test
    fun subtitleTrackCanBeSelectedAndRendered() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val source = System.getenv("E2STREAM_TEST_SUBTITLE")
        assumeTrue(!source.isNullOrBlank() && java.io.File(source).isFile)
        VlcRuntime.preferInternal = false
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val session = VlcSession { errors.add(it) }
        try {
            val url = java.net.URI("file", "", java.io.File(source!!).toURI().path, null).toASCIIString()
            session.play(url, DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off"))
            val readyDeadline = System.currentTimeMillis() + 10_000
            while ((session.frames.count.get() == 0L || session.subtitleTracks().isEmpty()) &&
                System.currentTimeMillis() < readyDeadline
            ) Thread.sleep(100)
            val track = session.subtitleTracks().first()
            assertTrue(session.selectSubtitleTrack(-1))
            Thread.sleep(500)
            fun pixels(): IntArray? = session.frames.frame.value?.let { frame ->
                IntArray(frame.width * frame.height).also { frame.readPixels(it) }
            }
            val withoutSubtitle = assertNotNull(pixels())
            assertTrue(session.selectSubtitleTrack(track.id))
            assertEquals(track.id, session.selectedSubtitleTrack())
            val deadline = System.currentTimeMillis() + 7_000
            var changed = false
            while (!changed && System.currentTimeMillis() < deadline) {
                Thread.sleep(100)
                val frame = pixels()
                changed = frame != null && !frame.contentEquals(withoutSubtitle)
            }
            assertTrue(changed, "VLC did not render the subtitle on the video frame: $errors")
            assertTrue(session.selectSubtitleTrack(-1))
            assertEquals(-1, session.selectedSubtitleTrack())
            assertTrue(errors.isEmpty(), errors.toString())
        } finally {
            session.close()
        }
    }

    @Test
    fun silentKeyframePlayerKeepsMainAudioAndDecodesFewerFrames() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val source = System.getenv("E2STREAM_TEST_TS")
        assumeTrue(!source.isNullOrBlank() && java.io.File(source).isFile)
        VlcRuntime.preferInternal = false
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val main = VlcSession { errors.add(it) }
        val pip = VlcSession(audioEnabled = false, keyFramesOnly = true) { errors.add(it) }
        try {
            val config = DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off")
            val url = java.net.URI("file", "", java.io.File(source!!).toURI().path, null).toASCIIString()
            main.frames.displayIntervalMs = 150
            pip.frames.displayIntervalMs = 150
            main.play(url, config)
            pip.play(url, config)
            val deadline = System.currentTimeMillis() + 10_000
            while ((main.frames.count.get() == 0L || pip.frames.count.get() == 0L) && System.currentTimeMillis() < deadline) Thread.sleep(100)
            fun frameHash(player: VlcSession): Int? {
                val frame = player.frames.frame.value ?: return null
                val pixels = IntArray(frame.width * frame.height)
                frame.readPixels(pixels)
                return pixels.contentHashCode()
            }
            val mainFrames = mutableSetOf<Int>()
            val pipFrames = mutableSetOf<Int>()
            repeat(30) {
                frameHash(main)?.let(mainFrames::add)
                frameHash(pip)?.let(pipFrames::add)
                Thread.sleep(200)
            }
            val diagnostics = "${errors}\n${AppLog.snapshot().toString(Charsets.UTF_8)}"
            assertTrue(main.selectedAudioTrack() >= 0, "main audio track is not selected: $diagnostics")
            assertEquals(-1, pip.selectedAudioTrack(), "PiP must not open an audio output")
            assertTrue(pipFrames.size >= 2, "PiP did not render multiple keyframes")
            assertTrue(
                mainFrames.size > pipFrames.size * 2,
                "PiP did not skip non-key frames: main=${mainFrames.size}, pip=${pipFrames.size}\n$diagnostics",
            )
            assertTrue(errors.isEmpty(), errors.toString())
        } finally {
            pip.close()
            main.close()
        }
    }

    @Test
    fun twoVlcPlayersRenderIndependentlyAndSecondaryIsScaled() {
        assumeTrue(System.getenv("E2STREAM_TEST_VLC") == "1")
        val directory = Files.createTempDirectory("e2stream-vlc-test").toFile()
        val image = directory.resolve("frame.png")
        ImageIO.write(BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB), "png", image)
        VlcRuntime.preferInternal = false
        val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val main = VlcSession { errors.add(it) }
        val secondary = VlcSession(audioEnabled = false, keyFramesOnly = true) { errors.add(it) }
        try {
            val config = DesktopConfig(vlcRender = "cpu", vlcHwMode = "off", vlcDeint = "off")
            secondary.frames.frameLimit = 480 to 270
            secondary.frames.displayIntervalMs = 1000
            val url = java.net.URI("file", "", image.toURI().path, null).toASCIIString()
            main.play(url, config)
            secondary.play(url, config)
            val deadline = System.currentTimeMillis() + 15_000
            while ((main.frames.count.get() == 0L || secondary.frames.count.get() == 0L) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val diagnostics = "${errors}\n${AppLog.snapshot().toString(Charsets.UTF_8)}"
            assertTrue(main.frames.count.get() > 0, "main VLC did not render: $diagnostics")
            assertTrue(secondary.frames.count.get() > 0, "secondary VLC did not render: $diagnostics")
            val frame = assertNotNull(secondary.frames.frame.value)
            assertTrue(frame.width <= 480 && frame.height <= 270)
            secondary.close()
            assertNotNull(main.frames.frame.value)
            assertTrue(errors.isEmpty(), errors.toString())
        } finally {
            secondary.close()
            main.close()
            image.delete()
            directory.delete()
        }
    }
}
