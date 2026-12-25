# NewPipeExtractor reflects on Rhino and uses protobuf-lite
-keep class org.mozilla.javascript.** { *; }
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
# protobuf-lite finds message fields (browseId_, ...) by name: playlists and the music charts fail without this
-keep class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-dontwarn org.mozilla.javascript.JavaToJSONConverters
-dontwarn org.mozilla.javascript.tools.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.jspecify.annotations.**

# AV1 through dav1d: JNI looks the native methods up by class and method name (app/src/main/cpp/dav1d_jni.cc)
-keep class io.github.dhiegosilva.namitube.player.av1.Dav1dNative { native <methods>; }

# Media3's FFmpeg audio and libvpx VP9 decoders (sources in app/src/main/java/androidx/media3/decoder, native code in cpp/)
# (keep, not only their names: the libraries register every one by name when they load, so none may be removed as unused)
-keep class androidx.media3.decoder.** { native <methods>; }
-keep, includedescriptorclasses class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
  private java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}
# fields and methods the native decoders reach through JNI
-keep class androidx.media3.decoder.VideoDecoderOutputBuffer { *; }
