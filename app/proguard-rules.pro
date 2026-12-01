# Spoopify ProGuard / R8 rules
-keep class com.spoopify.music.domain.model.** { *; }
-keep class com.spoopify.music.data.db.entities.** { *; }
-keep class com.spoopify.music.data.prefs.UserSettings { *; }
-keep class com.spoopify.music.data.supabase.** { *; }
-keep class com.spoopify.music.sharing.** { *; }
-keep class com.spoopify.music.lyrics.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Gson + R8 Full Mode: preserve TypeToken generic signatures, adapters, and SerializedName fields
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Preserve @JavascriptInterface bridges on WebView embed helpers in R8 full mode
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.spoopify.music.ui.components.** {
    @android.webkit.JavascriptInterface <methods>;
}

-dontwarn okhttp3.**
-dontwarn okio.**

# Preserve youtubedl-android, FFmpeg wrapper, and Jackson mapper/updater used at runtime
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class com.yausername.youtubedl_common.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

# Preserve Apache Commons Compress & IO classes used reflectively by ZipUtils (e.g. ExtraFieldUtils.register)
-keep class org.apache.commons.compress.** { *; }
-keep class org.apache.commons.io.** { *; }
-dontwarn org.apache.commons.**
-dontwarn org.tukaani.**
-dontwarn org.brotli.**
-dontwarn com.github.luben.**
