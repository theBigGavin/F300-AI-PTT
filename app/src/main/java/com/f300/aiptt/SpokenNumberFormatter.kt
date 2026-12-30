package com.f300.aiptt

/**
 * R203: conservative display formatting for Chinese ASR numerals.
 * Converts only explicit percentages, clock times, dotted version numbers, counted quantities and
 * number-only spans. Ordinary words containing numeral characters (一起/一直/统一/万一/十分感谢)
 * are left unchanged. The input text is never used for arithmetic beyond display conversion.
 */
internal object SpokenNumberFormatter {
    private const val DIGITS = "零〇○一二两三四五六七八九幺壹贰叁肆伍陆柒捌玖"
    private const val UNITS = "十百千万亿拾佰仟"
    private const val NUM = "[$DIGITS$UNITS]+"
    private const val FRAC = "[$DIGITS]+"
    private val digit = mapOf(
        '零' to '0', '〇' to '0', '○' to '0', '一' to '1', '幺' to '1', '壹' to '1',
        '二' to '2', '两' to '2', '贰' to '2', '三' to '3', '叁' to '3', '四' to '4', '肆' to '4',
        '五' to '5', '伍' to '5', '六' to '6', '陆' to '6', '七' to '7', '柒' to '7', '八' to '8', '捌' to '8', '九' to '9', '玖' to '9',
    )
    private fun valOf(c: Char): Long? = when (c) {
        '一', '幺', '壹' -> 1; '二', '两', '贰' -> 2; '三', '叁' -> 3; '四', '肆' -> 4; '五', '伍' -> 5
        '六', '陆' -> 6; '七', '柒' -> 7; '八', '捌' -> 8; '九', '玖' -> 9 else -> null
    }
    private fun sectionUnit(c: Char): Long? = when (c) {
        '十', '拾' -> 10; '百', '佰' -> 100; '千', '仟' -> 1000 else -> null
    }
    private fun digitString(s: String): String? = buildString { for (c in s) append(digit[c] ?: return null) }

    /** Returns canonical Arabic digits for an integer or decimal Chinese numeral, or null if invalid. */
    fun arabic(source: String): String? {
        if (source.isEmpty() || source.length > 30) return null
        val parts = source.split('点', '點')
        if (parts.size > 2) return null
        val integerText = parts[0]
        if (integerText.none { sectionUnit(it) != null || it == '万' || it == '亿' }) {
            val rawDigits = digitString(integerText) ?: return null
            if (parts.size == 1) return rawDigits
            val frac = digitString(parts[1]) ?: return null
            return "$rawDigits.$frac"
        }
        val integer = integer(integerText) ?: return null
        if (parts.size == 1) return integer.toString()
        val frac = digitString(parts[1]) ?: return null
        return "$integer.$frac"
    }

    private fun integer(text: String): Long? {
        if (text.isEmpty()) return null
        if (text.none { sectionUnit(it) != null || it == '万' || it == '亿' }) return digitString(text)?.toLongOrNull()
        var total = 0L
        var section = 0L
        var number = 0L
        var hadNumber = false
        var lastWasUnit = false
        for (c in text) {
            val d = valOf(c)
            if (d != null) { number = d; hadNumber = true; lastWasUnit = false; continue }
            if (c == '零' || c == '〇' || c == '○') { number = 0L; hadNumber = true; lastWasUnit = false; continue }
            val su = sectionUnit(c)
            if (su != null) {
                if (!hadNumber && lastWasUnit) return null
                if (!hadNumber) number = 1L
                if (number >= su) return null
                section += number * su; number = 0L; hadNumber = false; lastWasUnit = true; continue
            }
            val big = when (c) { '万' -> 10_000L; '亿' -> 100_000_000L; else -> 0L }
            if (big == 0L) return null
            section += number
            if (section == 0L) section = 1L
            total = if (big == 100_000_000L) (total + section) * big else total + section * big
            if (total < 0L || total > 9_999_999_999_999_999L) return null
            section = 0L; number = 0L; hadNumber = false; lastWasUnit = false
        }
        return (total + section + number).takeIf { it in 0L..9_999_999_999_999_999L }
    }

    private val percent = Regex("百分之($NUM(?:点$FRAC)?)")
    private val clock = Regex("($NUM)点($NUM)分(?:($NUM)秒)?")
    private val version = Regex("(版本(?:号|是|为)?\\s*)($NUM(?:[点點][$DIGITS]+)+)")
    private val ordinal = Regex("第($NUM)")
    private val units = listOf(
        "小时", "分钟", "毫秒", "厘米", "毫米", "公里", "千克", "公斤", "毫升", "个月", "星期",
        "个", "只", "条", "次", "遍", "位", "名", "人", "家", "台", "部", "张", "件", "份", "本", "页", "行", "列", "组", "队", "对", "套", "双", "步", "层", "楼",
        "年", "月", "日", "号", "周", "天", "晚", "秒", "米", "斤", "克", "吨", "升", "元", "岁", "倍", "下",
    ).sortedByDescending { it.length }.joinToString("|")
    private val counted = Regex("($NUM)(?:点($FRAC))?($units)")
    private val decimalDegree = Regex("(${NUM}点$FRAC)度")
    private val digitCode = Regex("([零〇○幺][$DIGITS]{5,})")
    private val bare = Regex("(?<=^|[，。！？、；：\\s（(])((?:负)?$NUM(?:点$FRAC)?)(?=$|[，。！？、；：\\s）),.!?])")

    fun normalizeForDisplay(input: String): String {
        if (input.isEmpty()) return input
        var text = input
        text = digitCode.replace(text) { m -> arabic(m.groupValues[1]) ?: m.value }
        text = percent.replace(text) { m -> arabic(m.groupValues[1])?.let { "$it%" } ?: m.value }
        text = clock.replace(text) { m ->
            val h = integer(m.groupValues[1]); val min = integer(m.groupValues[2]); val sec = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { integer(it) }
            if (h != null && min != null && h in 0L..24L && min in 0L..59L && (sec == null || sec in 0L..59L)) {
                "%02d:%02d".format(h, min) + (sec?.let { ":%02d".format(it) } ?: "")
            } else m.value
        }
        text = version.replace(text) { m ->
            val groups = m.groupValues[2].split('点', '點').mapNotNull { part -> integer(part)?.toString() }
            if (groups.isNotEmpty()) m.groupValues[1] + groups.joinToString(".") else m.value
        }
        text = decimalDegree.replace(text) { m -> arabic(m.groupValues[1])?.let { "${it}度" } ?: m.value }
        text = counted.replace(text) { m ->
            val raw = m.groupValues[1]
            val unit = m.groupValues[3]
            val hasPlace = raw.any { sectionUnit(it) != null || it == '万' || it == '亿' }
            val rawDigits = digitString(raw)?.length ?: 0
            if (!hasPlace && rawDigits > 1 && unit !in setOf("年", "月", "日", "号")) return@replace m.value
            if (raw == "一" && unit == "下") return@replace m.value
            val value = arabic(raw + (m.groupValues[2].takeIf { it.isNotEmpty() }?.let { "点$it" } ?: ""))
            if (value != null) value + unit else m.value
        }
        text = ordinal.replace(text) { m -> arabic(m.groupValues[1])?.let { "第$it" } ?: m.value }
        text = bare.replace(text) { m ->
            val raw = m.groupValues[1].removePrefix("负")
            val numeric = raw.any { sectionUnit(it) != null || it == '万' || it == '亿' } || raw.contains('点') || (digitString(raw)?.length ?: 0 >= 2)
            if (!numeric) m.value else arabic(raw)?.let { (if (m.groupValues[1].startsWith("负")) "-" else "") + it } ?: m.value
        }
        return text
    }
}
