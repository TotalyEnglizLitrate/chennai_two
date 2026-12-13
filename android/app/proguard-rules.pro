# kotlinx.serialization keeps its generated serializers via its own consumer rules.
-dontwarn org.slf4j.**
-dontwarn io.ktor.**

# Ktor picks its engine and uses coroutine debug hooks reflectively; OkHttp/Okio ship their own rules.
-keep class io.ktor.client.engine.okhttp.** { *; }
-keep class io.ktor.serialization.kotlinx.json.** { *; }
-keepclassmembers class io.ktor.** { volatile <fields>; }
-dontwarn java.lang.management.**
-dontwarn org.slf4j.impl.**
# Our wire models are decoded reflectively by serializer lookup.
-keep,includedescriptorclasses class app.chennaitwo.api.**$$serializer { *; }
-keepclassmembers class app.chennaitwo.api.** { *** Companion; }
-keepclasseswithmembers class app.chennaitwo.api.** { kotlinx.serialization.KSerializer serializer(...); }
