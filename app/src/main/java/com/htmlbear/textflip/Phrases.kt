package com.htmlbear.textflip

import java.util.Locale

enum class Mode(val label: String) {
    SPACE("По пробелу или нажатию"), TAP("Только по нажатию"), INSTANT("Сразу, если нет продолжения")
}

data class Phrase(
    val key: String, val body: String, val extra: String = "",
    val mode: Mode = Mode.SPACE, val favorite: Boolean = false,
    val enabled: Boolean = true, val uses: Int = 0
) {
    val id = key.lowercase(Locale.ROOT)

    fun checked(): Phrase {
        require(key.length in 1..64 && key.none { it.isWhitespace() || it.isISOControl() }) {
            "Сокращение должно содержать от 1 до 64 символов без пробелов"
        }
        require(!key.startsWith("..")) { "Две точки в начале зарезервированы для поиска" }
        require(body.isNotBlank() && body.length <= 64000 && '\u0000' !in body) {
            "Введите непустую фразу до 64 000 символов"
        }
        require(extra.length <= 64000 && uses >= 0) { "Некорректные данные фразы" }
        return this
    }
}

data class Options(
    val minChars: Int = 2,
    val calc: Boolean = true, val preview: Boolean = true,
    val decimals: Int = 6, val grouping: Boolean = false,
    val space: Boolean = true
)

data class Choice(val title: String, val hint: String, val value: String, val id: String? = null)
data class Proposal(
    val from: Int, val items: List<Choice>, val automatic: Choice? = null, val delayMs: Long = 0
)

class PhraseIndex(rows: List<Phrase>) {
    private val active = rows.filter { it.enabled }.sortedWith(
        compareByDescending<Phrase> { it.favorite }.thenByDescending { it.uses }.thenBy { it.id }
    )
    private val exact = active.associateBy { it.id }
    private val initials = active.groupBy { it.id.first() }

    // Only the text before the caret participates. A change elsewhere must never run a command.
    fun suggest(text: String, cursor: Int, opt: Options, typed: Boolean): Proposal? {
        if (cursor !in 1..text.length) return null
        if (cursor < text.length && text[cursor].isLetterOrDigit()) return null
        val last = text[cursor - 1]
        if (opt.calc && (last == '=' || opt.preview && (last.isDigit() || last == ')' || last == '%'))) {
            Calculator.propose(text, cursor, opt, typed)?.let { return it }
        }
        val spaced = last == ' ' || last == '\u00a0'
        val end = if (spaced) cursor - 1 else cursor
        if (end == 0) return null
        var start = end
        while (start > 0 && end - start < 64 && !text[start - 1].isWhitespace()) start--
        val raw = text.substring(start, end)
        if (raw.startsWith("..") && !spaced) {
            val query = raw.drop(2).lowercase(Locale.ROOT)
            val hits = active.filter {
                if (query.isEmpty()) it.favorite else it.body.contains(query, true) || it.id.contains(query)
            }
            return hits.take(40).map { it.choice() }.takeIf { it.isNotEmpty() }?.let { Proposal(start, it) }
        }
        // Try the entire token first, then a word following punctuation (for example an opening quote).
        for (i in raw.indices) {
            val at = start + i
            if (at > 0 && (text[at - 1].isLetterOrDigit() || text[at - 1] in "_/@")) continue
            if (i > 0 && (raw[i - 1] !in "([«“\"',:!?")) continue
            val key = raw.substring(i).lowercase(Locale.ROOT)
            val match = exact[key]
            if (spaced) {
                if (typed && opt.space && match != null && match.mode != Mode.TAP) {
                    val choice = match.choice()
                    return Proposal(at, listOf(choice), choice)
                }
                continue
            }
            if (match == null && key.length < opt.minChars) continue
            val hits = initials[key.first()]?.asSequence()?.filter {
                it.id != key && it.id.startsWith(key)
            }?.take(40)?.toList().orEmpty()
            if (match == null && hits.isEmpty()) continue
            val items = (listOfNotNull(match) + hits).map { it.choice() }
            val auto = typed && match?.mode == Mode.INSTANT && hits.isEmpty()
            return Proposal(at, items, if (auto) items.first() else null)
        }
        return null
    }

    private fun Phrase.choice() = Choice(key, body, body, id)
}
