package com.xiaozhi.ai.control

/**
 * 中文语音指令里的「音量」意图解析。
 *
 * 服务端不一定把「把音量调到 50」编排成 MCP tools/call（也可能只回一句 LLM 文本），
 * 所以设备端直接对 STT 文本做本地意图识别最可靠 —— 与「退出/挂断」本地路由同一思路。
 */
object VoiceVolumeParser {

    sealed class Intent {
        data class Absolute(val value: Int) : Intent()
        data class Relative(val delta: Int) : Intent()
        object Query : Intent()
        object None : Intent()
    }

    private val KEYWORDS = listOf(
        "音量", "声音", "声量", "调大", "调小", "调高", "调低",
        "大声", "小声", "静音", "大点声", "小点声", "媒体音量", "喇叭"
    )

    private val CN_DIGITS = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )

    /** 解析中文数字：五十=50、二十五=25、一百=100、十=10、百分之二十=20 */
    private fun chineseNumber(s: String): Int? {
        val t = s.removePrefix("百分之").removePrefix("百分")
        if (t.isEmpty()) return null
        var acc = 0
        var cur = 0
        var seen = false
        for (c in t) {
            when {
                CN_DIGITS.containsKey(c) -> { cur = CN_DIGITS[c]!!; seen = true }
                c == '百' -> { acc += (if (cur == 0) 1 else cur) * 100; cur = 0; seen = true }
                c == '十' -> { acc += (if (cur == 0) 1 else cur) * 10; cur = 0; seen = true }
                else -> return null
            }
        }
        return if (seen) (acc + cur).coerceIn(0, 100) else null
    }

    /** 从文本里抽 0~100 的数值：50 / 50% / 百分之五十 / 五十 / 调到三十 */
    private fun extractNumber(t: String): Int? {
        // 阿拉伯数字（优先）
        Regex("(\\d{1,3})").find(t)?.let { m ->
            val v = m.groupValues[1].toIntOrNull()
            if (v != null && v in 0..100) return v
        }
        // 「百分之X」
        Regex("百分之([零〇一二两三四五六七八九十百]+)").find(t)?.let { m ->
            chineseNumber("百分之" + m.groupValues[1])?.let { return it }
        }
        // 纯中文数字串（取最长的一段）
        val cn = Regex("[零〇一二两三四五六七八九十百]+").findAll(t)
            .map { it.value }.maxByOrNull { it.length }
        if (cn != null) chineseNumber(cn)?.let { return it }
        return null
    }

    fun parse(raw: String): Intent {
        val t = raw.trim().replace(Regex("[，。！？、,.!?\\s%％]"), "")
        if (t.isEmpty()) return Intent.None
        // 必须带音量语义，避免「调到 50 度」「第三个」之类误触发
        if (KEYWORDS.none { t.contains(it) }) return Intent.None

        // 1. 静音 / 关闭声音
        if (t.contains("静音") || t.contains("关闭声音") || t.contains("关掉声音") ||
            t.contains("不要声音") || t.contains("没声音")) {
            return Intent.Absolute(0)
        }
        // 2. 最大 / 最小（放在「调大」之前，避免「调到最大」被当成相对量）
        if (t.contains("最大") || t.contains("最高") || t.contains("拉满") || t.contains("满音量")) {
            return Intent.Absolute(100)
        }
        if (t.contains("最小") || t.contains("最低")) {
            return Intent.Absolute(5)
        }
        // 3. 明确数值：调到50 / 设置为30 / 音量五十 / 百分之二十
        //    关键：先剥掉「一点/一些/稍微」等相对量词，否则「音量调大一点」里的「一」
        //    会被中文数字解析成 1，误把音量设成 1%。
        val tNum = t.replace(Regex("一点点|一点|一些|稍微"), "")
        val hasExplicitSet = t.contains("调到") || t.contains("调成") || t.contains("调至") ||
            t.contains("设置") || t.contains("设为") || t.contains("改成") ||
            t.contains("百分之")
        val hasArabic = Regex("\\d").containsMatchIn(tNum)
        if (hasExplicitSet || hasArabic || t.contains("音量") || t.contains("声量")) {
            extractNumber(tNum)?.let { return Intent.Absolute(it) }
        }
        // 4. 查询当前音量
        if (t.contains("多少") || t.contains("几") || t.contains("当前") || t.contains("现在")) {
            return Intent.Query
        }
        // 5. 相对调节
        val small = t.contains("一点") || t.contains("一点点") || t.contains("稍微") ||
            t.contains("一些") || t.contains("点")
        val up = t.contains("调大") || t.contains("调高") || t.contains("大声") ||
            t.contains("大点声") || t.contains("大点") || t.contains("开大") || t.contains("加大")
        val down = t.contains("调小") || t.contains("调低") || t.contains("小声") ||
            t.contains("小点声") || t.contains("小点") || t.contains("关小") ||
            t.contains("减小") || t.contains("降低")
        return when {
            up -> Intent.Relative(if (small) 10 else 20)
            down -> Intent.Relative(if (small) -10 else -20)
            else -> Intent.Query   // 只提到「音量」没说怎么调，回读当前值
        }
    }
}
