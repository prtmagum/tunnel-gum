# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.tunnelgum.app.**$$serializer { *; }
-keepclassmembers class com.tunnelgum.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.tunnelgum.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room entities & DAOs
-keep class com.tunnelgum.app.data.local.** { *; }
