package io.github.socek.finanse.data

/**
 * Dzieli skrypt SQL na pojedyncze instrukcje, bo sterownik SQLite kompiluje tylko jedną
 * naraz. Średnik nie kończy instrukcji w tekście, komentarzu ani w ciele triggera, które
 * kończy dopiero `END;` (z pominięciem `CASE … END`). Instrukcje złożone z samych
 * komentarzy są pomijane.
 */
object SqlSplitter {
    fun split(sql: String): List<String> {
        val result = mutableListOf<String>()
        val n = sql.length
        var i = 0
        var start = 0
        val words = mutableListOf<String>()
        var trigger = false
        var caseDepth = 0
        var last: String? = null
        var hasContent = false

        fun reset(next: Int) {
            start = next
            words.clear()
            trigger = false
            caseDepth = 0
            last = null
            hasContent = false
        }

        fun word(text: String) {
            var upper = text.uppercase()
            if (words.size < 4) words.add(upper)
            if (!trigger && words.size >= 3 && words[0] == "CREATE") {
                trigger = words[1] == "TRIGGER" ||
                    ((words[1] == "TEMP" || words[1] == "TEMPORARY") && words[2] == "TRIGGER")
            }
            if (trigger) {
                if (upper == "CASE") {
                    caseDepth++
                } else if (upper == "END" && caseDepth > 0) {
                    caseDepth--
                    upper = "_"
                }
            }
            last = upper
        }

        while (i < n) {
            val c = sql[i]
            if (c == '-' && sql.startsWith("--", i)) {
                val end = sql.indexOf('\n', i)
                i = if (end < 0) n else end + 1
                continue
            }
            if (c == '/' && sql.startsWith("/*", i)) {
                val end = sql.indexOf("*/", i + 2)
                i = if (end < 0) n else end + 2
                continue
            }
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                val close = if (c == '[') ']' else c
                var j = i + 1
                while (j < n) {
                    if (sql[j] == close) {
                        // Podwojony cudzysłów to znak w tekście, a nie jego koniec.
                        if (close != ']' && j + 1 < n && sql[j + 1] == close) {
                            j += 2
                            continue
                        }
                        break
                    }
                    j++
                }
                i = j + 1
                hasContent = true
                last = "LITERAL"
                continue
            }
            if (c.isLetterOrDigit() || c == '_') {
                var j = i
                while (j < n && (sql[j].isLetterOrDigit() || sql[j] == '_')) j++
                word(sql.substring(i, j))
                hasContent = true
                i = j
                continue
            }
            if (c == ';') {
                if (!trigger || last == "END") {
                    if (hasContent) result.add(sql.substring(start, i + 1).trim())
                    reset(i + 1)
                } else {
                    last = ";"
                }
                i++
                continue
            }
            if (!c.isWhitespace()) {
                hasContent = true
                last = c.toString()
            }
            i++
        }
        if (hasContent) result.add(sql.substring(start).trim())
        return result
    }
}
