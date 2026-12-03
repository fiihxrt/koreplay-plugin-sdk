package com.github.tvbox.osc.mobile.ext.demo

import java.util.Locale

/**
 * 小型四则表达式引擎。它是纯 Kotlin 代码，故意不依赖 Android 或宿主 API，
 * 用来展示扩展可以拥有自己的业务逻辑和错误处理边界。
 */
internal object CalculatorEngine {
    fun evaluate(expression: String): String {
        val parser = Parser(expression)
        val value = parser.parseExpression()
        parser.skipWhitespace()
        require(parser.atEnd()) { "表达式后有多余内容" }
        require(value.isFinite()) { "结果不是有限数值" }
        return format(value)
    }

    private fun format(value: Double): String {
        if (value == 0.0) return "0"
        val rounded = String.format(Locale.US, "%.10f", value)
            .trimEnd('0')
            .trimEnd('.')
        return rounded
    }

    private class Parser(private val source: String) {
        private var index = 0

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                skipWhitespace()
                value = when {
                    take('+') -> value + parseTerm()
                    take('-') -> value - parseTerm()
                    else -> return value
                }
            }
        }

        private fun parseTerm(): Double {
            var value = parseFactor()
            while (true) {
                skipWhitespace()
                value = when {
                    take('*') || take('×') -> value * parseFactor()
                    take('/') || take('÷') -> {
                        val divisor = parseFactor()
                        require(divisor != 0.0) { "不能除以零" }
                        value / divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parseFactor(): Double {
            skipWhitespace()
            if (take('+')) return parseFactor()
            if (take('-')) return -parseFactor()
            if (take('(')) {
                val value = parseExpression()
                require(take(')')) { "缺少右括号" }
                return value
            }
            val start = index
            var dots = 0
            while (index < source.length) {
                val char = source[index]
                when {
                    char.isDigit() -> index++
                    char == '.' -> {
                        dots++
                        require(dots <= 1) { "数字格式无效" }
                        index++
                    }
                    else -> break
                }
            }
            require(index > start) { "需要数字" }
            return source.substring(start, index).toDoubleOrNull() ?: error("数字格式无效")
        }

        fun skipWhitespace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        fun atEnd(): Boolean = index >= source.length

        private fun take(expected: Char): Boolean {
            if (index < source.length && source[index] == expected) {
                index++
                return true
            }
            return false
        }
    }
}
