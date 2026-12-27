plugins {
    id("com.android.application") version "8.7.3" apply false
    id("com.android.library") version "8.7.3" apply false
    // Koog 1.4.0 使用 Kotlin 2.3.10 编译；对齐版本以避免 metadata 版本不兼容。
    id("org.jetbrains.kotlin.android") version "2.3.10" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.10" apply false
}

// 注意：不要强制降级 OkHttp 到 4.x。
// Koog 1.4.0 用 OkHttp 5.3.2 的 EventSources.createFactory(Call.Factory) 重载编译，
// 强制 4.12.0（只有 createFactory(OkHttpClient)）会导致运行时 NoSuchMethodError 闪退。
// SSE onFailure 的 UnreadableResponseBody 问题改由自定义 KoogHttpClient.Factory
// 中的拦截器处理（见 KoogLlmClient）。
