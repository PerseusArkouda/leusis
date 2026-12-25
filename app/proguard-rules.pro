# Leusis ProGuard / R8 keep rules for future minified release builds

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.leusis.app.**$$serializer { *; }
-keepclassmembers class dev.leusis.app.** {
    *** Companion;
}
-keepclasseswithmembers class dev.leusis.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor CIO & coroutines
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
