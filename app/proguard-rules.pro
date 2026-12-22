# vlessok R8 / ProGuard rules

# Preserve clean stack traces for crash diagnostics
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Keep all native JNI methods (hevtunnel / hev-socks5-tunnel)
-keep class org.amnezia.awg.hevtunnel.** { *; }
-keep class com.zaneschepke.** { *; }
-keep class hev.htproxy.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep Room entities, DAOs, and generated database classes
-keep class com.example.data.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep Android entry points declared in AndroidManifest.xml
-keep public class com.example.MainActivity { *; }
-keep public class com.example.vpn.VlessVpnService { *; }
-keep public class com.example.vpn.VlessTileService { *; }
-keep public class com.example.vpn.BootReceiver { *; }

# Keep Kotlin Metadata & Coroutines internals safely
-keep class kotlin.Metadata { *; }
-dontwarn kotlinx.coroutines.**
-dontwarn org.slf4j.**

# Yandex AppMetrica SDK
-keep class io.appmetrica.analytics.** { *; }
-dontwarn io.appmetrica.analytics.**

