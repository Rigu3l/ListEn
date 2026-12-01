# NewPipe Extractor: reflective JSON mapping + Rhino/JSoup internals.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.jsoup.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.json.** { *; }

# Rhino is loaded through reflection for signature deciphering on some services.
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**
-dontwarn javax.annotation.**
-dontwarn com.grack.nanojson.**
-dontwarn org.objenesis.**
-dontwarn com.fasterxml.jackson.**

# OkHttp / Okio ship their own rules; keep the optional Conscrypt hooks quiet.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Media3 renderers are looked up by name in some paths.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
