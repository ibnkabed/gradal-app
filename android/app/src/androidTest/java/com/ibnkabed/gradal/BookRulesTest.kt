package com.ibnkabed.gradal

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** The rules of reading a book, on the same cases as ios/OMRCheck/main.swift, and what the store keeps safe. */
@RunWith(AndroidJUnit4::class)
class BookRulesTest {
    @Test fun pages() {
        // one full page among many empty ones once made a whole range count as readable
        val pages = List(28) { if (it == 25) "نص ".repeat(700) else "$it" }
        assertEquals((0 until 28).filter { it != 25 }, BookRules.unreadPages(pages))
        assertEquals(emptyList<Int>(), BookRules.unreadPages(List(2) { "نص ".repeat(100) }))
        assertEquals("20–22، 25، 27–28", BookRules.pageList(listOf(20, 21, 22, 25, 27, 28)))
        assertEquals(listOf("أ", "", "ج"), ExamMaker.splitPages("[[page]]\nأ\n[[page]]\n[[page]]\nج", 3))
        assertNull(ExamMaker.splitPages("بلا علامات", 2))
    }

    private fun request(language: String) = PaperRequest("اختبار", "العلوم", "السادس", language, emptyList(), "b", 1, 9, 5, 0, "")

    @Test fun excerpts() {
        val text = (0 until 4000).joinToString(" ") { "كلمة$it" }
        for ((language, cut) in listOf("ar" to "مقتطفات", "en" to "excerpts")) {
            val writing = listOf("system" to "s", "user" to ExamMaker.userPrompt(request(language), text, mapOf(Kind.MCQ to 5), emptyList()))
            for (messages in listOf(writing, ExamMaker.reviewMessages(request(language), text, emptyList()))) {
                assertEquals(text.length, ExamMaker.textLength(messages))
                val short = ExamMaker.shorten(messages, 6000, Random(1)).last().second
                assertTrue(short.length < 7000 && cut in short && "كلمة3" in short.takeLast(1500))
                assertEquals(messages, ExamMaker.shorten(messages, 100_000))
            }
        }
        val other = listOf("user" to "بلا نص")
        assertEquals(0, ExamMaker.textLength(other)); assertEquals(other, ExamMaker.shorten(other, 2))
    }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun store(name: String, json: String? = null, fresh: Boolean = true): Store {
        val dir = File(ctx.cacheDir, name)
        if (fresh) dir.deleteRecursively()
        if (json != null) { dir.mkdirs(); File(dir, "store.json").writeText(json) }
        return Store(ctx, dir)
    }
    private fun kept(name: String) = File(ctx.cacheDir, name).listFiles { f -> f.name.startsWith("store-damaged") }!!

    @Test fun aDamagedFileIsKept() {
        val s = store("damaged", "{\"books\": [ broken")
        assertNotNull(s.notice); assertTrue(s.books.isEmpty())
        s.updateSettings(s.settings)
        assertTrue("broken" in kept("damaged").single().readText())
        assertNull(store("damaged", fresh = false).notice)
        val book = Book("b", "n", 40, 1, "")
        val part = store("part", JSONObject().put("books", JSONArray().put(book.json()).put(JSONObject())).toString())
        assertNotNull(part.notice); assertEquals(listOf(book), part.books)
        val again = store("part", fresh = false)
        assertNull("told once", again.notice); assertEquals(1, kept("part").size); assertEquals(1, again.books.size)
        assertNull(store("new").notice)
    }

    @Test fun aPaperKeepsItsNote() {
        val paper = Paper("p", "", request("ar"), emptyList(), listOf("gemini"), note = "صفحات 4")
        assertEquals(paper, Paper.from(paper.json()))
        assertNull(Paper.from(paper.copy(note = null).json()).note)
    }
}
