# R8 正式构建保留规则：保护 kotlinx.serialization / Navigation 2.8 类型安全路由 / Room / Hilt / OkHttp / Security Crypto
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**

# kotlinx.serialization 生成的 $serializer 与 Companion
-keep,includedescriptorclasses class com.japt.pocket.v2.**$$serializer { *; }
-keepclassmembers class com.japt.pocket.v2.** {
    *** Companion;
}
-keepclasseswithmembers class com.japt.pocket.v2.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# Navigation Compose 2.8 @Serializable 路由类型（含 sealed interface 子类）
-keep class com.japt.pocket.v2.feature.navigation.AppDestination { *; }
-keep class com.japt.pocket.v2.feature.navigation.AppDestination$** { *; }

# 保护所有序列化数据模型与枚举名（DataStore / Room / EncryptedCacheStore JSON 反序列化）
-keep @kotlinx.serialization.Serializable class com.japt.pocket.v2.** { *; }
-keepclassmembers enum com.japt.pocket.v2.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# OkHttp / Conscrypt / Platform 反射警告压制
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.zxing.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
