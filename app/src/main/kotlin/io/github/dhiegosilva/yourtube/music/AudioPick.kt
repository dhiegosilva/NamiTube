package io.github.dhiegosilva.yourtube.music

import io.github.dhiegosilva.yourtube.yt.AStream

/**
 * The audio stream of one language track (the caller already chose the track: the original one unless the user picked another).
 * Best quality wins, whatever the codec: the highest bitrate, Opus on a tie (it sounds better at the same bitrate). Without
 * Premium that is Opus itag 251 (~130-160 kbit/s) over AAC itag 140 (128 kbit/s); with AAC 256 kbit/s (itag 141) it is AAC.
 * Left out unless nothing else exists: "stable volume" DRC copies (compressed dynamics) and codecs not every device decodes
 * (Dolby AC-3 / E-AC-3 5.1 tracks). [aac] = the fallback when the chosen stream does not play on this device.
 */
object AudioPick {
    fun best(audio: List<AStream>, aac: Boolean = false, allowDub: Boolean = false): AStream? {
        // a stream that YouTube's address marks as a dub is never played unless that language was chosen (a mislabelled track could be one)
        val own = if (allowDub) audio else audio.filter { !it.dubbed }.ifEmpty { audio }
        val playable = own.filter { it.isOpus || it.isAac }.ifEmpty { own }
        val clean = playable.filter { !it.drc }.ifEmpty { playable }
        if (aac) clean.filter { it.isAac }.maxByOrNull { rate(it) }?.let { return it }
        return clean.maxWithOrNull(compareBy<AStream>({ rate(it) }, { it.isOpus }))
    }

    /** The stream's bitrate in kbit/s (as NewPipe gives it), or what its itag normally carries when YouTube does not say. */
    fun rate(a: AStream): Int = a.bitrate.takeIf { it > 0 } ?: when (a.itag) {
        141 -> 256; 251 -> 160; 140 -> 128; 250 -> 70; 249 -> 50; 139 -> 48; else -> 0
    }
}
