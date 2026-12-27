@file:JvmName("Coroutines_jvmKt")
package ai.koog.utils.io

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 平台类错配桥接：Koog 1.4.0 的 http-client-okhttp 是纯 JVM artifact，
 * 其非流式 post()/get() 第一行就调用 [getSuitableForIO] 选取 IO 调度器。
 * 但 Android 打包把 ai.koog:utils 解析为 utils-android，其中只有
 * Coroutines_androidKt，缺少这个 JVM 专有的 Coroutines_jvmKt，
 * 导致非流式请求（如上下文压缩 complete()）抛 NoClassDefFoundError 闪退。
 *
 * 这里用 @file:JvmName 生成与 JVM artifact 完全同名的类与方法签名
 * （public static final getSuitableForIO(Dispatchers): CoroutineDispatcher），
 * 让 dex 中存在该类；实现与 Koog JVM 版一致，直接返回 Dispatchers.IO。
 *
 * 放在 app 模块（Android classpath 无原类，不会冲突）；不要移到 agent 模块，
 * 否则会与 agent 单测 JVM classpath 中 utils-jvm 的同名类重复。
 */
fun Dispatchers.getSuitableForIO(): CoroutineDispatcher = Dispatchers.IO
