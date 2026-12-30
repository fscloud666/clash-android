# Keep gomobile-generated mihomo bridge classes
-keep class com.clash.core.** { *; }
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
-keep,includedescriptorclasses class com.clash.android.data.model.**$$serializer { *; }
-keepclassmembers class com.clash.android.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.clash.android.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
