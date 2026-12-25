package io.github.dhiegosilva.namitube.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider

/**
 * Renderers for both players. Media3's reflection-loaded extensions are off and decoder fallback is on; our own native decoders
 * (NativeDecoders) are added by hand: video AV1 through dav1d (player/av1) and VP9 through libvpx where no hardware decoder for
 * them exists, placed before MediaCodec so they also beat Android's slower software decoders; audio FFmpeg after MediaCodec.
 * [deepAudio] (music): an AudioTrack buffer of 1-2 s of PCM instead of ExoPlayer's 0.25-0.75 s. With dynamic scheduling the
 * playback thread then wakes a few times per second to top it up instead of every 10 ms, which is most of the CPU of audio-only
 * playback. Costs nothing audible: pause and seek still act at once (pause stops the AudioTrack, seek flushes it).
 */
@UnstableApi
fun renderers(ctx: Context, deepAudio: Boolean): DefaultRenderersFactory = object : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        if (!deepAudio) return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        // the music player's sound also feeds the visualizers (AudioTap copies only while one is on screen)
        return AudioTap.wrap(DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder().setMinPcmBufferDurationUs(1_000_000).setMaxPcmBufferDurationUs(2_000_000).build())
            .build())
    }
    override fun buildVideoRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                                     enableDecoderFallback: Boolean, eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                                     allowedVideoJoiningTimeMs: Long, out: ArrayList<androidx.media3.exoplayer.Renderer>) {
        if (io.github.dhiegosilva.namitube.player.av1.Dav1d.inUse)
            out.add(io.github.dhiegosilva.namitube.player.av1.Dav1dVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY))
        if (NativeDecoders.vpx)
            out.add(androidx.media3.decoder.vp9.LibvpxVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY))
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
    }
    // after Android's own audio decoders: FFmpeg only takes what they cannot play (AC-3, E-AC-3, TrueHD, DTS, MP2, ALAC on Android 10)
    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                                     enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: android.os.Handler,
                                     eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: ArrayList<androidx.media3.exoplayer.Renderer>) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        if (NativeDecoders.ffmpeg) out.add(androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }
    // captions come as WebVTT files next to the video (SingleSampleMediaSource): the text renderer decodes them itself
    override fun buildTextRenderers(context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper, extensionRendererMode: Int, out: ArrayList<androidx.media3.exoplayer.Renderer>) {
        out.add(androidx.media3.exoplayer.text.TextRenderer(output, outputLooper).apply { experimentalSetLegacyDecodingEnabled(true) })
    }
}.setEnableDecoderFallback(true).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
