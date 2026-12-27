-keep class com.kitty.agent.agent.** { *; }
-keepattributes *Annotation*, InnerClasses, Signature
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jsoup.**
# Koog 1.4.0 的 ai.koog.utils.io.Coroutines_jvmKt 被 OkHttpKoogHttpClient 引用，
# 但该 JVM 文件不在 R8 的库类路径上（debug 的 D8 能正常编入）。保留类并抑制缺失告警，
# 避免 release minify 阶段直接失败或运行时 NoClassDefFoundError。
-keep class ai.koog.utils.io.** { *; }
-dontwarn ai.koog.utils.io.**
# CapturingKoogHttpClientFactory 通过 getConstructor(...) 反射创建 Koog 的 OkHttp 客户端，
# 需保留其类与全部构造函数，否则压缩后会抛 NoSuchMethodException。
-keep class ai.koog.http.client.okhttp.OkHttpKoogHttpClient { *; }
# Koog 的 Kotlin metadata 由比 R8 更新的 Kotlin 版本编译，解析时仅告警，不影响 dex。
-dontwarn kotlin.reflect.**
-dontwarn ai.koog.**
# Ktor 的 IntellijIdeaDebugDetector 引用 JVM 专有类，Android 上不存在，安全忽略。
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
