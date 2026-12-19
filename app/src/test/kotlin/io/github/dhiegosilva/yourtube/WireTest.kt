package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.remote.Wire
import io.github.dhiegosilva.yourtube.yt.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import kotlin.concurrent.thread

class WireTest {
    private fun req(raw: String) = Wire.read(BufferedInputStream(raw.byteInputStream()))

    @Test fun parsesRequestLineQueryHeadersAndBody() {
        val body = """{"op":"seek","ms":1000}"""
        val r = req("POST /cmd?since=5&boot=a%20b HTTP/1.1\r\nHost: x\r\nX-Token: abc\r\nContent-Length: ${body.length}\r\n\r\n$body")!!
        assertEquals("POST", r.method); assertEquals("/cmd", r.path)
        assertEquals("5", r.query["since"]); assertEquals("a b", r.query["boot"])
        assertEquals("abc", r.headers[Wire.TOKEN]); assertEquals(body, r.body)
    }

    @Test fun emptyConnectionIsNull() = assertNull(req(""))

    @Test fun rejectsHugeHeadersAndBodies() {
        assertThrows(IllegalStateException::class.java) { req("GET / HTTP/1.1\r\nX: ${"a".repeat(9000)}\r\n\r\n") }
        assertThrows(IllegalArgumentException::class.java) { req("POST / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n") }
    }

    @Test fun itemsSurviveTheRoundTrip() {
        val l = listOf(VideoItem("dQw4w9WgXcQ", "Title \"quoted\" ü", "Channel", "UC1", "https://i.ytimg.com/x.jpg", 213), VideoItem("abc", "", ""))
        assertEquals(l, Wire.items(org.json.JSONArray(Wire.array(l).toString())))
    }

    @Test fun clientTalksToAServerOverRealSockets() {
        val s = ServerSocket(0)
        thread {
            s.accept().use { c ->
                val r = Wire.read(BufferedInputStream(c.getInputStream()))!!
                Wire.write(c.getOutputStream(), 200, """{"echo":"${r.method} ${r.path} ${r.headers[Wire.TOKEN]} ${r.body}"}""")
            }
        }
        val (code, body) = Wire.call("127.0.0.1", s.localPort, "POST", "/cmd", "{}", token = "t0k")
        s.close()
        assertEquals(200, code)
        assertEquals("POST /cmd t0k {}", org.json.JSONObject(body).getString("echo"))
    }

    @Test fun writeSetsLengthOfUtf8Bytes() {
        val out = ByteArrayOutputStream(); Wire.write(out, 404, """{"e":"ü"}""")
        val text = out.toString("UTF-8")
        assert(text.startsWith("HTTP/1.1 404 Not Found\r\n"))
        assert(text.contains("Content-Length: 10\r\n"))
    }
}
