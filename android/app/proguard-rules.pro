# Keep kotlinx.serialization serializers and models
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.copilotremote.core.model.**$$serializer { *; }
-keepclassmembers class com.copilotremote.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.copilotremote.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn okhttp3.**
-dontwarn okio.**
