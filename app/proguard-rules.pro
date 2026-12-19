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
