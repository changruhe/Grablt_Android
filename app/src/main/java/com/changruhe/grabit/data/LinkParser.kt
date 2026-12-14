package com.changruhe.grabit.data

object LinkParser {
    private val patterns: List<Pair<Platform, Regex>> = listOf(
        Platform.XHS to Regex("""https?://[^\s"'<>]*xhslink\.(?:cn|com)/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.XHS to Regex("""https?://[^\s"'<>]*xiaohongshu\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.DOUYIN to Regex("""https?://[^\s"'<>]*v\.douyin\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.DOUYIN to Regex("""https?://[^\s"'<>]*iesdouyin\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.DOUYIN to Regex("""https?://[^\s"'<>]*douyin\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.WEIBO to Regex("""https?://[^\s"'<>]*t\.cn/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.WEIBO to Regex("""https?://[^\s"'<>]*m\.weibo\.cn/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.WEIBO to Regex("""https?://[^\s"'<>]*weibo\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.WEIBO to Regex("""https?://[^\s"'<>]*weibo\.cn/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.KUAISHOU to Regex("""https?://[^\s"'<>]*v\.kuaishou\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.KUAISHOU to Regex("""https?://[^\s"'<>]*kuaishou\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.KUAISHOU to Regex("""https?://[^\s"'<>]*chenzhongtech\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
        Platform.KUAISHOU to Regex("""https?://[^\s"'<>]*ksapisrv\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE),
    )

    private val trailing = ".,!?】」）)\"'；;".toSet()

    fun parse(text: String): Pair<String, Platform>? {
        for ((platform, regex) in patterns) {
            val m = regex.find(text) ?: continue
            var url = m.value
            while (url.isNotEmpty() && url.last() in trailing) url = url.dropLast(1)
            if (url.isNotEmpty()) return url to platform
        }
        return null
    }
}
