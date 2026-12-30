# Keep gomobile-generated mihomo bridge classes
-keep class com.clashlite.core.** { *; }
-keep class go.** { *; }

# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.clashlite.android.data.model.**$$serializer { *; }
-keepclassmembers class com.clashlite.android.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.clashlite.android.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
