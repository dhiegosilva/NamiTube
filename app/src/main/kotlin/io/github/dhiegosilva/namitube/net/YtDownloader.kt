package io.github.dhiegosilva.namitube.net

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit

/** OkHttp backed downloader for NewPipeExtractor. One shared client: connection pool and DNS cache are reused by the player. */
class YtDownloader(val client: OkHttpClient = defaultClient()) : Downloader() {
    override fun execute(request: NpRequest): Response {
        val body = request.dataToSend()?.toRequestBody()
        val b = Request.Builder().url(request.url())
            .method(request.httpMethod(), body ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null)
        b.header("User-Agent", USER_AGENT)
        for ((name, values) in request.headers()) { b.removeHeader(name); for (v in values) b.addHeader(name, v) }
        // NewPipe puts the visitor id only into the body. YouTube wants it in the header as well: without it the player answer is
        // often "Sign in to confirm you're not a bot", or its stream addresses stop working after the first megabyte (403), so a
        // song starts, then fails and is skipped. The official clients send both.
        if (visitorHeader && request.url().contains("/youtubei/v1/") && request.headers().keys.none { it.equals(VISITOR_HEADER, true) })
            request.dataToSend()?.let { VISITOR.find(String(it))?.groupValues?.get(1) }?.let { b.header(VISITOR_HEADER, it) }
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("rate limited", request.url())
            val headers = r.headers.toMultimap()
            val text = r.body?.string()
            keep(request, text)
            return Response(r.code, r.message, headers, text, r.request.url.toString())
        }
    }

    /**
     * The player answers of the last few videos (see DroppedFormats). They stay after being read: one lookup's result can be
     * converted more than once, and a second reader must not come away without them.
     */
    private val answers = object : LinkedHashMap<String, List<String>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>) = size > 6
    }

    private fun keep(request: NpRequest, text: String?) {
        if (!request.url().contains("/v1/player") || text?.contains("\"adaptiveFormats\"") != true) return
        val id = request.dataToSend()?.let { VIDEO_ID.find(String(it))?.groupValues?.get(1) } ?: return
        synchronized(answers) { answers[id] = (listOf(text) + answers[id].orEmpty()).take(3) }   // newest first
    }

    fun playerAnswers(id: String): List<String> = synchronized(answers) { answers[id].orEmpty() }

    companion object {
        private val VIDEO_ID = Regex("\"videoId\"\\s*:\\s*\"([^\"]+)\"")
        private const val VISITOR_HEADER = "X-Goog-Visitor-Id"
        private val VISITOR = Regex("\"visitorData\"\\s*:\\s*\"([^\"]+)\"")
        /** Off only to compare in tests. */
        @Volatile var visitorHeader = true
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"
        /**
         * IPv4 whenever the host has an IPv4 address. A phone on a home or mobile network usually has its own public IPv6 address,
         * and YouTube flags those far sooner than a shared IPv4 one: "Sign in to confirm you're not a bot" for the anonymous
         * lookup, while the official app on the same phone is let through. The stream addresses are tied to the address that
         * asked for them, so the lookup and the streams must both go the same way: one client for everything.
         */
        val IPV4_FIRST = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = Dns.SYSTEM.lookup(hostname)
                return all.filterIsInstance<Inet4Address>().ifEmpty { all }
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder().dns(IPV4_FIRST)
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).build()
    }
}
