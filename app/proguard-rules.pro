# Keep JNI native methods and callbacks for Whisper & libtorrent4j
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

-keep class com.example.audiotorrent.data.lyrics.WhisperEngine {
    native <methods>;
}

-keep class com.example.audiotorrent.data.lyrics.SpeechWord {
    <init>(java.lang.String, long, long);
    *;
}

-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# Keep WebView @JavascriptInterface bridges if any
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep kotlinx.serialization & Navigation3 @Serializable keys
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.audiotorrent.**$$serializer { *; }
-keepclassmembers class com.example.audiotorrent.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.audiotorrent.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.example.audiotorrent.** { *; }

# Keep PdfBox-Android & FontBox resources/reflective loaders
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**

# Keep Jsoup DOM classes
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**

# Standard OkHttp / Conscrypt / JSR305 optional warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
