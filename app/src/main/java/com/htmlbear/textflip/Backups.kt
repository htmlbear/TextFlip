package com.htmlbear.textflip

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

enum class ImportMode { ADD, UPDATE, REPLACE }

data class Backup(val rows: List<Phrase>, val json: Boolean) {
    fun merge(current: List<Phrase>, mode: ImportMode): List<Phrase> {
        if (mode == ImportMode.REPLACE) return rows
        val merged = current.associateByTo(linkedMapOf()) { it.id }
        rows.forEach { incoming ->
            val old = merged[incoming.id]
            if (old == null) merged[incoming.id] = incoming
            else if (mode == ImportMode.UPDATE) {
                merged[incoming.id] = if (json) incoming else old.copy(
                    key = incoming.key, body = incoming.body, extra = incoming.extra
                )
            }
        }
        return merged.values.toList()
    }
}

object Backups {
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_ROWS = 10000

    fun read(input: InputStream): Backup {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size() + n <= MAX_BYTES) { "Файл больше 8 МБ" }
            bytes.write(buffer, 0, n)
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString().removePrefix("\uFEFF")
        val json = text.trimStart().startsWith("{")
        val rows = if (json) readJson(text) else readCsv(text)
        require(rows.isNotEmpty()) { "В файле нет фраз" }
        validate(rows)
        return Backup(rows, json)
    }

    fun validate(rows: List<Phrase>) {
        require(rows.size <= MAX_ROWS) { "Максимум 10 000 фраз" }
        val keys = hashSetOf<String>()
        rows.forEachIndexed { index, p ->
            p.checked()
            require(keys.add(p.id)) { "Повтор сокращения в записи №" + (index + 1) }
        }
    }

    fun csv(rows: List<Phrase>) = rows.joinToString("\r\n", postfix = "\r\n") { p ->
        listOf(p.key, p.body, p.extra).joinToString(",") { value ->
            if (value.any { it in "\"\r\n," } || value.trim() != value) {
                "\"" + value.replace("\"", "\"\"") + "\""
            } else value
        }
    }

    // Records, not lines: embedded CR/LF and escaped double quotes are significant.
    private fun readCsv(s: String): List<Phrase> {
        val rows = ArrayList<Phrase>()
        var i = 0
        var first = true
        while (i < s.length) {
            if (s[i] == '\r' || s[i] == '\n') { i++; continue }
            val fields = mutableListOf<String>()
            while (true) {
                require(fields.size < 3) { "В CSV ожидается 2 или 3 столбца через запятую" }
                val field = StringBuilder()
                if (s.getOrNull(i) == '"') {
                    i++
                    while (true) {
                        require(i < s.length) { "Незакрытые кавычки в CSV" }
                        val c = s[i++]
                        if (c == '"') {
                            if (s.getOrNull(i) != '"') break
                            i++
                        }
                        field.append(c)
                    }
                } else {
                    while (i < s.length && s[i] !in ",\r\n") {
                        require(s[i] != '"') { "Кавычки внутри поля CSV нужно экранировать" }
                        field.append(s[i++])
                    }
                }
                fields.add(field.toString())
                if (i == s.length || s[i] == '\n' || s[i] == '\r') break
                require(s[i++] == ',') { "Проверьте разделители CSV" }
            }
            require(fields.size >= 2) { "Не найдены столбцы shortcut и phrase" }
            val header = first && fields[0].equals("shortcut", true) && fields[1].equals("phrase", true)
            first = false
            if (!header) {
                require(rows.size < MAX_ROWS) { "Слишком много записей" }
                rows.add(Phrase(fields[0], fields[1], fields.getOrNull(2).orEmpty()))
            }
        }
        return rows
    }

    fun json(rows: List<Phrase>): String {
        val array = JSONArray()
        rows.forEach { p ->
            array.put(JSONObject().put("key", p.key).put("body", p.body).put("extra", p.extra)
                .put("mode", p.mode.name).put("favorite", p.favorite)
                .put("enabled", p.enabled).put("uses", p.uses))
        }
        return JSONObject().put("textflip", 1).put("phrases", array).toString()
    }

    private fun readJson(text: String): List<Phrase> {
        // Bound nesting before passing external data to the platform JSON parser.
        var depth = 0
        var quoted = false
        var escaped = false
        var closed = false
        for (c in text) {
            require(!closed || c.isWhitespace()) { "Данные после конца JSON" }
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '[' || c == '{' -> require(++depth <= 4) { "Неверная вложенность JSON" }
                c == ']' || c == '}' -> closed = --depth == 0
            }
        }
        require(closed && !quoted) { "Неполный JSON" }
        val root = JSONObject(text)
        require(root.getInt("textflip") == 1) { "Неизвестный формат TextFlip" }
        val array = root.getJSONArray("phrases")
        require(array.length() <= MAX_ROWS) { "Слишком много записей" }
        return List(array.length()) { i ->
            val p = array.getJSONObject(i)
            Phrase(p.get("key") as String, p.get("body") as String, p.get("extra") as String,
                Mode.valueOf(p.getString("mode")), p.getBoolean("favorite"), p.getBoolean("enabled"),
                p.getInt("uses"))
        }
    }
}
