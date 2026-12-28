# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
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
