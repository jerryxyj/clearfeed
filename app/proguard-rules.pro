# Keep annotations and generic signatures for serialization and JS bridge
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# Keep WebView @JavascriptInterface bridge
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class io.github.clearfeed.web.WebFilterBridge { *; }

# Keep kotlinx.serialization serializers
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.clearfeed.model.**$$serializer { *; }
-keepclassmembers class io.github.clearfeed.model.** {
    *** Companion;
}
-keep,includedescriptorclasses class io.github.clearfeed.filter.**$$serializer { *; }
-keepclassmembers class io.github.clearfeed.filter.** {
    *** Companion;
}
-keep,includedescriptorclasses class io.github.clearfeed.web.**$$serializer { *; }
-keepclassmembers class io.github.clearfeed.web.** {
    *** Companion;
}
-keep,includedescriptorclasses class io.github.clearfeed.update.**$$serializer { *; }
-keepclassmembers class io.github.clearfeed.update.** {
    *** Companion;
}

# OkHttp optional TLS providers
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
