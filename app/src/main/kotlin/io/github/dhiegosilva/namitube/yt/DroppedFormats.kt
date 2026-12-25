package io.github.dhiegosilva.namitube.yt

import org.json.JSONObject

/**
 * NewPipeExtractor drops a video format when another one has the same container and resolution label, so AV1 is lost wherever
 * H.264 exists at that size (360p, 240p, 144p and often more). The raw player answer still lists them: they are taken from there.
 */
object DroppedFormats {
    fun av1(answers: List<String>, listed: List<VStream>): List<VStream> {
        for (body in answers) {
            val formats = runCatching {
                val a = JSONObject(body).getJSONObject("streamingData").getJSONArray("adaptiveFormats")
                (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("url").isNotEmpty() }
            }.getOrNull() ?: continue
            // What the extractor appended to an address (its playback nonce) goes onto these too. An answer that shares no
            // address with the listed streams came from another client and is left alone.
            val suffix = listed.firstNotNullOfOrNull { s ->
                formats.firstOrNull { it.optInt("itag") == s.itag && s.url.startsWith(it.getString("url")) }
                    ?.let { s.url.substring(it.getString("url").length) }
            } ?: continue
            val have = listed.mapTo(HashSet()) { it.itag }
            return formats.filter { it.optInt("itag") !in have && !hdr(it) }.mapNotNull { stream(it, suffix) }
        }
        return emptyList()
    }

    private fun hdr(f: JSONObject): Boolean =
        f.optJSONObject("colorInfo")?.optString("transferCharacteristics").orEmpty().let { "2084" in it || "ARIB" in it }

    private fun stream(f: JSONObject, suffix: String): VStream? {
        val mime = f.optString("mimeType")
        val codecs = mime.substringAfter("codecs=\"", "").substringBefore('"')
        if (!codecs.startsWith("av01") || f.optInt("height") <= 0) return null
        fun range(name: String): LongRange? {
            val r = f.optJSONObject(name) ?: return null
            val start = r.optString("start").toLongOrNull() ?: return null
            val end = r.optString("end").toLongOrNull() ?: return null
            return (start..end).takeIf { !it.isEmpty() }
        }
        val init = range("initRange")
        val index = range("indexRange")
        return VStream(f.getString("url") + suffix, f.optInt("itag"), Codec.AV1, f.optInt("width"), f.optInt("height"), f.optInt("fps", 30),
            f.optInt("bitrate"), mime.substringBefore(';'), f.optString("contentLength").toLongOrNull() ?: 0, codecs,
            if (init != null && index != null) Ranges(init, index) else null, f.optString("approxDurationMs").toLongOrNull() ?: 0)
    }
}
