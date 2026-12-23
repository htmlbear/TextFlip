package com.htmlbear.textflip

import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

class CoreTest {
    private val sample = listOf(
        Phrase("пп", "Первый", mode = Mode.INSTANT), Phrase("ппрайс", "Прайс"),
        Phrase("ппочта", "Адрес", favorite = true), Phrase("пповт", "Повтор", uses = 40),
        Phrase("руч", "Вручную", mode = Mode.TAP), Phrase("ппнет", "Отключена", enabled = false)
    )
    private val index = PhraseIndex(sample)
    private fun suggest(text: String, typed: Boolean = true, opt: Options = Options()) =
        index.suggest(text, text.length, opt, typed)
    private fun read(s: String) = Backups.read(s.byteInputStream())

    @Test fun prefixes() {
        assertNull(suggest("п"))
        val items = suggest("ПП")!!
        assertEquals(listOf("пп", "ппочта", "пповт", "ппрайс"), items.items.map { it.title })
        assertNull(items.automatic)
        assertEquals("Прайс", suggest("Здравствуйте, ппр")!!.items.single().value)
        assertEquals("Первый", suggest("пп ")!!.automatic!!.value)
        assertEquals("Адрес", suggest("..")!!.items.single().value)
        assertEquals("Повтор", suggest("..втор")!!.items.single().value)
    }

    @Test fun boundaries() {
        for (text in listOf("супп", "foo@пп", "a/пп", "ппнет", "руч ", "пп  ")) assertNull(suggest(text))
        assertNull(suggest("пп ", false))
        assertNull(suggest("пп ", opt = Options(space = false)))
        assertNull(index.suggest("ппрайс", 2, Options(), true))
        assertEquals(1, suggest("«ппр")!!.from)
        val one = PhraseIndex(sample.take(1))
        assertNotNull(one.suggest("пп", 2, Options(), true)?.automatic)
        assertNull(one.suggest("пп", 2, Options(), false)?.automatic)
    }

    @Test fun calculations() {
        mapOf("1+1" to "2", "0,1+0.2" to "0,3", "12500-10%" to "11250", "4500+9%" to "4905",
            "1200х5+600" to "6600", "(1500+2500)×0,9" to "3600", "-2*-3" to "6",
            "100*10%" to "10", "20÷4" to "5", "1/3" to "0,333333", "2 + 3 * 4" to "14",
            "100+10%+10%" to "121").forEach { (x, y) -> assertEquals(x, y, Calculator.evaluate(x)) }
        assertEquals("10\u00a0000", Calculator.evaluate("100*100", 2, true))
        for (s in listOf("1/0", "1", "3+", "(1+2", "1.2.3+1", "abc", "(".repeat(80) + "1+2", "1+@2", "1 2+3")) {
            assertNull(s, Calculator.evaluate(s))
        }
    }

    @Test fun commands() {
        val x = suggest("Итог 1+1 ==")!!
        assertEquals(5, x.from)
        assertEquals("1+1=2", x.automatic?.value)
        assertTrue(x.delayMs > 0)
        assertEquals("2", suggest("1+1===")!!.automatic?.value)
        assertNull(suggest("1+1===="))
        assertNull(suggest("1+1==", false))
        assertNull(suggest("1+1==", opt = Options(calc = false)))
        assertNull(suggest("1+1", opt = Options(preview = false)))
        assertNull(suggest("1+1")!!.automatic)
    }

    @Test fun editing() {
        val original = Editor("🙂 ппр, далее", 6)
        assertEquals(Editor("🙂 А\nБ, далее", 6), original.replace(3, "А\nБ", -1))
        assertNull(original.replace(3, "Слишком длинная фраза", 10))
        assertNull(original.replace(-1, "X", -1))
        assertNull(original.replace(10, "X", -1))
        for (type in listOf(0x81, 0x91, 0xE1, 0x12, 0x80081)) assertTrue(passwordType(type))
        assertFalse(passwordType(0x20001))
    }

    @Test fun backupRoundTrip() {
        val p = Phrase("ф", " Привет, \"это\"\r\n\n🙂\n ", "метка,1", Mode.TAP, true, false, 17)
        val csv = "\uFEFFshortcut,phrase,extra\n" + Backups.csv(listOf(p))
        assertEquals(Phrase(p.key, p.body, p.extra), read(csv).rows.single())
        assertEquals(sample + p, read(Backups.json(sample + p)).rows)
        assertEquals("две колонки", read("ш,две колонки").rows.single().body)
    }

    @Test fun brokenFilesFailClosed() {
        listOf("", "п,\"сломано", "п,", "п,1\nП,2", "п,1,2,3", "п,\"test\"tail", "{}", "x").forEach {
            assertTrue(runCatching { read(it) }.isFailure)
        }
        assertTrue(runCatching { Backups.read(byteArrayOf(0xFF.toByte()).inputStream()) }.isFailure)
    }

    @Test fun conflicts() {
        val b = read("ппочта,Новый текст,\nнов,Новое,")
        assertEquals(sample.size + 1, b.merge(sample, ImportMode.ADD).size)
        assertEquals("Адрес", b.merge(sample, ImportMode.ADD)[2].body)
        assertEquals(sample[2].copy(body = "Новый текст"), b.merge(sample, ImportMode.UPDATE)[2])
        assertEquals(b.rows, b.merge(sample, ImportMode.REPLACE))
    }

    // Optional local fixture. No personal data in source control or failure messages.
    @Test fun privateCsvRoundTrip() {
        val path = System.getenv("TEXTFLIP_CSV")
        assumeTrue(!path.isNullOrEmpty())
        val rows = File(path!!).inputStream().use(Backups::read).rows
        assertTrue(rows == read(Backups.csv(rows)).rows)
        assertTrue(rows == read(Backups.json(rows)).rows)
        assertTrue(rows == read(Backups.csv(rows)).merge(rows, ImportMode.ADD))
        println("CSV records=" + rows.size + ", multiline=" + rows.count { '\n' in it.body })
    }
}
