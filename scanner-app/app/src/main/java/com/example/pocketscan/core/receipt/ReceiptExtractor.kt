package com.example.pocketscan.core.receipt

/** 抽取结果，空字符串表示未能识别。 */
data class ExtractedReceipt(
    val date: String = "",
    val merchant: String = "",
    val amount: String = "",
    val currency: String = "",
    val category: String = ""
)

/**
 * 从 OCR 文本中抽取票据要素。
 *
 * 扫描全能王的票据要素由云端完成；这里用行级规则做本地近似，
 * 目标是把常见小票/发票的日期、商家、金额、币种和分类填到可编辑表单里。
 */
object ReceiptExtractor {

    private val DATE_PATTERNS = listOf(
        Regex("(20\\d{2})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?"),
        Regex("(20\\d{2})(\\d{2})(\\d{2})")
    )

    private val DATE_HINT = Regex("日期|开票|date", RegexOption.IGNORE_CASE)
    private val AMOUNT_HINT = Regex(
        "合计|总计|总额|金额|实付|应付|实收|小计|total|amount|sum",
        RegexOption.IGNORE_CASE
    )
    private val MONEY = Regex(
        "(?:[¥￥$€£]\\s*)?(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)"
    )
    private val CURRENCY_PREFIX = Regex("[¥￥$€£]|RMB|CNY|USD|HKD|EUR", RegexOption.IGNORE_CASE)

    private val MERCHANT_HINTS = listOf(
        "公司", "商店", "超市", "餐厅", "饭店", "酒店", "宾馆", "药店", "医院",
        "加油站", "商城", "广场", "中心", "商行", "门市", "便利店", "烧烤", "火锅"
    )
    private val MERCHANT_NOISE = listOf(
        "发票", "收据", "小票", "欢迎", "谢谢", "电话", "地址", "税号", "日期",
        "金额", "合计", "备注", "微信", "支付宝", "二维码", "扫描", "会员",
        "NO.", "单号", "流水号", "收银", "营业员", "机号"
    )

    /** 分类按优先级匹配，先命中先返回。 */
    private val CATEGORY_RULES = listOf(
        "医疗" to listOf("医院", "药房", "药店", "诊所", "药品", "体检", "门诊"),
        "住宿" to listOf("酒店", "宾馆", "民宿", "旅馆", "客房", "住宿"),
        "餐饮" to listOf("餐厅", "饭店", "餐饮", "咖啡", "奶茶", "烧烤", "火锅", "面馆", "小吃", "食堂"),
        "超市" to listOf("超市", "便利店", "百货", "商场", "购物中心"),
        "加油" to listOf("加油", "汽油", "柴油", "油站"),
        "交通" to listOf("出租", "打车", "滴滴", "地铁", "公交", "停车", "高速", "车费")
    )

    fun extract(text: String): ExtractedReceipt {
        if (text.isBlank()) return ExtractedReceipt()
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return ExtractedReceipt(
            date = extractDate(lines),
            merchant = extractMerchant(lines),
            amount = extractAmount(lines),
            currency = extractCurrency(text),
            category = extractCategory(text)
        )
    }

    private fun extractDate(lines: List<String>): String {
        // 优先看带“日期/开票/date”的行
        val ordered = lines.filter { DATE_HINT.containsMatchIn(it) } + lines
        for (line in ordered) {
            for (pattern in DATE_PATTERNS) {
                val match = pattern.find(line) ?: continue
                val year = match.groupValues[1].toIntOrNull() ?: continue
                val month = match.groupValues[2].toIntOrNull() ?: continue
                val day = match.groupValues[3].toIntOrNull() ?: continue
                if (year in 2000..2099 && month in 1..12 && day in 1..31) {
                    return "%04d-%02d-%02d".format(year, month, day)
                }
            }
        }
        return ""
    }

    private fun extractAmount(lines: List<String>): String {
        var bestScore = Int.MIN_VALUE
        var bestValue: String? = null
        var bestNumber = -1.0

        lines.forEachIndexed { index, line ->
            val hinted = AMOUNT_HINT.containsMatchIn(line)
            val hasCurrency = CURRENCY_PREFIX.containsMatchIn(line)
            val matches = MONEY.findAll(line).toList()
            matches.forEach { match ->
                val raw = match.groupValues[1]
                val hasDecimal = raw.contains('.')
                // 纯整数不可信（可能是数量、页码、电话），必须带小数或货币符号
                if (!hasDecimal && !hasCurrency) return@forEach
                val number = raw.replace(",", "").toDoubleOrNull() ?: return@forEach
                if (number <= 0.0 || number >= 10_000_000.0) return@forEach
                // 形如 2024.05 的年份排除
                if (number in 1990.0..2100.0 && !hasCurrency && !hinted) return@forEach

                var score = 0
                if (hinted) score += 4
                if (hasCurrency) score += 2
                if (hasDecimal) score += 1
                if (index < 6) score += 1
                if (line.length > 40) score -= 1

                if (score > bestScore || (score == bestScore && number > bestNumber)) {
                    bestScore = score
                    bestNumber = number
                    bestValue = raw.replace(",", "")
                }
            }
        }
        return bestValue.orEmpty()
    }

    private fun extractCurrency(text: String): String = when {
        Regex("HK\\$|HKD|港币|港元", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "HKD"
        Regex("USD|美元|US\\$", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "USD"
        Regex("EUR|欧元|€").containsMatchIn(text) -> "EUR"
        Regex("GBP|英镑|£").containsMatchIn(text) -> "GBP"
        Regex("人民币|RMB|CNY|￥|¥").containsMatchIn(text) -> "CNY"
        Regex("\\$").containsMatchIn(text) -> "USD"
        else -> ""
    }

    private fun extractCategory(text: String): String {
        CATEGORY_RULES.forEach { (category, keywords) ->
            if (keywords.any { text.contains(it) }) return category
        }
        return "其他"
    }

    private fun extractMerchant(lines: List<String>): String {
        var best: String? = null
        var bestScore = Int.MIN_VALUE

        lines.take(15).forEachIndexed { index, line ->
            val cleaned = cleanLine(line)
            if (cleaned.length !in 2..40) return@forEachIndexed
            if (cleaned.count { it.code in 0x4E00..0x9FFF } < 2) return@forEachIndexed
            if (MERCHANT_NOISE.any { cleaned.contains(it, ignoreCase = true) }) return@forEachIndexed
            if (DATE_HINT.containsMatchIn(cleaned)) return@forEachIndexed
            if (AMOUNT_HINT.containsMatchIn(cleaned)) return@forEachIndexed
            if (cleaned.count { it.isDigit() } * 2 >= cleaned.length) return@forEachIndexed

            var score = 10 - index
            if (MERCHANT_HINTS.any { cleaned.contains(it) }) score += 12
            if (cleaned.length in 4..20) score += 2
            if (score > bestScore) {
                bestScore = score
                best = cleaned
            }
        }
        return best.orEmpty()
    }

    private fun cleanLine(line: String): String = line
        .replace(Regex("^[\\s#>•·*\\-—]+"), "")
        .replace(Regex("^(商家|商户|店铺|店名|收款方)[:：]?"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}
