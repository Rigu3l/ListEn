# yt-dlp-android: python + ffmpeg natives are loaded reflectively.
-keep class com.yausername.** { *; }
-keep class org.python.** { *; }

# The engine parses JSON into POJOs with field names, not getters.
-keep class com.yausername.youtubedl_android.mapper.** { *; }
-keepclassmembers class com.yausername.youtubedl_android.mapper.** { <fields>; }

-dontwarn javax.annotation.**
-dontwarn org.python.**

# Media3 renderers are looked up by name in some paths.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
