package com.ashchan.cloudsaver.core.model

/**
 * 文件页的名称排序：**数字 → 字母 → 中文**，数字段按数值比（`2` 在 `10` 前）。
 *
 * 为什么不直接用 [NaturalOrder]：那边是「数字 → 汉字 → 字母」，是分享目录树的既有口径；
 * 文件浏览器更常见的是「数字打头、再字母、最后中文」，两种口径都保留，互不影响。
 *
 * 比较规则：
 * 1. 切成「数字段 / 文字段」逐段比；
 * 2. 数字段整体排在最前，段内按数值（前导零不影响结果，位数少的在前）；
 * 3. 文字段按首字符类别：字母(0) → 中文(1) → 其它符号(2)，同类别按字典序（忽略大小写）。
 */
object NameSort : Comparator<String> {

    private class Token(val text: String, val isNumber: Boolean)

    override fun compare(a: String, b: String): Int {
        val ta = tokens(a)
        val tb = tokens(b)
        val shared = minOf(ta.size, tb.size)
        for (i in 0 until shared) {
            val c = compareToken(ta[i], tb[i])
            if (c != 0) return c
        }
        if (ta.size != tb.size) return ta.size - tb.size
        return a.compareTo(b, ignoreCase = true)
    }

    /** 切成「数字段 / 文字段」的序列：`第10季` → [第][10][季] */
    private fun tokens(s: String): List<Token> {
        val out = mutableListOf<Token>()
        var i = 0
        while (i < s.length) {
            val digit = s[i].isDigit()
            var j = i
            while (j < s.length && s[j].isDigit() == digit) j++
            out += Token(s.substring(i, j), digit)
            i = j
        }
        return out
    }

    private fun compareToken(x: Token, y: Token): Int {
        // 数字段永远优先于文字段：`1 前言` 在 `A 特典` 前
        if (x.isNumber != y.isNumber) return if (x.isNumber) -1 else 1
        if (x.isNumber) return compareNumber(x.text, y.text)
        val rx = rank(x.text.firstOrNull())
        val ry = rank(y.text.firstOrNull())
        if (rx != ry) return rx - ry
        return x.text.compareTo(y.text, ignoreCase = true)
    }

    /** 去掉前导零后先比长度再比字典：`9` < `10` < `0100` == `100` */
    private fun compareNumber(x: String, y: String): Int {
        val sx = x.trimStart('0').ifEmpty { "0" }
        val sy = y.trimStart('0').ifEmpty { "0" }
        if (sx.length != sy.length) return sx.length - sy.length
        val c = sx.compareTo(sy)
        if (c != 0) return c
        return x.length - y.length
    }

    /** 文字段类别：字母(0) → 中文(1) → 其它(2) */
    private fun rank(ch: Char?): Int = when {
        ch == null -> 0
        ch.isLetter() && !isCjk(ch) -> 0
        isCjk(ch) -> 1
        else -> 2
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF ||
            code in 0xF900..0xFAFF || code in 0xFF00..0xFFEF
    }
}