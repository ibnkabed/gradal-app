package com.ibnkabed.gradal

import org.json.JSONArray

// «المهارات التي تحتاج إلى تعزيز» and «الحصة القادمة»: the twin of ios/Gradal/Exam/SkillRules.swift, LessonRules.swift and LessonMaker.swift.

/** What one question of a test says about skills: its skill ("" = none), its key, and why each option misleads (may be empty). */
data class SkillItem(val skill: String, val key: String, val reasons: List<String> = emptyList())

/** One counted paper: a student who handed nothing in has none, so he is left out rather than counted as zero. */
data class SkillPaper(val id: String, val name: String, val answers: List<String>)

data class StudentSkill(val id: String, val name: String, val right: Int, val questions: Int, val blank: Int) {
    val percent get() = SkillRules.percent(right, questions)
}

/** One skill over the papers, students weakest first. A blank earns nothing, like in the grade, and is also counted apart. */
data class SkillResult(val skill: String, val questions: Int, val students: List<StudentSkill>) {
    val blank get() = students.sumOf { it.blank }
    val percent get() = SkillRules.percent(students.sumOf { it.right }, questions * students.size)
    /** Too few questions to judge the skill by. */
    val early get() = questions < SkillRules.ENOUGH_QUESTIONS
    val below get() = students.filter { it.percent < SkillRules.PASS_PERCENT }
}

data class GroupStudent(val id: String, val name: String)

/** Students to work with next lesson: weak in a skill ("s:<skill>"), or repeating one mistake ("m:<mistake>"). */
data class NextGroup(val id: String, val skill: String, val mistake: String, val questions: Int, val students: List<GroupStudent>,
    /** A skill to teach again to the whole class (InterventionRules.classWide). */
    val classWide: Boolean = false) {
    val early get() = mistake.isEmpty() && questions < SkillRules.ENOUGH_QUESTIONS
}

object SkillRules {
    const val PASS_PERCENT = 60
    const val ENOUGH_QUESTIONS = 3
    const val MAX_SKILL = 60
    const val MAX_REASON = 140
    private val marks = Regex("[\\p{M}\\u0640]")
    private val letters = mapOf('أ' to 'ا', 'إ' to 'ا', 'آ' to 'ا', 'ٱ' to 'ا', 'ة' to 'ه', 'ى' to 'ي')

    fun percent(right: Int, of: Int) = if (of > 0) Math.round(right.toDouble() / of * 100).toInt() else 0

    /** The same skill or mistake however it is spelled: no diacritics, أ/إ/آ as ا, ة as ه, ى as ي, no punctuation. */
    fun key(s: String) = ExamMaker.norm(s.replace(marks, "").map { letters[it] ?: it }.joinToString(""))

    /** `text` in the spelling already used among `known`, else as it is. */
    fun canonical(text: String, known: List<String>): String { val k = key(text); return known.firstOrNull { key(it) == k } ?: text }

    /** Every different text once, in the order met; blanks left out. */
    fun distinct(texts: List<String>): List<String> { val seen = HashSet<String>(); return texts.filter { val k = key(it); k.isNotEmpty() && seen.add(k) } }

    /** The questions of a test: from its paper when it was written in Gradal, else from the teacher's ranges. */
    fun items(quiz: Quiz, paper: Paper?): List<SkillItem> = (0 until maxOf(quiz.questionCount, 0)).map { i ->
        val accepted = quiz.key.getOrElse(i) { "" }
        if (paper != null) paper.questions.getOrNull(i).let { SkillItem(it?.skill ?: "", accepted, it?.reasons ?: emptyList()) }
        else SkillItem(quiz.skills.firstOrNull { i + 1 in it.from..it.to }?.name ?: "", accepted)
    }

    /** The ranges as they are saved (trimmed, unnamed ones dropped, cut to the test's length), in order. */
    fun cleaned(ranges: List<QuizSection>, count: Int): List<QuizSection> =
        ranges.map { QuizSection(ExamMaker.squash(it.name).take(MAX_SKILL), maxOf(1, it.from), minOf(count, it.to)) }
            .filter { it.name.isNotEmpty() && it.from <= it.to }.sortedBy { it.from }

    /** What is wrong with the teacher's ranges, or null. */
    fun problem(ranges: List<QuizSection>, count: Int): String? {
        ranges.firstOrNull { it.name.isNotBlank() && it.from > it.to }?.let { return "المهارة «${it.name}»: السؤال الأول قبل الأخير" }
        return cleaned(ranges, count).zipWithNext().firstOrNull { (a, b) -> b.from <= a.to }?.let { (a, b) -> "السؤال ${b.from} في مهارتين: «${a.name}» و«${b.name}»" }
    }

    /** Each skill over the papers, weakest first. Questions with no skill or not counted are left out. */
    fun results(items: List<SkillItem>, papers: List<SkillPaper>): List<SkillResult> {
        if (papers.isEmpty()) return emptyList()
        return distinct(items.filter { it.key.isNotEmpty() }.map { it.skill }).map { name ->
            val k = key(name)
            val asked = items.indices.filter { items[it].key.isNotEmpty() && key(items[it].skill) == k }
            SkillResult(name, asked.size, papers.map { p ->
                val answers = asked.map { p.answers.getOrElse(it) { "" } }
                StudentSkill(p.id, p.name, asked.zip(answers).count { (i, a) -> Grading.isCorrect(a, items[i].key) }, asked.size, answers.count { it.isEmpty() })
            }.sortedBy { it.percent })
        }.sortedBy { it.percent }
    }

    /**
     * The groups of the next lesson: one for each skill with students below 60%, weakest skill first, then one for each
     * mistake that the same students made in two questions or more, largest group first.
     */
    fun groups(items: List<SkillItem>, papers: List<SkillPaper>, share: Int = InterventionConfig.CLASS_SHARE): List<NextGroup> {
        val bySkill = results(items, papers).filter { it.below.isNotEmpty() }.map { r ->
            NextGroup("s:" + key(r.skill), r.skill, "", r.questions, r.below.map { GroupStudent(it.id, it.name) }, InterventionRules.classWide(r, share))
        }
        val made = HashMap<String, HashMap<String, MutableSet<Int>>>()      // mistake -> paper -> the questions it was made in
        for (p in papers) items.forEachIndexed { i, item ->
            reason(item, p.answers.getOrElse(i) { "" })?.let { made.getOrPut(key(it)) { HashMap() }.getOrPut(p.id) { mutableSetOf() } += i }
        }
        val byMistake = distinct(items.flatMap { it.reasons }).mapNotNull { text ->
            val k = key(text)
            val repeated = (made[k] ?: emptyMap<String, Set<Int>>()).filter { it.value.size >= 2 }
            if (repeated.isEmpty()) return@mapNotNull null
            val questions = repeated.values.flatten().toSortedSet()
            val skills = questions.map { items[it].skill }.filter { it.isNotEmpty() }
            val skill = distinct(skills).maxByOrNull { s -> skills.count { key(it) == key(s) } } ?: ""
            NextGroup("m:$k", skill, text, questions.size, papers.filter { it.id in repeated }.map { GroupStudent(it.id, it.name) })
        }
        return bySkill + byMistake.sortedByDescending { it.students.size }
    }

    /** Why the student's one wrong letter misleads, when the paper says so. */
    fun reason(item: SkillItem, answer: String): String? {
        if (item.key.isEmpty() || answer.length != 1 || item.key.contains(answer)) return null
        return item.reasons.getOrNull(Grading.letters.indexOf(answer))?.takeIf { key(it).isNotEmpty() }
    }
}

/** The parts of a reply that passed the checks so far; a second reply fills what the first missed. */
data class LessonDraft(val activity: String = "", val exercises: List<LessonExercise> = emptyList(), val quiz: List<Question> = emptyList()) {
    val complete get() = activity.isNotEmpty() && exercises.size == LessonRules.EXERCISES && quiz.size == LessonRules.QUIZ_QUESTIONS
}

/** What is asked for one group and what is kept of the reply. Only the skill, the mistake, the group's size, the grade and the subject are sent. */
object LessonRules {
    const val MINUTES = 10
    const val EXERCISES = 2
    const val QUIZ_QUESTIONS = 5

    fun messages(skill: String, mistake: String, size: Int, grade: String, subject: String, language: String): List<Pair<String, String>> {
        val shape = "{\"activity\":\"...\",\"exercises\":[{\"text\":\"...\",\"answer\":\"...\"},{\"text\":\"...\",\"answer\":\"...\"}]," +
            "\"quiz\":[{\"type\":\"mcq\",\"text\":\"...\",\"options\":[\"...\",\"...\",\"...\",\"...\"],\"answer\":0}]}"
        fun or(s: String) = s.ifEmpty { "-" }
        if (language == "ar") {
            val system = "أنت معلم سعودي خبير تجهّز جزءًا قصيرًا من الحصة القادمة لمجموعة طلاب تحتاج إلى تعزيز مهارة واحدة، " +
                "بالعربية الفصحى السليمة وبما يناسب الصف والمادة. اكتب: " +
                "نشاطًا واحدًا مدته $MINUTES دقائق بخطوات قصيرة مرقّمة كل خطوة في سطر، بأدوات الصف المعتادة، ويعالج الخطأ إن ذُكر؛ " +
                "وتمرينين متدرجين مع إجابة كل منهما؛ " +
                "واختبار متابعة من $QUIZ_QUESTIONS أسئلة اختيار من متعدد مختلفة، لكل سؤال أربعة بدائل مختلفة وقصيرة واحد منها فقط صحيح، " +
                "ولا «جميع ما سبق» ولا «لا شيء مما سبق». تحقّق من صحة كل إجابة قبل كتابتها. " +
                "أعد JSON فقط بهذا الشكل: $shape حيث answer في quiz رقم البديل الصحيح من 0 إلى 3."
            var user = "المادة: ${or(subject)}. الصف: ${or(grade)}. عدد طلاب المجموعة: $size.\nالمهارة: ${or(skill)}"
            if (mistake.isNotEmpty()) user += "\nالخطأ المتكرر: $mistake"
            return listOf("system" to system, "user" to user)
        }
        val system = "You are an experienced school teacher preparing a short part of the next lesson for a group of students who need " +
            "to strengthen one skill, in clear correct English that suits the grade and the subject. Write: " +
            "one $MINUTES-minute activity in short numbered steps, one step per line, with ordinary classroom tools, treating the mistake if one is given; " +
            "two graded exercises, each with its answer; " +
            "and a follow-up quiz of $QUIZ_QUESTIONS different multiple-choice questions, each with four different, short options and exactly one " +
            "correct, never 'all/none of the above'. Check every answer before you write it. " +
            "Return JSON only, shaped: $shape where answer in quiz is the index 0-3 of the correct option."
        var user = "Subject: ${or(subject)}. Grade: ${or(grade)}. Students in the group: $size.\nSkill: ${or(skill)}"
        if (mistake.isNotEmpty()) user += "\nRepeated mistake: $mistake"
        return listOf("system" to system, "user" to user)
    }

    /** The draft with what this reply adds: the activity and exercises when still missing, quiz questions up to five. */
    fun add(reply: String, draft: LessonDraft): LessonDraft {
        val d = ExamMaker.parseJSON(reply)
        val activity = draft.activity.ifEmpty { plain((d.opt("activity") as? JSONArray)?.let { a -> (0 until a.length()).joinToString("\n") { ExamMaker.pyString(a.opt(it)) } } ?: ExamMaker.pyString(d.opt("activity"))) }
        var exercises = draft.exercises
        if (exercises.size < EXERCISES) {
            val read = (d.optJSONArray("exercises")?.objects() ?: emptyList()).map { e -> LessonExercise(plain(ExamMaker.pyString(e.opt("text"))), plain(answerText(e.opt("answer")))) }.filter { it.text.isNotEmpty() }
            if (read.size >= exercises.size) exercises = read.take(EXERCISES)
        }
        val quiz = draft.quiz.toMutableList()
        val seen = quiz.map { ExamMaker.norm(it.text) }.toMutableSet()
        for (item in d.optJSONArray("quiz")?.objects() ?: emptyList()) {
            if (quiz.size >= QUIZ_QUESTIONS) break
            val q = ExamMaker.clean(item.put("type", "mcq")) ?: continue
            if (seen.add(ExamMaker.norm(q.text))) quiz += q.copy(reasons = emptyList())
        }
        return LessonDraft(activity, exercises, quiz)
    }

    /** An answer that is a number stays one: the answer 0 is an answer, not a missing one. */
    private fun answerText(v: Any?) = if (v is Number) v.toString() else ExamMaker.pyString(v)

    fun plain(s: String) = s.replace(Regex("(\\*\\*|__|`)"), "").replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim().take(2000)

    /** The title, on the students' paper too: so it names the skill, never the mistake. */
    fun title(lesson: Lesson, language: String): String {
        val name = if (language == "ar") "ورقة متابعة" else "Follow-up"
        return if (lesson.skill.isEmpty()) name else name + ": " + lesson.skill
    }

    /** The text to share: the students' copy without answers, or the teacher's with the activity and the answers. */
    fun text(lesson: Lesson, language: String, teacher: Boolean): String {
        val ar = language == "ar"
        val letters = if (ar) Grading.arabicLetters else Grading.letters
        val out = mutableListOf(title(lesson, language))
        if (teacher) {
            if (lesson.mistake.isNotEmpty()) out += (if (ar) "الخطأ المتكرر: " else "Repeated mistake: ") + lesson.mistake
            out += (if (ar) "نشاط $MINUTES دقائق\n" else "$MINUTES-minute activity\n") + lesson.activity
        }
        out += (if (ar) "التمارين\n" else "Exercises\n") + lesson.exercises.mapIndexed { i, e ->
            "${i + 1}. ${e.text}" + if (teacher && e.answer.isNotEmpty()) "\n" + (if (ar) "الإجابة: " else "Answer: ") + e.answer else ""
        }.joinToString("\n")
        out += (if (ar) "اختبار المتابعة\n" else "Follow-up quiz\n") + lesson.quiz.mapIndexed { i, q ->
            "${i + 1}. ${q.text}\n" + q.options.mapIndexed { k, o -> "${letters[minOf(k, 3)]}) $o" + if (teacher && k == q.answer) " ✔" else "" }.joinToString("\n")
        }.joinToString("\n")
        return out.joinToString("\n\n")
    }
}

/** Asks the teacher's linked provider for one group's activity, exercises and follow-up quiz. */
object LessonMaker {
    suspend fun make(group: NextGroup, quiz: Quiz, classId: String, ai: Ai): Lesson {
        val messages = LessonRules.messages(group.skill, group.mistake, group.students.size, quiz.header.grade, quiz.header.subject, quiz.language)
        var draft = LessonDraft()
        for (i in 0 until 3) { if (draft.complete) break; draft = LessonRules.add(ai.chat(messages, true, emptySet(), 0.7).first, draft) }
        if (!draft.complete) throw ExamError("لم يصل نشاط كامل. جرّب مرة أخرى أو مزوّدًا آخر.")
        return Lesson(quiz.id, classId, group.id, stamp(), group.skill, group.mistake, group.students.size, draft.activity, draft.exercises, ExamMaker.balance(draft.quiz))
    }
}
