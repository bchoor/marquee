# The FFmpeg audio decoder: Media3 finds it by name and builds it by reflection
-keep class androidx.media3.decoder.ffmpeg.** { *; }

# The Dolby Digital encoder's native side
-keep class dev.icaruslab.marquee.Ac3Native { *; }

# Trailers: NewPipe's extractor (Rhino runs YouTube's player script)
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn com.google.re2j.**
-dontwarn org.jsoup.**
-dontwarn org.schabi.newpipe.extractor.**

# Exception class names stay readable: the log and the diagnostics report name a failure by its class
-keepnames class * extends java.lang.Throwable
