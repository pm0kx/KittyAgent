package com.kitty.agent.agent

import com.kitty.agent.agent.subagent.SubagentConcurrencyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelToolCallsTest {

    @Test
    fun parallelSubAgentsAreOnByDefault() {
        assertTrue(shouldRunParallelToolCalls(listOf("task", "task"), AgentSettings()))
    }

    @Test
    fun tasksRunInParallelWhenEnabled() {
        val settings = AgentSettings(parallelSubAgents = true, maxParallelSubAgents = 2)
        assertTrue(shouldRunParallelToolCalls(listOf("task", "task"), settings))
    }

    @Test
    fun singleTaskStaysSequential() {
        val settings = AgentSettings(parallelSubAgents = true)
        assertFalse(shouldRunParallelToolCalls(listOf("task"), settings))
    }

    @Test
    fun mixedToolCallsStaySequential() {
        val settings = AgentSettings(parallelSubAgents = true)
        assertFalse(shouldRunParallelToolCalls(listOf("task", "read_file"), settings))
    }

    @Test
    fun maxParallelDefaultsToThree() {
        assertTrue(AgentSettings().maxParallelSubAgents == 3)
    }

    @Test
    fun safeParallelLimitIsCappedAtThree() {
        assertEquals(3, SubagentConcurrencyPolicy.limit(AgentSettings()))
        assertEquals(3, SubagentConcurrencyPolicy.limit(AgentSettings(maxParallelSubAgents = 99)))
        assertEquals(1, SubagentConcurrencyPolicy.limit(AgentSettings(maxParallelSubAgents = 0)))
    }
}
