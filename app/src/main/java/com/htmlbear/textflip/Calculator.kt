package com.htmlbear.textflip

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Bounded expression grammar. No execution of user code, floating point or network. */
object Calculator {
    private val mc = MathContext.DECIMAL128
    private const val symbols = "0123456789+-−*/×хХxX÷%()., \u00a0"
    private const val limit = 160

    fun propose(text: String, cursor: Int, opt: Options, typed: Boolean): Proposal? {
        var end = cursor
        while (end > 0 && text[end - 1] == '=' && cursor - end < 4) end--
        val count = cursor - end
        if (count == 1 || count > 3 || (!typed && count > 0)) return null
        var start = end
        while (start > 0 && text[start - 1] in symbols && end - start <= limit) start--
        if (end - start > limit) return null
        // Do not eat the end of a word like "товарах" or a sentence separator.
        if (start > 0 && text[start - 1].isLetterOrDigit()) {
            while (start < end && text[start] in "хХxX.,") start++
            if (start == end || !text[start].isWhitespace()) return null
        }
        while (start < end && text[start].isWhitespace()) start++
        val expression = text.substring(start, end).trimEnd()
        val result = evaluate(expression, opt.decimals, opt.grouping) ?: return null
        val choice = Choice(result, expression, result)
        val automatic = when (count) {
            2 -> choice.copy(value = "$expression=$result")
            3 -> choice
            else -> null
        }
        return Proposal(start, listOf(choice), automatic, if (count == 2) 450 else 0)
    }

    fun evaluate(input: String, decimals: Int = 6, grouping: Boolean = false): String? {
        if (input.length !in 1..limit || decimals !in 0..12) return null
        val s = input.replace('−', '-').replace(',', '.').replace('÷', '/')
            .map { if (it in "×хХxX") '*' else it }.joinToString("")
        if (s.none { it in "+-*/%" }) return null
        return try {
            val parser = Parser(s)
            val value = parser.sum(0)
            if (!parser.finished() || !parser.operation) return null
            val plain = value.setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            if (plain.length > 200) return null
            val parts = plain.split('.')
            val integer = if (!grouping) parts[0] else {
                val digits = parts[0].removePrefix("-").reversed().chunked(3).joinToString("\u00a0").reversed()
                if (plain.startsWith('-')) "-$digits" else digits
            }
            if (parts.size == 2) integer + "," + parts[1] else integer
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private class Parser(val s: String) {
        var pos = 0
        var operation = false

        private fun spaces() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        fun finished(): Boolean { spaces(); return pos == s.length }

        private fun take(c: Char): Boolean {
            spaces()
            if (s.getOrNull(pos) != c) return false
            pos++
            return true
        }

        fun sum(depth: Int): BigDecimal {
            require(depth <= 16)
            var value = term(depth).first
            while (true) {
                val plus = when {
                    take('+') -> true
                    take('-') -> false
                    else -> return value
                }
                operation = true
                val (right, relative) = term(depth)
                val n = if (relative) value.multiply(right, mc) else right
                value = if (plus) value.add(n, mc) else value.subtract(n, mc)
            }
        }

        // A standalone percentage after + or - is relative to the subtotal.
        private fun term(depth: Int): Pair<BigDecimal, Boolean> {
            var (n, relative) = factor(depth)
            while (true) {
                val times = when {
                    take('*') -> true
                    take('/') -> false
                    else -> return n to relative
                }
                operation = true
                relative = false
                val right = factor(depth).first
                n = if (times) n.multiply(right, mc) else n.divide(right, mc)
            }
        }

        private fun factor(depth: Int): Pair<BigDecimal, Boolean> {
            val negative = take('-')
            if (!negative) take('+')
            var value = if (take('(')) {
                val result = sum(depth + 1)
                require(take(')'))
                result
            } else {
                spaces()
                val start = pos
                while (pos < s.length && s[pos] in "0123456789.") pos++
                require(pos - start in 1..32)
                BigDecimal(s.substring(start, pos), mc)
            }
            if (negative) value = value.negate()
            val percent = take('%')
            if (percent) {
                operation = true
                value = value.movePointLeft(2)
            }
            return value to percent
        }
    }
}
