package io.github.lswlc33.zeehowebnext

/**
 * 日志搜索语法：空格表示“同时包含”，引号内保持整体，字段限定支持
 * method/api/title/level/category/account/status/dur/url，前缀 - 表示排除。
 * 解析和匹配都是纯函数，契约测试直接跑生产实现。
 */
internal object CouiLogQuery {
    private val fields = setOf("method", "api", "title", "level", "category", "account", "status", "dur", "url", "kind", "source")

    internal data class Term(val value: String, val negate: Boolean = false)
    internal data class FieldTerm(val field: String, val value: String, val negate: Boolean = false)
    internal data class Query(val terms: List<Term>, val fields: List<FieldTerm>) {
        val isEmpty: Boolean get() = terms.isEmpty() && fields.isEmpty()
    }

    fun parse(raw: String): Query {
        val terms = ArrayList<Term>()
        val limits = ArrayList<FieldTerm>()
        for (token in tokens(raw.trim())) {
            if (token.isEmpty()) continue
            val negate = token.length > 1 && token.startsWith("-")
            var body = if (negate) token.substring(1) else token
            val colon = body.indexOf(':')
            val name = if (colon > 0) body.substring(0, colon).lowercase() else ""
            if (colon > 0 && name in fields) {
                val value = body.substring(colon + 1).trim()
                if (value.isNotEmpty()) limits += FieldTerm(name, value, negate)
            } else if (body.isNotEmpty()) {
                terms += Term(body, negate)
            }
        }
        return Query(terms, limits)
    }

    /** 引号里的空格不切分；未闭合的引号按最后一个词收尾，不丢用户输入。 */
    private fun tokens(raw: String): List<String> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        for (ch in raw) {
            when {
                ch == '"' -> quoted = !quoted
                ch.isWhitespace() && !quoted -> { if (current.isNotEmpty()) { out += current.toString(); current.setLength(0) } }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    fun matches(query: Query, row: CouiJournalRow, text: String): Boolean {
        for (term in query.terms) {
            val hit = text.contains(term.value, ignoreCase = true)
            if (hit == term.negate) return false
        }
        for (limit in query.fields) {
            val hit = when (limit.field) {
                "status" -> compareNumber(row.json.optInt("status", 0).toDouble(), limit.value)
                "dur" -> compareNumber(row.json.optLong("durMs", 0).toDouble(), limit.value)
                "method" -> row.json.optString("method").equals(limit.value, ignoreCase = true)
                "level" -> row.level.equals(limit.value, ignoreCase = true)
                "category" -> row.category.equals(limit.value, ignoreCase = true)
                "kind" -> row.kind.equals(limit.value, ignoreCase = true)
                "account" -> row.account.contains(limit.value, ignoreCase = true) || row.accountId.contains(limit.value, ignoreCase = true)
                "title" -> row.title.contains(limit.value, ignoreCase = true)
                "api" -> row.json.optString("api").contains(limit.value, ignoreCase = true)
                "url" -> row.json.optString("url").contains(limit.value, ignoreCase = true)
                "source" -> row.json.optString("source").contains(limit.value, ignoreCase = true)
                else -> false
            }
            if (hit == limit.negate) return false
        }
        return true
    }

    /** 支持 >=400 / <300 / =200 / 200 这类写法；写不成数字就当“包含”处理，不假装匹配成功。 */
    private fun compareNumber(actual: Double, raw: String): Boolean {
        val value = raw.trim()
        for (op in listOf(">=", "<=", ">", "<", "=")) {
            if (!value.startsWith(op)) continue
            val number = value.substring(op.length).trim().toDoubleOrNull() ?: return false
            return when (op) {
                ">=" -> actual >= number
                "<=" -> actual <= number
                ">" -> actual > number
                "<" -> actual < number
                else -> actual == number
            }
        }
        val number = value.toDoubleOrNull() ?: return false
        return actual == number
    }
}
