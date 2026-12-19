package io.github.dhiegosilva.yourtube.net

import okhttp3.OkHttpClient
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
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("rate limited", request.url())
            val headers = r.headers.toMultimap()
            return Response(r.code, r.message, headers, r.body?.string(), r.request.url.toString())
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).build()
    }
}
