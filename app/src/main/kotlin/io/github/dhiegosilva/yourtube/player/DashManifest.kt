package io.github.dhiegosilva.yourtube.player

import io.github.dhiegosilva.yourtube.yt.AStream
import io.github.dhiegosilva.yourtube.yt.VStream

/**
 * A DASH manifest (MPD) for one YouTube video built from its progressive streams: one video Representation per resolution of
 * [ladder], the audio stream if it has index ranges. Each Representation is the whole file (SegmentBase); ExoPlayer reads the
 * index (MP4 sidx / WebM Cues) and loads segments of a few seconds with bounded byte ranges, which googlevideo serves at full speed.
 */
object DashManifest {
    fun build(ladder: List<VStream>, audio: AStream?, durationMs: Long): String {
        val dur = maxOf(durationMs, ladder.maxOfOrNull { it.approxMs } ?: 0, audio?.approxMs ?: 0)
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011" type="static" minBufferTime="PT1.5S" mediaPresentationDuration="PT${dur / 1000}.${"%03d".format(dur % 1000)}S">""")
        sb.append("<Period>")
        sb.append("""<AdaptationSet id="0" contentType="video" mimeType="${ladder.first().mime}" subsegmentAlignment="true">""")
        for (v in ladder) {
            val r = v.ranges!!
            sb.append("""<Representation id="v${v.itag}" codecs="${esc(v.codecs.ifEmpty { v.codec.prefix })}" bandwidth="${maxOf(v.bitrate, 1)}" width="${v.width}" height="${v.height}" frameRate="${v.fps}">""")
            sb.append("<BaseURL>").append(esc(v.url)).append("</BaseURL>")
            sb.append("""<SegmentBase indexRange="${r.index.first}-${r.index.last}"><Initialization range="${r.init.first}-${r.init.last}"/></SegmentBase>""")
            sb.append("</Representation>")
        }
        sb.append("</AdaptationSet>")
        if (audio?.ranges != null) {
            val r = audio.ranges
            sb.append("""<AdaptationSet id="1" contentType="audio" mimeType="${audio.mime}" subsegmentAlignment="true">""")
            sb.append("""<Representation id="a${audio.itag}" codecs="${esc(audio.codecName)}" bandwidth="${maxOf(audio.bitrate * 1000, 1)}" audioSamplingRate="${audio.sampleRate}">""")
            sb.append("""<AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="${audio.channels}"/>""")
            sb.append("<BaseURL>").append(esc(audio.url)).append("</BaseURL>")
            sb.append("""<SegmentBase indexRange="${r.index.first}-${r.index.last}"><Initialization range="${r.init.first}-${r.init.last}"/></SegmentBase>""")
            sb.append("</Representation></AdaptationSet>")
        }
        sb.append("</Period></MPD>")
        return sb.toString()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}
