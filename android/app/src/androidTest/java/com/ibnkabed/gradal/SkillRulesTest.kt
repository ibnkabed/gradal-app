package com.ibnkabed.gradal

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** The skills', mistakes' and next lesson's rules, on the same cases as ios/OMRCheck/main.swift (`--exam-selftest`, 7-11). */
@RunWith(AndroidJUnit4::class)
class SkillRulesTest {
    private val base = """{"type":"mcq","text":"ما عاصمة المملكة العربية السعودية؟","options":["الرياض","جدة","مكة المكرمة","الدمام"],"answer":0"""
    private fun cleaned(json: String) = ExamMaker.clean(JSONObject(json))

    @Test fun skillAndReasonsAreOptional() {
        val full = cleaned("$base,\"skill\":\"  معرفة   العواصم \",\"why\":[\"\",\"خلطها بأكبر ميناء\",\"خلطها بالمدينة المقدسة\",\"خلطها بمدينة النفط\"]}")!!
        assertEquals("معرفة العواصم", full.skill)
        assertEquals(listOf("", "خلطها بأكبر ميناء", "خلطها بالمدينة المقدسة", "خلطها بمدينة النفط"), full.reasons)
        assertEquals(listOf("", "أ1", "ب1", "ج1"), cleaned("$base,\"why\":[\"أ1\",\"ب1\",\"ج1\"]}")!!.reasons)
        for (broken in listOf("}", ",\"skill\":5,\"why\":\"x\"}", ",\"skill\":null,\"why\":[1,2]}", ",\"skill\":\"${"م".repeat(61)}\",\"why\":[\"\",\"\",\"\",\"\"]}")) {
            val q = cleaned(base + broken)
            assertNotNull(broken, q)
            assertEquals("", q!!.skill); assertEquals(emptyList<String>(), q.reasons)
        }
        assertEquals("الفلك", cleaned("""{"type":"tf","text":"الشمس نجم من النجوم","answer":true,"skill":"الفلك"}""")!!.skill)
        assertEquals(full, Question.from(JSONObject(full.json().toString())))
        val old = Question.from(JSONObject("""{"id":"1","kind":"mcq","text":"س","options":["a","b","c","d"],"answer":2}"""))
        assertTrue(old.answer == 2 && old.skill == "" && old.reasons.isEmpty())
        assertTrue(Quiz.from(JSONObject("""{"id":"1","key":["A","B"]}""")).skills.isEmpty())
    }

    @Test fun reasonsMoveWithTheirOptions() {
        for (seed in 1..40) {
            val qs = (0 until 9).map { i -> Question(kind = Kind.MCQ, text = "سؤال $i", options = listOf("a", "b", "c", "d"), answer = i % 4, skill = "s",
                reasons = listOf("a", "b", "c", "d").mapIndexed { k, o -> if (k == i % 4) "" else "why $o" }) }
            for (q in ExamMaker.balance(qs, Random(seed))) for (k in 0..3) assertEquals(if (k == q.answer) "" else "why " + q.options[k], q.reasons[k])
        }
    }

    @Test fun callsAndCutReplies() {
        assertEquals(mapOf(Kind.MCQ to 12, Kind.TF to 0), ExamMaker.batch(mapOf(Kind.MCQ to 40, Kind.TF to 20)))
        assertEquals(mapOf(Kind.MCQ to 4, Kind.TF to 8), ExamMaker.batch(mapOf(Kind.MCQ to 4, Kind.TF to 20)))
        assertEquals(mapOf(Kind.MCQ to 0, Kind.TF to 0), ExamMaker.batch(mapOf(Kind.MCQ to 0, Kind.TF to -1)))
        assertEquals(7, ExamMaker.calls(60)); assertEquals(3, ExamMaker.calls(5))
        val cut = """{"questions":[{"type":"tf","text":"نص فيه } و \" قوس","answer":true},{"type":"tf","text":"عبارة ثانية كاملة","answer":false},{"type":"mcq","text":"مقطو"""
        assertEquals(2, ExamMaker.questionList(cut).size); assertTrue(ExamMaker.questionList("junk").isEmpty())
    }

    private val items = listOf(
        SkillItem("جمع الكسور", "A", listOf("", "جمع المقامات", "ضرب", "")), SkillItem("جَمْع الكسور", "B", listOf("جمع المقامات", "", "ضرب", "")),
        SkillItem("جمع الكسور.", "C", listOf("جَمع المقامات", "ضرب", "", "")), SkillItem("المقارنة", "AD", listOf("", "", "عكس", "لا يُحسب")),
        SkillItem("المقارنة", ""), SkillItem("", "A"))
    private val papers = listOf(
        SkillPaper("1", "طالب أول", listOf("B", "A", "C", "D", "A", "A")), SkillPaper("2", "طالب ثان", listOf("A", "B", "", "C", "", "A")),
        SkillPaper("3", "طالب ثالث", listOf("A", "B", "C", "C")), SkillPaper("4", "طالب رابع", listOf("C", "C", "BC", "", "", "")))

    @Test fun skillsAndGroups() {
        val (compare, add) = SkillRules.results(items, papers).also { assertEquals(listOf("المقارنة", "جمع الكسور"), it.map { r -> r.skill }) }
        assertTrue(compare.percent == 25 && compare.questions == 1 && compare.early && compare.blank == 1)
        assertTrue(add.percent == 50 && add.questions == 3 && !add.early && add.blank == 1)
        assertEquals(listOf("4", "1", "2", "3"), add.students.map { it.id }); assertEquals(listOf("4", "1"), add.below.map { it.id })
        assertTrue(SkillRules.results(items, emptyList()).isEmpty())
        val groups = SkillRules.groups(items, papers)
        assertEquals(listOf("", "", "جمع المقامات", "ضرب"), groups.map { it.mistake })
        assertEquals(listOf("2", "3", "4"), groups[0].students.map { it.id })
        assertTrue(groups[2].students.map { it.id } == listOf("1") && groups[2].questions == 2 && groups[2].skill == "جمع الكسور")
        assertEquals(listOf("4"), groups[3].students.map { it.id })
        assertNull(SkillRules.reason(items[3], "D")); assertEquals("عكس", SkillRules.reason(items[3], "C"))
    }

    @Test fun ranges() {
        val ranges = listOf(QuizSection("ب", 6, 30), QuizSection(" أ ", 1, 5), QuizSection("", 1, 9))
        assertNull(SkillRules.problem(ranges, 10))
        assertEquals(listOf(QuizSection("أ", 1, 5), QuizSection("ب", 6, 10)), SkillRules.cleaned(ranges, 10))
        assertNotNull(SkillRules.problem(listOf(QuizSection("أ", 1, 5), QuizSection("ب", 5, 7)), 10))
        assertNotNull(SkillRules.problem(listOf(QuizSection("أ", 6, 5)), 10))
        val ready = Quiz.make(1, "س", "", emptyList(), "ar", listOf("A", "", "B"), emptyList(), QuizHeader()).copy(skills = listOf(QuizSection("أ", 1, 2)))
        assertEquals(listOf("أ", "أ", ""), SkillRules.items(ready, null).map { it.skill })
        assertEquals(ready.skills, Quiz.from(JSONObject(ready.json().toString())).skills)
    }

    @Test fun lesson() {
        assertEquals("المادة: الرياضيات. الصف: السادس. عدد طلاب المجموعة: 7.\nالمهارة: جمع الكسور\nالخطأ المتكرر: جمع المقامات",
            LessonRules.messages("جمع الكسور", "جمع المقامات", 7, "السادس", "الرياضيات", "ar")[1].second)
        fun quiz(r: IntRange) = r.joinToString(",") { """{"text":"سؤال المتابعة $it","options":["1","2","3","4"],"answer":1}""" }
        var d = LessonRules.add("""{"activity":["1. **ابدأ**","2. طبّق"],"exercises":[{"text":"تمرين","answer":0},{"text":"تمرين ثان","answer":"ب"}],"quiz":[${quiz(0..2)}]}""", LessonDraft())
        assertTrue(!d.complete && d.activity == "1. ابدأ\n2. طبّق" && d.exercises.first().answer == "0" && d.quiz.size == 3)
        d = LessonRules.add("""{"activity":"غيره","quiz":[${quiz(2..8)}]}""", d)
        assertTrue(d.complete && d.activity.startsWith("1. ابدأ"))
        assertEquals(LessonDraft(), LessonRules.add("junk", LessonDraft()))
        val l = Lesson("q", "", "m:x", "", "جمع الكسور", "جمع المقامات", 7, d.activity, d.exercises, d.quiz)
        val pupils = LessonRules.text(l, "ar", false); val teacher = LessonRules.text(l, "ar", true)
        assertTrue(listOf("✔", "الإجابة", "جمع المقامات", "ابدأ").none { it in pupils })
        assertTrue(listOf("✔", "الإجابة: ب", "جمع المقامات", "ابدأ").all { it in teacher })
    }
}
