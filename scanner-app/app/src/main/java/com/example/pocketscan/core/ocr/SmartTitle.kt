package com.example.pocketscan.core.ocr

/**
 * 从 OCR 文本提取文档标题。
 *
 * 扫描全能王把这个逻辑放在 native 的 getNameProposal 里；
 * 这里用轻量规则替代：取第一行有效文本，命中类型关键词时加前缀。
 */
object SmartTitle {

    private const val MAX_LENGTH = 24

    private val PAGE_FOOTER = Regex("^[-—\\s]*(第\\s*\\d+\\s*页|共\\s*\\d+\\s*页).*$")
    private val DATE_ONLY = Regex("^\\d{4}\\s*[-/.年]\\s*\\d{1,2}\\s*[-/.月]\\s*\\d{1,2}\\s*日?$")
    private val PURE_NUMBER = Regex("^\\d{1,6}$")
    private val ENUMERATED = Regex("^\\d{1,2}\\s*[.、)]")
    private val LEADING_MARK = Regex("^[\\s#>•·*\\-—]+|^[（(]?[0-9一二三四五六七八九十]+[）).、]\\s*")
    private val WHITESPACE = Regex("\\s+")

    /** 只作为版面标题、不适合做文档名的词。 */
    private val STOP_TITLES = setOf(
        "解答题", "选择题", "填空题", "判断题", "计算题", "简答题", "注意事项",
        "说明", "目录", "摘要", "前言", "正文", "附录", "参考答案", "第ⅰ卷", "第ii卷"
    )

    /** 出现在标题候选里就直接跳过的版式词。 */
    private val STOP_CONTAINS = listOf(
        "考生须知", "考生須知", "注意事项", "注意事項", "正确填涂", "正確填塗",
        "单选题", "單選題", "多选题", "多選題", "判断题", "判斷題",
        "填空题", "填空題", "解答题", "解答題", "选择题", "選擇題",
        "考号", "考號", "姓名", "班级", "班級", "学号", "學號", "密封线", "密封線",
        "请勿", "請勿", "请在", "請在", "评分", "評分", "得分"
    )

    private val TYPE_KEYWORDS = listOf(
        "发票", "合同", "简历", "病历", "试卷", "答题纸", "成绩单", "证明",
        "通知", "纪要", "报告", "报价单", "对账单", "收据", "行程单", "保单", "营业执照"
    )

    /** 返回建议标题；没有足够可信的文本时返回 null。 */
    fun fromOcrText(text: String): String? {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { ENUMERATED.containsMatchIn(it) }
            .map { clean(it) }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return null

        val head = lines.take(20)
        val candidate = head.firstOrNull { isGoodTitle(it) && it.length <= 20 }
            ?: head.firstOrNull { isGoodTitle(it) }
            ?: return null

        val type = TYPE_KEYWORDS.firstOrNull { keyword ->
            lines.take(10).any { it.contains(keyword) }
        }
        val title = if (type != null && !candidate.contains(type)) {
            "$type · $candidate"
        } else {
            candidate
        }
        return title.take(MAX_LENGTH).trim()
    }

    private fun clean(line: String): String =
        line.replace(LEADING_MARK, "").replace(WHITESPACE, " ").trim()

    private fun isGoodTitle(line: String): Boolean {
        if (line.length !in 4..40) return false
        if (STOP_TITLES.any { line.equals(it, ignoreCase = true) }) return false
        if (STOP_CONTAINS.any { line.contains(it) }) return false
        if (PAGE_FOOTER.matches(line) || DATE_ONLY.matches(line) || PURE_NUMBER.matches(line)) {
            return false
        }
        // 数字占一半以上的行多半是表格/题号，不适合做标题
        val digits = line.count { it.isDigit() }
        if (digits > 0 && digits * 2 >= line.length) return false
        // 至少两个汉字，过滤 "O樂O" 这类水印
        return line.count { it.code in 0x4E00..0x9FFF } >= 2
    }
}
