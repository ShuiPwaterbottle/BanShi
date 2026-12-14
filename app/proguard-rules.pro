# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.clipvault.app.**$$serializer { *; }
-keepclassmembers class com.clipvault.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.clipvault.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
