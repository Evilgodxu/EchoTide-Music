package com.yichao.evilgodxu.core.model.uiplugin

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

sealed interface UiExpr {
    fun eval(resolve: (List<String>) -> Any?): Any?

    data class Literal(val value: Any?) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? = value
    }

    data class Path(val segments: List<String>) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? = resolve(segments)
    }

    data class Unary(val op: String, val operand: UiExpr) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? {
            val v = operand.eval(resolve)
            return when (op) {
                "!" -> !toBool(v)
                "-" -> -(toDouble(v) ?: 0.0)
                else -> null
            }
        }
    }

    data class Binary(val op: String, val left: UiExpr, val right: UiExpr) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? {
            val l = left.eval(resolve)
            if (op == "&&") return toBool(l) && toBool(right.eval(resolve))
            if (op == "||") return toBool(l) || toBool(right.eval(resolve))
            val r = right.eval(resolve)
            return when (op) {
                "==" -> equalsLoose(l, r)
                "!=" -> !equalsLoose(l, r)
                "<" -> compareValues(l, r) < 0
                "<=" -> compareValues(l, r) <= 0
                ">" -> compareValues(l, r) > 0
                ">=" -> compareValues(l, r) >= 0
                "+" -> addValues(l, r)
                "-" -> numOrNull(l, r) { a, b -> a - b }
                "*" -> numOrNull(l, r) { a, b -> a * b }
                "/" -> numOrNull(l, r) { a, b -> if (b == 0.0) null else a / b }
                "%" -> numOrNull(l, r) { a, b -> if (b == 0.0) null else a % b }
                else -> null
            }
        }
    }

    data class Conditional(val cond: UiExpr, val yes: UiExpr, val no: UiExpr) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? =
            if (toBool(cond.eval(resolve))) yes.eval(resolve) else no.eval(resolve)
    }

    data class Call(val name: String, val args: List<UiExpr>) : UiExpr {
        override fun eval(resolve: (List<String>) -> Any?): Any? {
            val values = args.map { it.eval(resolve) }
            return when (name) {
                "min" -> numbers(values).minOrNull()
                "max" -> numbers(values).maxOrNull()
                "clamp" -> {
                    if (values.size < 3) null else {
                        val v = toDouble(values[0]) ?: 0.0
                        val lo = toDouble(values[1]) ?: v
                        val hi = toDouble(values[2]) ?: v
                        v.coerceIn(minOf(lo, hi), maxOf(lo, hi))
                    }
                }
                "abs" -> values.firstOrNull().let { toDouble(it)?.let(::abs) }
                "round" -> values.firstOrNull().let { toDouble(it)?.let(::round)?.let(::stripZeroDecimal) }
                "floor" -> values.firstOrNull().let { toDouble(it)?.let(::floor)?.let(::stripZeroDecimal) }
                "coalesce" -> values.firstOrNull { it != null }
                "fmtTime" -> formatDurationMs(toDouble(values.firstOrNull()) ?: 0.0)
                "str" -> values.firstOrNull().displayString()
                "len" -> when (val v = values.firstOrNull()) {
                    is String -> v.length
                    is List<*> -> v.size
                    is Map<*, *> -> v.size
                    else -> 0
                }
                "lower" -> values.firstOrNull().displayString().lowercase(Locale.ROOT)
                "upper" -> values.firstOrNull().displayString().uppercase(Locale.ROOT)
                "contains" -> {
                    val target = values.getOrNull(0)
                    val needle = values.getOrNull(1)
                    when (target) {
                        is String -> target.contains(needle.displayString())
                        is List<*> -> target.contains(needle)
                        is Map<*, *> -> target.containsKey(needle)
                        else -> false
                    }
                }
                "startsWith" -> values.firstOrNull().displayString().startsWith(values.getOrNull(1).displayString())
                "join" -> (values.firstOrNull() as? List<*>)?.joinToString(values.getOrNull(1).displayString().ifEmpty { ", " }) { it.displayString() }
                "pad2" -> toDouble(values.firstOrNull())?.toInt()?.let { it.toString().padStart(2, '0') } ?: ""
                else -> null
            }
        }
    }
}

fun Any?.displayString(): String = when (this) {
    null -> ""
    is Double -> if (isFinite() && this % 1.0 == 0.0) toLong().toString() else toString()
    is Float -> if (isFinite() && this % 1.0f == 0f) toLong().toString() else toString()
    else -> toString()
}

fun toBool(value: Any?): Boolean = when (value) {
    is Boolean -> value
    is Number -> value.toDouble() != 0.0
    is String -> value.equals("true", ignoreCase = true)
    else -> false
}

fun toDouble(value: Any?): Double? = when (value) {
    is Number -> value.toDouble().takeIf { it.isFinite() }
    is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
    is Boolean -> if (value) 1.0 else 0.0
    else -> null
}

private fun stripZeroDecimal(v: Double): Any = if (v % 1.0 == 0.0) v.toLong() else v

private fun numbers(values: List<Any?>): List<Double> = values.mapNotNull(::toDouble)

private fun numOrNull(l: Any?, r: Any?, op: (Double, Double) -> Double?): Any? {
    val a = toDouble(l) ?: return null
    val b = toDouble(r) ?: return null
    val result = op(a, b) ?: return null
    return if (result.isFinite()) stripZeroDecimal(result) else null
}

private fun addValues(l: Any?, r: Any?): Any? {
    if (l is String || r is String) return l.displayString() + r.displayString()
    return numOrNull(l, r) { a, b -> a + b }
}

private fun equalsLoose(l: Any?, r: Any?): Boolean {
    val a = toDouble(l)
    val b = toDouble(r)
    return if (a != null && b != null) a == b else l == r
}

private fun compareValues(l: Any?, r: Any?): Int {
    val a = toDouble(l)
    val b = toDouble(r)
    return if (a != null && b != null) a.compareTo(b) else l.displayString().compareTo(r.displayString())
}

fun formatDurationMs(ms: Double): String {
    val totalSec = (ms / 1000.0).toLong().coerceAtLeast(0L)
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}

/** 路径值读取：只走 Map/List 结构，不做反射 */
fun resolvePathValue(root: Any?, segments: List<String>): Any? {
    var current = root
    for (segment in segments) {
        current = when (val c = current) {
            is Map<*, *> -> c[segment]
            is List<*> -> segment.toIntOrNull()?.let { idx -> c.getOrNull(idx) }
            else -> null
        }
        if (current == null) return null
    }
    return current
}

internal class UiExprCompiler {
    private var nodes = 0
    private var depth = 0

    fun compile(input: String): UiExpr {
        nodes = 0
        depth = 0
        val parser = ExprParser(input)
        val result = parser.parse()
        return result
    }

    private inner class ExprParser(private val src: String) {
        private val tokens = mutableListOf<Tok>()
        private var pos = 0

        fun parse(): UiExpr {
            tokenize()
            val expr = parseTernary()
            if (pos != tokens.size - 1) fail("表达式存在多余内容")
            return expr
        }

        private fun nodeCount() {
            nodes++
            if (nodes > 128) fail("单个表达式节点超过 128 上限")
        }

        private inline fun <T> nested(block: () -> T): T {
            depth++
            if (depth > 16) fail("表达式括号嵌套超过 16 层")
            try {
                return block()
            } finally {
                depth--
            }
        }

        private fun tokenize() {
            var i = 0
            while (i < src.length) {
                val c = src[i]
                when {
                    c.isWhitespace() -> i++
                    c.isDigit() || (c == '.' && i + 1 < src.length && src[i + 1].isDigit()) -> {
                        val start = i
                        while (i < src.length && (src[i].isDigit() || src[i] == '.')) i++
                        val text = src.substring(start, i)
                        val value = text.toDoubleOrNull() ?: fail("非法数字 $text")
                        tokens.add(Tok.Num(if (value % 1.0 == 0.0) value.toLong() else value))
                    }
                    c == '\'' || c == '"' -> {
                        val quote = c
                        i++
                        val sb = StringBuilder()
                        while (i < src.length && src[i] != quote) {
                            if (src[i] == '\\' && i + 1 < src.length) {
                                i++
                                sb.append(when (src[i]) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    else -> src[i]
                                })
                            } else {
                                sb.append(src[i])
                            }
                            i++
                        }
                        if (i >= src.length) fail("字符串未闭合")
                        i++
                        tokens.add(Tok.Str(sb.toString()))
                    }
                    c.isLetter() || c == '_' -> {
                        val start = i
                        while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '.')) i++
                        tokens.add(Tok.Id(src.substring(start, i)))
                    }
                    i + 1 < src.length && src.substring(i, i + 2) in setOf("&&", "||", "==", "!=", "<=", ">=") -> {
                        tokens.add(Tok.Op(src.substring(i, i + 2)))
                        i += 2
                    }
                    c.toString() in setOf("!", "<", ">", "+", "-", "*", "/", "%", "(", ")", ",", "?", ":") -> {
                        tokens.add(Tok.Op(c.toString()))
                        i++
                    }
                    else -> fail("无法识别的表达式字符 '$c'")
                }
            }
            tokens.add(Tok.End)
        }

        private fun parseTernary(): UiExpr = nested {
            val cond = parseOr()
            if (match("?")) {
                val yes = parseTernary()
                expect(":")
                val no = parseTernary()
                nodeCount(); UiExpr.Conditional(cond, yes, no)
            } else cond
        }

        private fun parseOr(): UiExpr = parseLeft({ parseAnd() }, listOf("||"))
        private fun parseAnd(): UiExpr = parseLeft({ parseEquality() }, listOf("&&"))
        private fun parseEquality(): UiExpr = parseLeft({ parseCompare() }, listOf("==", "!="))
        private fun parseCompare(): UiExpr = parseLeft({ parseAdd() }, listOf("<", "<=", ">", ">="))
        private fun parseAdd(): UiExpr = parseLeft({ parseMul() }, listOf("+", "-"))
        private fun parseMul(): UiExpr = parseLeft({ parseUnary() }, listOf("*", "/", "%"))

        private fun parseLeft(next: () -> UiExpr, ops: List<String>): UiExpr {
            var left = next()
            while (peekOp() in ops) {
                val op = (tokens[pos++] as Tok.Op).value
                val right = next()
                nodeCount()
                left = UiExpr.Binary(op, left, right)
            }
            return left
        }

        private fun parseUnary(): UiExpr = nested {
            val op = peekOp()
            if (op == "!" || op == "-") {
                pos++
                val operand = parseUnary()
                nodeCount(); UiExpr.Unary(op, operand)
            } else parsePrimary()
        }

        private fun parsePrimary(): UiExpr {
            nodeCount()
            return when (val t = tokens.getOrElse(pos) { Tok.End }) {
                is Tok.Num -> { pos++; UiExpr.Literal(t.value) }
                is Tok.Str -> { pos++; UiExpr.Literal(t.value) }
                is Tok.Id -> {
                    pos++
                    when (t.value) {
                        "true" -> UiExpr.Literal(true)
                        "false" -> UiExpr.Literal(false)
                        "null" -> UiExpr.Literal(null)
                        else -> if (match("(")) {
                            if (!UiExprFunctionNames.ALLOWED.contains(t.value)) fail("不允许的函数 ${t.value}")
                            val args = mutableListOf<UiExpr>()
                            if (!match(")")) {
                                do { args.add(parseTernary()) } while (match(","))
                                expect(")")
                            }
                            UiExpr.Call(t.value, args)
                        } else UiExpr.Path(t.value.split('.'))
                    }
                }
                is Tok.Op -> if (t.value == "(") {
                    pos++
                    val inner = parseTernary()
                    expect(")")
                    inner
                } else fail("意外的运算符 ${t.value}")
                Tok.End -> fail("表达式意外结束")
            }
        }

        private fun peekOp(): String = (tokens.getOrNull(pos) as? Tok.Op)?.value.orEmpty()
        private fun match(op: String): Boolean = if (peekOp() == op) { pos++; true } else false
        private fun expect(op: String) { if (!match(op)) fail("缺少 '$op'") }

    }

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
}

private sealed interface Tok {
    data class Num(val value: Any) : Tok
    data class Str(val value: String) : Tok
    data class Id(val value: String) : Tok
    data class Op(val value: String) : Tok
    data object End : Tok
}

private object UiExprFunctionNames {
    val ALLOWED: Set<String> = setOf(
        "min", "max", "clamp", "abs", "round", "floor", "coalesce", "fmtTime",
        "str", "len", "lower", "upper", "contains", "startsWith", "join", "pad2",
    )
}
