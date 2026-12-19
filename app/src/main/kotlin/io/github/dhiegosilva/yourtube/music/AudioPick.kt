package io.github.dhiegosilva.yourtube.music

import io.github.dhiegosilva.yourtube.yt.AStream

/**
 * Audio is always YouTube's best Opus stream (itag 251, about 160 kbit/s without Premium): the best sound and cheap to decode.
 * AAC is only the fallback when there is no Opus stream or the device fails to play it; there is no setting.
 */
object AudioPick {
    fun best(audio: List<AStream>, aac: Boolean = false): AStream? =
        (if (aac) null else audio.filter { it.isOpus }.maxByOrNull { it.bitrate })
            ?: audio.filter { it.isAac }.maxByOrNull { it.bitrate } ?: audio.maxByOrNull { it.bitrate }
}
