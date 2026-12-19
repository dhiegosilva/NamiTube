package io.github.dhiegosilva.yourtube.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider

/**
 * Renderers for both players. Software extensions are off (hardware/platform decoders only), and decoder fallback is on.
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
    // captions come as WebVTT files next to the video (SingleSampleMediaSource): the text renderer decodes them itself
    override fun buildTextRenderers(context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper, extensionRendererMode: Int, out: ArrayList<androidx.media3.exoplayer.Renderer>) {
        out.add(androidx.media3.exoplayer.text.TextRenderer(output, outputLooper).apply { experimentalSetLegacyDecodingEnabled(true) })
    }
}.setEnableDecoderFallback(true).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
