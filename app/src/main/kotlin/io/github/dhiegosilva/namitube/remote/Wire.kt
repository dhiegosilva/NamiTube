package io.github.dhiegosilva.namitube.remote

import io.github.dhiegosilva.namitube.yt.VideoItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The remote protocol: plain HTTP/1.1 with JSON bodies on the local network (a phone hotspot), so it can be tried with curl.
 * Endpoints of the car: GET /hello, POST /pair {code}, GET /state?since=&boot= (long poll), POST /cmd {op, ...}.
 * The client uses raw sockets on purpose: the app keeps cleartext HTTP forbidden for everything else (YouTube).
 */
object Wire {
    /** Name in the /hello answer. It stays the app's first name, so phones and cars with older versions still find each other. */
    const val APP = "NamiTube"
    const val PORT = 47800
    const val NSD_TYPE = "_namitube._tcp."
    const val TOKEN = "x-token"
    private const val MAX_HEAD = 8 * 1024
    private const val MAX_BODY = 1024 * 1024

    class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)

    private fun line(inp: InputStream, budget: IntArray): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = inp.read(); if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (--budget[0] < 0) throw IllegalStateException("header too long")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
        }
    }

    private fun heads(inp: InputStream, budget: IntArray): Map<String, String> {
        val h = HashMap<String, String>()
        while (true) { val l = line(inp, budget) ?: break; if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.take(i).trim().lowercase()] = l.drop(i + 1).trim() }
        return h
    }

    private fun body(inp: InputStream, h: Map<String, String>): String {
        val n = h["content-length"]?.toIntOrNull() ?: 0
        require(n in 0..MAX_BODY) { "body too big" }
        val buf = ByteArray(n); var off = 0
        while (off < n) { val r = inp.read(buf, off, n - off); if (r < 0) break; off += r }
        return String(buf, 0, off, Charsets.UTF_8)
    }

    fun read(inp: BufferedInputStream): Req? {
        val budget = intArrayOf(MAX_HEAD)
        val first = line(inp, budget) ?: return null
        val parts = first.split(' '); if (parts.size < 2) return null
        val h = heads(inp, budget)
        val target = parts[1]
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        return Req(parts[0].uppercase(), target.substringBefore('?'), query, h, body(inp, h))
    }

    fun write(out: OutputStream, code: Int, json: String) {
        val b = json.toByteArray()
        val reason = when (code) { 200 -> "OK"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 429 -> "Too Many Requests"; else -> "Error" }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b); out.flush()
    }

    /** One request to another NamiTube; returns status and body. Throws on network errors. */
    fun call(host: String, port: Int, method: String, path: String, body: String? = null, token: String? = null, timeoutMs: Int = 4000, connectMs: Int = 2500): Pair<Int, String> =
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), connectMs); s.soTimeout = timeoutMs; s.tcpNoDelay = true
            val b = body?.toByteArray() ?: ByteArray(0)
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\nContent-Length: ${b.size}\r\n")
            if (body != null) head.append("Content-Type: application/json\r\n")
            if (token != null) head.append("$TOKEN: $token\r\n")
            s.getOutputStream().apply { write(head.append("\r\n").toString().toByteArray()); write(b); flush() }
            val inp = BufferedInputStream(s.getInputStream())
            val budget = intArrayOf(MAX_HEAD)
            val status = line(inp, budget)?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: throw java.io.IOException("no answer")
            status to body(inp, heads(inp, budget))
        }

    // ---------------------------------------------------------------- items

    fun json(v: VideoItem) = JSONObject().put("id", v.id).put("t", v.title).put("c", v.channel).put("ci", v.channelId).put("th", v.thumb).put("d", v.durationSec).put("a", v.audio)

    fun item(j: JSONObject) = VideoItem(j.getString("id"), j.optString("t"), j.optString("c"), j.optString("ci").ifEmpty { null },
        j.optString("th").ifEmpty { null }, j.optLong("d"), audio = j.optBoolean("a"))

    fun items(a: JSONArray?): List<VideoItem> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { runCatching { item(a.getJSONObject(it)) }.getOrNull() }

    fun array(l: List<VideoItem>) = JSONArray().apply { l.forEach { put(json(it)) } }
}
