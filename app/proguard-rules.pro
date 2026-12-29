# R8 正式构建保留规则：保护 kotlinx.serialization / Navigation 2.8 类型安全路由 / Room / Hilt / OkHttp / Security Crypto
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**

# kotlinx.serialization 仅需保留生成的 $serializer 及 @Serializable 类的 Companion.serializer()，
# 不再锁定全包所有非序列化类与未使用的 data class 辅助方法，释放 R8 深度裁剪与内联。
-keep,includedescriptorclasses class com.japt.pocket.v2.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.japt.pocket.v2.** {
    *** Companion;
}
-keepclasseswithmembers class com.japt.pocket.v2.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
# Navigation Compose 2.8 @Serializable 路由类型（修正为真实包名 core.navigation，含 sealed interface 子类）
-keep class com.japt.pocket.v2.core.navigation.AppDestination { *; }
-keep class com.japt.pocket.v2.core.navigation.AppDestination$** { *; }

# 保护 @Serializable / DataStore 枚举按名称序列化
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
