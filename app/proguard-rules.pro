# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.myaiphone.**$$serializer { *; }
-keepclassmembers class com.myaiphone.** { *** Companion; }
-keepclasseswithmembers class com.myaiphone.** { kotlinx.serialization.KSerializer serializer(...); }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**

# Room
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# Accessibility service + floating service must keep their entry points
-keep class com.myaiphone.service.** { *; }


# ---- Cactus engine JNI -------------------------------------------------------
# The native library resolves Java methods by exact name, so the bound class,
# its native methods and the token callback must survive R8.
-keep class com.cactus.CactusJNI { *; }
-keep interface com.cactus.CactusTokenCallback { *; }
-keep class com.cactus.** { *; }
-dontwarn com.cactus.**
