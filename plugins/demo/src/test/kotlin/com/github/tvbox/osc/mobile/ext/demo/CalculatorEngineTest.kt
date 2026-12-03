package com.github.tvbox.osc.mobile.ext.demo

import org.junit.Assert.assertEquals
import org.junit.Test

class CalculatorEngineTest {
    @Test
    fun respectsOperatorPrecedenceAndParentheses() {
        assertEquals("20", CalculatorEngine.evaluate("2 + 3 × (4 + 2)"))
    }

    @Test
    fun supportsUnarySignsAndDecimals() {
        assertEquals("-1.5", CalculatorEngine.evaluate("-2.5 + 1"))
    }

    @Test
    fun rejectsDivisionByZero() {
        try {
            CalculatorEngine.evaluate("8 ÷ (2 - 2)")
            throw AssertionError("Expected division by zero to be rejected")
        } catch (error: IllegalArgumentException) {
            assertEquals("不能除以零", error.message)
        }
    }
}
