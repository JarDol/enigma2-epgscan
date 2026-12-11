package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.io.path.createTempDirectory

class WindowsFeaturesTest {
    @Test
    fun eitCorrectionPreservesDescriptionAndOffersAlternative() {
        val now = System.currentTimeMillis() / 1000
        val original = EpgEvent(1, now - 60, 1200, "Audycja", "Krótki", "Pełny opis", "1:0:1:A:", "")
        val eit = original.copy(begin = original.begin + 90, duration = 1300, shortDesc = "", longDesc = "")
        val dir = createTempDirectory("eit-epg").toFile()
        try {
            val repo = EpgRepository(EpgStore(dir))
            repo.store.write(original.sref, listOf(original))
            repo.applyEit(original.sref, "", listOf(EitEvent(eit.id, eit.begin, eit.duration, eit.title, eit.shortDesc, eit.longDesc)), false)
            assertEquals(original, repo.cached(original.sref)!!.single())
            assertEquals(eit, repo.eitAlternative(original.sref, original, now))
            repo.applyEit(original.sref, "", listOf(EitEvent(eit.id, eit.begin, eit.duration, eit.title, eit.shortDesc, eit.longDesc)), true)
            val corrected = repo.cached(original.sref)!!.single()
            assertEquals(eit.begin, corrected.begin)
            assertEquals(eit.duration, corrected.duration)
            assertEquals(original.longDesc, corrected.longDesc)
            assertEquals(corrected, repo.store.read(original.sref)!!.second.single())
            assertEquals(null, EitEpg.alternative(eit, listOf(eit), now))
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun eitHandlesDifferentAndExpiredProgrammesWithoutLosingCachedEpg() {
        val now = System.currentTimeMillis() / 1000
        val base = EpgEvent(1, now - 300, 1200, "Pierwsza", "Opis", "", "1:0:1:A:", "")
        val different = base.copy(id = 2, begin = base.begin + 120, title = "Inna")
        val dir = createTempDirectory("eit-edge").toFile()
        try {
            val repo = EpgRepository(EpgStore(dir))
            repo.store.write(base.sref, listOf(base))
            fun asEit(event: EpgEvent) = EitEvent(event.id, event.begin, event.duration, event.title, event.shortDesc, event.longDesc)
            repo.applyEit(base.sref, "", listOf(asEit(different)), false)
            assertEquals(base, repo.nowNext(base.sref, now).first)
            assertEquals(different, repo.eitAlternative(base.sref, base, now))
            repo.applyEit(base.sref, "", listOf(asEit(different)), true)
            assertEquals(different, repo.cached(base.sref)!!.single())
            val expired = different.copy(begin = now - 2000, duration = 100)
            repo.applyEit(base.sref, "", listOf(asEit(expired)), true)
            assertEquals(different, repo.store.read(base.sref)!!.second.single())
            assertNull(repo.eitAlternative(base.sref, different, now))
            val noEpg = EpgRepository(EpgStore(dir.resolve("other")))
            noEpg.applyEit(base.sref, "", listOf(asEit(different)), false)
            assertEquals(different, noEpg.nowNext(base.sref, now).first)
        } finally {
            dir.listFiles()?.forEach { file -> file.listFiles()?.forEach { it.delete() }; file.delete() }
            dir.delete()
        }
    }

    @Test
    fun historyMovesChannelToFrontWithoutDuplicates() {
        var json = "[]"
        json = ChannelHistory.push(json, HistoryEntry("1:0:1:A:", "TVP 1", "b1"))
        json = ChannelHistory.push(json, HistoryEntry("1:0:1:B:", "TVP 2", "b1"))
        json = ChannelHistory.push(json, HistoryEntry("1:0:1:a", "TVP 1 HD", "b2"))
        val entries = ChannelHistory.parse(json)
        assertEquals(listOf("TVP 1 HD", "TVP 2"), entries.map { it.name })
        assertEquals("b2", entries.first().bouquet)
        repeat(60) { json = ChannelHistory.push(json, HistoryEntry("1:0:1:$it:", "K$it", "b")) }
        assertEquals(ChannelHistory.LIMIT, ChannelHistory.parse(json).size)
        assertEquals(emptyList(), ChannelHistory.parse("nie json"))
    }

    @Test
    fun historyPrioritizesBuffersThenPipAndRetainsViewingOrder() {
        val entries = listOf(
            HistoryEntry("1:0:1:A:", "Oglądany", "b1"),
            HistoryEntry("1:0:1:C:", "Stary", "b2"),
            HistoryEntry("1:0:1:B:", "Buforowany", "b1"),
            HistoryEntry("1:0:1:D:", "PiP wcześniej", "b3"),
        )
        val result = ChannelHistory.addPip(
            ChannelHistory.encode(entries),
            HistoryEntry("1:0:1:d", "PiP", "b4"),
        )
        val history = ChannelHistory.parse(result)
        assertEquals(listOf("Oglądany", "Stary", "Buforowany", "PiP"), history.map { it.name })
        assertEquals("b4", history.last().bouquet)
        val pip = setOf(serviceKey(history.last().ref))
        val buffered = setOf(serviceKey(entries[0].ref), serviceKey(entries[2].ref))
        assertEquals(listOf("Oglądany", "Buforowany", "PiP", "Stary"),
            ChannelHistory.ordered(history, buffered, pip).map { it.name })
        assertEquals(listOf("Oglądany", "PiP", "Stary", "Buforowany"),
            ChannelHistory.ordered(history, setOf(serviceKey(entries[0].ref)), pip).map { it.name })
        assertEquals(listOf("Oglądany", "Stary", "Buforowany", "PiP"),
            ChannelHistory.ordered(history, emptySet(), emptySet()).map { it.name })
        val added = ChannelHistory.parse(ChannelHistory.addPip(result, HistoryEntry("1:0:1:E:", "Nowy PiP", "b1")))
        assertEquals("Nowy PiP", added.last().name)
    }

    @Test
    fun historyShowsOnlyCurrentLocallyCachedProgramme() {
        val dir = createTempDirectory("history-epg").toFile()
        try {
            val now = System.currentTimeMillis() / 1000
            val event = EpgEvent(1, now - 60, 120, "Audycja", "", "", "1:0:1:A:", "")
            val repo = EpgRepository(EpgStore(dir))
            repo.store.write(event.sref, listOf(event))

            assertEquals(
                "${EpgTime.range(event.begin, event.end)}  ·  Audycja",
                historyProgramme(repo.nowNext("1:0:1:a", now).first),
            )
            assertNull(historyProgramme(repo.nowNext(event.sref, event.end).first))
            assertNull(historyProgramme(repo.nowNext("1:0:1:B:", now).first))
            assertNull(historyProgramme(event.copy(title = " ")))
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }

    }

    @Test
    fun historyLimitAndAndroidOrderKeepCurrentAndPipInPlace() {
        var saved = "[]"
        repeat(8) { saved = ChannelHistory.push(saved, HistoryEntry("ref$it", "Kanał $it", "b"), 5) }
        val entries = ChannelHistory.parse(saved)
        assertEquals(5, entries.size)
        assertEquals(listOf("Kanał 4", "Kanał 5", "Kanał 7", "Kanał 6", "Kanał 3"),
            ChannelHistory.orderedAroundCurrent(entries, "ref7", mapOf(serviceKey("ref3") to 2, serviceKey("ref6") to 1)).map { it.name })
        assertEquals(2, ChannelHistory.selectedIndex(entries, null, "ref5"))
        assertEquals(1, ChannelHistory.selectedIndex(entries, "ref6", "ref5"))
        assertEquals(0, ChannelHistory.selectedIndex(entries, null, "missing"))
        val restored = SettingsBackup.restore(DesktopConfig(), SettingsBackup.backup(DesktopConfig(historyLimit = 15, historyOrder = "current"))).config
        assertEquals(15, restored.historyLimit)
        assertEquals("current", restored.historyOrder)
    }

    @Test
    fun longOkEventPrefersCurrentAndFallsBackToNext() {
        val past = EpgEvent(1, 100, 50, "Past", "", "", "ref", "")
        val current = past.copy(id = 2, begin = 150, duration = 50, title = "Current")
        val next = past.copy(id = 3, begin = 200, duration = 50, title = "Next")
        val events = listOf(past, current, next)
        assertEquals(current, currentOrNextEpgEvent(events, 175))
        assertEquals(next, currentOrNextEpgEvent(listOf(past, next), 175))
        assertNull(currentOrNextEpgEvent(events, 250))
    }

    @Test
    fun historyProgrammeUpdatePreservesSelectionAndIgnoresOldWindows() {
        val pick = QuickPick(
            title = "Historia kanałów",
            options = listOf("TVP 1", "TVP 2"),
            selected = 1,
            subtitles = listOf("oglądany · Bukiet", "Bukiet"),
            tag = "history-new",
            translucentBackground = true,
            iconChannels = listOf(Channel(0, "TVP 1", "1:0:1:A:"), Channel(0, "TVP 2", "1:0:1:B:")),
            iconStyle = PiconStyle.PICONS,
        ) {}

        assertSame(pick, updateHistoryProgrammes(pick, "history-old", listOf("Stara audycja")))
        assertNull(updateHistoryProgrammes(null, "history-new", listOf("Audycja")))
        val updated = updateHistoryProgrammes(pick, "history-new", listOf("Audycja", null))!!
        assertEquals(1, updated.selected)
        assertEquals(pick.subtitles, updated.subtitles)
        assertEquals(pick.iconChannels, updated.iconChannels)
        assertEquals(pick.iconStyle, updated.iconStyle)
        assertEquals(pick.translucentBackground, updated.translucentBackground)
        assertEquals(listOf("Audycja", null), updated.details)
        assertSame(pick.onSelect, updated.onSelect)
    }

    @Test
    fun piconPackIdentityDetectsChangedHashesAndReceivers() {
        val first = Picons.packIdentity(" receiver ", 8088, 1, 100, "ABC")
        assertEquals(first, Picons.packIdentity("receiver", 8088, 2, 200, "abc"))
        kotlin.test.assertNotEquals(first, Picons.packIdentity("receiver", 8088, 1, 100, "def"))
        kotlin.test.assertNotEquals(first, Picons.packIdentity("other", 8088, 1, 100, "abc"))
        kotlin.test.assertNotEquals(
            Picons.packIdentity("receiver", 8088, 1, 100, ""),
            Picons.packIdentity("receiver", 8088, 2, 100, ""),
        )
        assertNull(Picons.packIdentity("receiver", 8088, 1, 0, "abc"))
    }

    @Test
    fun piconPackUpdatesExistingIconsOnlyAfterHashVerification() {
        val dir = createTempDirectory("picon-pack").toFile()
        val pack = dir.resolve("pack.zip")
        val icon = dir.resolve("channel.png").apply { writeText("old") }
        try {
            java.util.zip.ZipOutputStream(pack.outputStream()).use {
                it.putNextEntry(java.util.zip.ZipEntry(icon.name))
                it.write("new".toByteArray())
                it.closeEntry()
            }
            kotlin.test.assertFailsWith<java.io.IOException> { Picons.importPack(pack, dir, "bad-hash") }
            assertEquals("old", icon.readText())
            val sha = java.security.MessageDigest.getInstance("SHA-256")
                .digest(pack.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            assertEquals(1, Picons.importPack(pack, dir, sha))
            assertEquals("new", icon.readText())
        } finally {
            icon.delete()
            pack.delete()
            dir.delete()
        }
    }

    @Test
    fun powerButtonParsesLastTwoValuesRegardlessOfLanguage() {
        val polish = """
            Identyfikator GUID schematu zasilania: 381b4222-f694-41f0-9685-ff5bb260df2e  (Zrównoważony)
              Identyfikator GUID podgrupy: 4f971e89-eebd-4455-a8de-9e59040e7347  (Przyciski zasilania i pokrywa)
                Indeks możliwego ustawienia: 000
                Przyjazna nazwa możliwego ustawienia: Nic nie rób
                Indeks możliwego ustawienia: 003
            Indeks bieżącego ustawienia zasilania prądem przemiennym: 0x00000003
            Indeks bieżącego ustawienia zasilania prądem stałym: 0x00000001
        """.trimIndent()
        assertEquals(WindowsPowerButton.State(3, 1), WindowsPowerButton.parse(polish))
        assertNull(WindowsPowerButton.parse("brak"))
        assertEquals("Zamknij system (zasilacz) / Uśpij (bateria)", WindowsPowerButton.describe(WindowsPowerButton.State(3, 1)))
    }

    @Test
    fun bufferBannerShowsSpanAndDelay() {
        assertEquals("B 12:34", bufferBannerText(754_000, 500))
        assertEquals("B 12:34 · −1:05", bufferBannerText(754_000, 65_000))
        assertEquals("B 12:34 · tło 2/3", bufferBannerText(754_000, 500, 2, 3))
        assertEquals("B 12:34 · tło 2/3 (nagr. 1)", bufferBannerText(754_000, 500, 2, 3, 1))
        assertEquals("tło 2/3 (nagr. 2)", bufferBannerText(null, 0, 2, 3, 2))
        assertNull(bufferBannerText(null, 0))
    }

    @Test
    fun channelPlaybackBadgesPrioritizePictureInPictureAndMarkRecording() {
        assertEquals("B", channelPlaybackBadge(buffered = true, pipNumber = null)?.text)
        assertEquals("PiP 2", channelPlaybackBadge(buffered = true, pipNumber = 2)?.text)
        assertEquals("● PiP 2", channelPlaybackBadge(buffered = true, pipNumber = 2, recording = true)?.text)
        assertEquals(null, channelPlaybackBadge(buffered = false, pipNumber = null))
    }

    @Test
    fun channelPipActionFollowsCurrentState() {
        assertEquals(ChannelPipAction.ADD, channelPipAction(enabled = true, current = false, inPip = false))
        assertEquals(ChannelPipAction.CLOSE, channelPipAction(enabled = true, current = false, inPip = true))
        assertEquals(ChannelPipAction.CLOSE, channelPipAction(enabled = false, current = false, inPip = true))
        assertNull(channelPipAction(enabled = true, current = true, inPip = false))
        assertNull(channelPipAction(enabled = false, current = false, inPip = false))
    }
}
