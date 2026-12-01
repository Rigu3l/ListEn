# yt-dlp-android: python + ffmpeg natives are loaded reflectively.
-keep class com.yausername.** { *; }
-keep class org.python.** { *; }

# yt-dlp parses JSON into POJOs with field names, not getters.
-keep class com.yausername.youtubedl_android.mapper.** { *; }
-keepclassmembers class com.yausername.youtubedl_android.mapper.** { <fields>; }

# OkHttp / Okio ship their own rules; keep the optional Conscrypt hooks quiet.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# Media3 renderers are looked up by name in some paths.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
