package io.binnacle.obd.obd

/**
 * Tiny formula evaluator for custom/enhanced PIDs (Torque-style).
 * Variables A..Z are data bytes after the request echo. Supports + - * / %, parentheses,
 * unary minus, << >> & |, and functions signed(x) (8-bit), signed16(x), bit(x,n), min, max, abs.
 */
class Expr(private val src: String) {
    private var pos = 0
    private lateinit var vars: IntArray

    fun eval(bytes: IntArray): Double {
        vars = bytes; pos = 0
        val v = parseOr()
        skip()
        if (pos < src.length) throw IllegalArgumentException("Unexpected '${src[pos]}' at $pos")
        return v
    }

    private fun skip() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
    private fun peek(s: String): Boolean { skip(); return src.startsWith(s, pos) }
    private fun eat(s: String): Boolean = if (peek(s)) { pos += s.length; true } else false

    private fun parseOr(): Double {
        var v = parseAnd()
        while (true) { if (eat("|")) v = (v.toLong() or parseAnd().toLong()).toDouble() else return v }
    }
    private fun parseAnd(): Double {
        var v = parseShift()
        while (true) { if (eat("&")) v = (v.toLong() and parseShift().toLong()).toDouble() else return v }
    }
    private fun parseShift(): Double {
        var v = parseAdd()
        while (true) {
            v = when {
                eat("<<") -> (v.toLong() shl parseAdd().toInt()).toDouble()
                eat(">>") -> (v.toLong() shr parseAdd().toInt()).toDouble()
                else -> return v
            }
        }
    }
    private fun parseAdd(): Double {
        var v = parseMul()
        while (true) {
            v = when { eat("+") -> v + parseMul(); eat("-") -> v - parseMul(); else -> return v }
        }
    }
    private fun parseMul(): Double {
        var v = parseUnary()
        while (true) {
            v = when { eat("*") -> v * parseUnary(); eat("/") -> v / parseUnary(); eat("%") -> v % parseUnary(); else -> return v }
        }
    }
    private fun parseUnary(): Double = if (eat("-")) -parseUnary() else if (eat("+")) parseUnary() else parseAtom()

    private fun parseAtom(): Double {
        skip()
        if (eat("(")) { val v = parseOr(); if (!eat(")")) throw IllegalArgumentException("Missing )"); return v }
        val start = pos
        if (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) {
            if (src.startsWith("0x", pos, true)) {
                pos += 2; val s = pos
                while (pos < src.length && src[pos].isLetterOrDigit()) pos++
                return src.substring(s, pos).toLong(16).toDouble()
            }
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
            return src.substring(start, pos).toDouble()
        }
        while (pos < src.length && src[pos].isLetterOrDigit()) pos++
        val name = src.substring(start, pos)
        if (name.isEmpty()) throw IllegalArgumentException("Unexpected input at $pos")
        if (eat("(")) {
            val args = mutableListOf(parseOr())
            while (eat(",")) args += parseOr()
            if (!eat(")")) throw IllegalArgumentException("Missing )")
            return when (name.lowercase()) {
                "signed" -> args[0].toInt().let { if (it >= 128) it - 256 else it }.toDouble()
                "signed16" -> args[0].toInt().let { if (it >= 32768) it - 65536 else it }.toDouble()
                "bit" -> ((args[0].toLong() shr args[1].toInt()) and 1).toDouble()
                "min" -> args.min(); "max" -> args.max(); "abs" -> kotlin.math.abs(args[0])
                else -> throw IllegalArgumentException("Unknown function $name")
            }
        }
        if (name.length == 1 && name[0].uppercaseChar() in 'A'..'Z') {
            return vars.getOrElse(name[0].uppercaseChar() - 'A') { 0 }.toDouble()
        }
        throw IllegalArgumentException("Unknown variable $name")
    }
}
