plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    api("org.jsoup:jsoup:1.18.1")

    // Koog 真实内核（细粒度依赖，避免引入 anthropic/bedrock/ollama/端侧 client）：
    // openai-client 提供 OpenAILLMClient + executeStreaming；okhttp backend 适配 Android；
    // prompt-model 提供 LLModel/LLMProvider/LLMCapability/StreamFrame。
    api("ai.koog:prompt-executor-openai-client:1.4.0")
    api("ai.koog:http-client-okhttp:1.4.0")
    api("ai.koog:prompt-model:1.4.0")
    api("ai.koog:agents-core:1.4.0")
    api("ai.koog:agents-features-event-handler:1.4.0")

    // P2.5：官方 MCP Kotlin SDK 0.11.0（与 Kotlin 2.3.10 / Ktor 3.3.3 对齐，无需全局升级工具链）。
    // 仅用 client 模块承担协议握手/SSE GET/通知/重连；Ktor engine 由 app 侧提供。
    api("io.modelcontextprotocol:kotlin-sdk-client:0.11.0")
    implementation("io.ktor:ktor-client-core:3.3.3")
    implementation("io.ktor:ktor-client-cio:3.3.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
