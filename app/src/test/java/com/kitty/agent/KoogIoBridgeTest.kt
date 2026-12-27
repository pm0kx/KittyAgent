package com.kitty.agent

import ai.koog.utils.io.getSuitableForIO
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Koog 1.4.0 平台类错配回归测试。
 *
 * http-client-okhttp（纯 JVM artifact）的非流式 post() 会调用
 * ai.koog.utils.io.Coroutines_jvmKt.getSuitableForIO(Dispatchers)。
 * Android 的 utils-android 里只有 Coroutines_androidKt，缺这个类，
 * 导致上下文压缩等非流式请求 NoClassDefFoundError 闪退。
 * 本测试确保 app 模块提供的桥接类存在且行为正确。
 */
class KoogIoBridgeTest {

    @Test
    fun `getSuitableForIO returns Dispatchers IO`() {
        assertEquals(Dispatchers.IO, Dispatchers.getSuitableForIO())
    }

    @Test
    fun `bridge class has JVM name expected by Koog okhttp backend`() {
        val clazz = Class.forName("ai.koog.utils.io.Coroutines_jvmKt")
        assertNotNull(clazz)
        val method = clazz.getMethod("getSuitableForIO", kotlinx.coroutines.Dispatchers::class.java)
        assertEquals(kotlinx.coroutines.CoroutineDispatcher::class.java, method.returnType)
    }
}
