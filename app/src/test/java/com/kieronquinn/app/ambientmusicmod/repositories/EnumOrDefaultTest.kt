package com.kieronquinn.app.ambientmusicmod.repositories

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for the safe enum reader ([parseEnumOrDefault]) backing the sharedEnum
 * settings delegate — the B9 hardening against stale/corrupt stored values.
 */
class EnumOrDefaultTest {

    private enum class TestEnum { ALPHA, BETA, GAMMA }

    @Test
    fun existingConstantIsReturned() {
        assertEquals(TestEnum.BETA, parseEnumOrDefault("BETA", TestEnum.ALPHA))
        assertEquals(TestEnum.GAMMA, parseEnumOrDefault("GAMMA", TestEnum.ALPHA))
    }

    @Test
    fun removedConstantFallsBackToDefault() {
        assertEquals(
            TestEnum.ALPHA,
            parseEnumOrDefault("NO_LONGER_EXISTS", TestEnum.ALPHA)
        )
    }

    @Test
    fun nullValueFallsBackToDefault() {
        assertEquals(TestEnum.GAMMA, parseEnumOrDefault(null, TestEnum.GAMMA))
    }

    @Test
    fun caseMismatchFallsBackToDefault() {
        assertEquals(TestEnum.ALPHA, parseEnumOrDefault("alpha", TestEnum.ALPHA))
    }

    @Test
    fun emptyValueFallsBackToDefault() {
        assertEquals(TestEnum.BETA, parseEnumOrDefault("", TestEnum.BETA))
    }
}
