# Energy MK release rules.

# JNI bridge: method names and signatures are resolved by the JVM from Rust.
-keep class ua.mk.energy.app.core.RustBridge { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# kotlinx.serialization: keep generated serializers referenced via reflection.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-keepclassmembers class ** {
    *** Companion;
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class ua.mk.energy.app.core.**$$serializer { *; }
-keepclassmembers class ua.mk.energy.app.core.** {
    *** Companion;
}
-keepclasseswithmembers class ua.mk.energy.app.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
