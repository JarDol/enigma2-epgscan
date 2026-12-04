package pl.jardol.e2stream.desktop

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DecoderClientTest {
    @Test
    fun downloadsRecordingWithAuthenticationWithoutOverwriting() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var auth = ""
        var query = ""
        val data = byteArrayOf(0x47, 1, 2, 3)
        server.createContext("/file") { exchange ->
            auth = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            query = exchange.requestURI.rawQuery
            exchange.sendResponseHeaders(200, data.size.toLong())
            exchange.responseBody.use { it.write(data) }
        }
        server.start()
        val dir = Files.createTempDirectory("download-test").toFile()
        try {
            val client = DecoderClient(DesktopConfig(host = "127.0.0.1", httpPort = server.address.port, username = "user", password = "pass"))
            val recording = Recording("/hdd/A B.ts", "A B")
            var progress = 0L
            val file = client.downloadRecording(recording, dir) { written, _ -> progress = written }
            assertTrue(file.readBytes().contentEquals(data))
            assertEquals(data.size.toLong(), progress)
            assertEquals("Basic dXNlcjpwYXNz", auth)
            assertEquals("file=%2Fhdd%2FA+B.ts", query)
            assertFailsWith<IOException> { client.downloadRecording(recording, dir) }
            assertTrue(file.readBytes().contentEquals(data))
            assertEquals(listOf("A B.ts"), dir.listFiles()!!.map { it.name })
        } finally {
            server.stop(0)
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun failedDownloadDoesNotLeavePartialFile() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { exchange ->
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        server.start()
        val dir = Files.createTempDirectory("download-test").toFile()
        try {
            val client = DecoderClient(DesktopConfig(host = "127.0.0.1", httpPort = server.address.port))
            assertFailsWith<IOException> { client.downloadRecording(Recording("/hdd/film.ts", "Film"), dir) }
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            server.stop(0)
            dir.delete()
        }
    }

    @Test
    fun parsesMovieListWithDirectoriesFirstAndNewestRecordings() {
        val json = org.json.JSONObject(
            """
            {"directory": "/media/hdd/movie/", "bookmarks": ["Filmy/", ".Trash"],
             "movies": [
               {"filename": "/media/hdd/movie/a.ts", "eventname": "Stary", "servicename": "TVP 1",
                "recordingtime": 100, "length": "1:02:03", "description": "None"},
               {"filename": "/media/hdd/movie/b.ts", "eventname": "", "recordingtime": 200, "length": "45:10"}
             ]}
            """.trimIndent(),
        )

        val (directory, rows) = parseMovieList(json, "/x/")

        assertEquals("/media/hdd/movie/", directory)
        assertEquals(listOf("Filmy", "b", "Stary"), rows.map { it.title })
        assertEquals("/media/hdd/movie/Filmy/", rows[0].path)
        assertTrue(rows[0].isDir)
        assertEquals(2710L, rows[1].lengthSec)
        assertEquals(3723L, rows[2].lengthSec)
        assertEquals("", rows[2].description)
        assertEquals(0L, parseRecordingLength("abc"))
    }

    @Test
    fun parsesTimerListSkipsIncompleteRowsAndReadsFlags() {
        val json = org.json.JSONObject(
            """
            {"timers": [
              {"serviceref": "1:0:1:B:2:3:0:0:0:0:", "servicename": "TVP 2", "name": "Późny", "description": "None",
               "begin": 2000, "end": 3000, "eit": 7, "justplay": "1", "disabled": 0},
              {"serviceref": "", "begin": 1, "end": 2},
              {"serviceref": "1:0:1:A:2:3:0:0:0:0:", "servicename": "TVP 1", "name": "", "description": "Opis",
               "begin": 1000, "end": 1500, "justplay": false, "disabled": true}
            ]}
            """.trimIndent(),
        )

        val timers = parseTimerList(json)

        assertEquals(listOf("Opis", "Późny"), timers.map { it.title })
        assertTrue(timers[0].disabled)
        assertEquals(false, timers[0].switchOnly)
        assertTrue(timers[1].switchOnly)
        assertEquals(7, timers[1].eventId)
        assertEquals("", timers[1].description)
        assertFailsWith<IOException> { parseTimerList(org.json.JSONObject("{}")) }
    }

    @Test
    fun loadsCurrentEpgAndNormalizesServiceReferences() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var requestedQuery = ""
        var authorization = ""
        server.createContext("/api/epgnow") { exchange ->
            requestedQuery = exchange.requestURI.rawQuery
            authorization = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            val response = """{"events":[
                {"sref":"1:0:1:a:","title":"Film &amp; serial","begin_timestamp":100,"duration_sec":60},
                {"sref":"1:0:1:b:","title":"None"},
                {"sref":"","title":"Nieznany kanał"}
            ]}""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val client = DecoderClient(DesktopConfig(
                host = "127.0.0.1", httpPort = server.address.port, username = "user", password = "pass",
            ))
            val events = client.loadNow(Bouquet("TV", "bouquet:ref"))
            assertEquals(mapOf("1:0:1:A" to NowEvent("Film & serial", 100, 160)), events)
            assertEquals(events["1:0:1:A"], events[serviceKey("1:0:1:a::")])
            assertEquals("bRef=bouquet%3Aref", requestedQuery)
            assertEquals("Basic dXNlcjpwYXNz", authorization)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun reportsInvalidEpgResponse() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/epgnow") { exchange ->
            val response = """{"error":"unavailable"}""".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val client = DecoderClient(DesktopConfig(host = "127.0.0.1", httpPort = server.address.port))
            assertFailsWith<IOException> { client.loadNow(Bouquet("TV", "bouquet")) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun readsPluginBouquetsAndChannels() {
        val requestedPaths = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestedPaths += exchange.requestURI.toString()
            val response = when (exchange.requestURI.path) {
                "/api/info" -> """{"api":1,"version":"2.15.0"}"""
                "/api/bouquets" -> """{"bouquets":[{"name":"TV &amp; Radio","ref":"bouquet%3Aref"}]}"""
                "/api/services" -> """{"services":[{"num":4,"name":"Kanał 1","play":"1:0:1:100:200:300:4000000:0:0:0:"}]}"""
                else -> """{"error":"not found"}"""
            }.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(if (exchange.requestURI.path.startsWith("/api/")) 200 else 404, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()

        try {
            val port = server.address.port
            val client = DecoderClient(
                DesktopConfig(host = "127.0.0.1", httpPort = port, pluginPort = port),
            )
            val catalog = client.loadBouquets()
            val bouquet = catalog.bouquets.single()
            val channels = client.loadChannels(bouquet, catalog.usesPlugin)

            assertTrue(catalog.usesPlugin)
            assertEquals("TV & Radio", bouquet.name)
            assertEquals("Kanał 1", channels.single().name)
            assertTrue(requestedPaths.any { it.contains("bRef=bouquet%253Aref") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fallsBackToOpenWebifWhenPluginIsUnavailable() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val response = when (exchange.requestURI.path) {
                "/api/info" -> """{"error":"not found"}"""
                "/api/getservices" -> """{"services":[{"servicename":"Bukiet","servicereference":"1:7:1:0:0:0:0:0:0:0:"}]}"""
                else -> """{"services":[]}"""
            }.toByteArray(StandardCharsets.UTF_8)
            val status = if (exchange.requestURI.path == "/api/info") 404 else 200
            exchange.sendResponseHeaders(status, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()

        try {
            val port = server.address.port
            val catalog = DecoderClient(
                DesktopConfig(host = "127.0.0.1", httpPort = port, pluginPort = port),
            ).loadBouquets()

            assertTrue(!catalog.usesPlugin)
            assertEquals("Bukiet", catalog.bouquets.single().name)
        } finally {
            server.stop(0)
        }
    }
}
