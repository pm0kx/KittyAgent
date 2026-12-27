package com.kitty.agent.agent.shell.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** TerminalProvider SPI 与 TerminalRegistry 的行为约束。 */
class TerminalRegistryTest {

    private class FakeProvider(
        override val id: String,
        override val displayName: String = id,
        override val capabilities: TerminalCapabilities = TerminalCapabilities(),
        private val providerStatus: TerminalProviderStatus = TerminalProviderStatus.READY,
    ) : TerminalProvider {
        override fun status(): TerminalProviderStatus = providerStatus
    }

    @Test
    fun `注册后可按 id 精确查找`() {
        val local = FakeProvider(TerminalProviderIds.LOCAL, "Built-in Shell")
        val termux = FakeProvider(TerminalProviderIds.TERMUX, "Termux Shell")
        val registry = TerminalRegistry().register(local).register(termux)

        assertEquals(listOf(local, termux), registry.all())
        assertSame(local, registry.byId(TerminalProviderIds.LOCAL))
        assertSame(termux, registry.byId(TerminalProviderIds.TERMUX))
        assertNull(registry.byId("unknown"))
    }

    @Test
    fun `未知 id 回落到首个 provider 保证永远有终端可用`() {
        val local = FakeProvider(TerminalProviderIds.LOCAL)
        val termux = FakeProvider(TerminalProviderIds.TERMUX)
        val registry = TerminalRegistry().register(local).register(termux)

        assertSame(local, registry.resolve("not-registered"))
        assertSame(termux, registry.resolve(TerminalProviderIds.TERMUX))
    }

    @Test
    fun `注销后不再可被解析`() {
        val local = FakeProvider(TerminalProviderIds.LOCAL)
        val termux = FakeProvider(TerminalProviderIds.TERMUX)
        val registry = TerminalRegistry().register(local).register(termux)

        registry.unregister(TerminalProviderIds.TERMUX)

        assertNull(registry.byId(TerminalProviderIds.TERMUX))
        assertEquals(listOf(local), registry.all())
        // Termux 被摘掉后，配置里残留的 termux id 会回落到本地终端而不是崩溃。
        assertSame(local, registry.resolve(TerminalProviderIds.TERMUX))
    }

    @Test
    fun `provider 声明的能力可被上层直接读取`() {
        val termux = FakeProvider(
            id = TerminalProviderIds.TERMUX,
            capabilities = TerminalCapabilities(crossUid = true, interpreters = setOf("bash", "python")),
        )
        assertTrue(termux.capabilities.crossUid)
        assertEquals(setOf("bash", "python"), termux.capabilities.interpreters)
    }

    @Test
    fun `未配置状态可被 provider 报告`() {
        val termux = FakeProvider(
            id = TerminalProviderIds.TERMUX,
            providerStatus = TerminalProviderStatus.NOT_CONFIGURED,
        )
        assertEquals(TerminalProviderStatus.NOT_CONFIGURED, termux.status())
    }
}
