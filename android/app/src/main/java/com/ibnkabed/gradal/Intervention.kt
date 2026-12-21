package com.ibnkabed.gradal

// Whom to help and how: a skill re-taught to the whole class or followed up one by one, and which students need the teacher
// first. Fixed code, no AI: the twin of ios/Gradal/Exam/InterventionRules.swift, on the same numbers.

/** Every limit and weight, in one place. Each signal has a cap, so none decides the order alone; the caps add up to 100. */
object InterventionConfig {
    // a class weakness
    const val CLASS_SHARE = 40              // percent of the students, unless the teacher picks another
    val CLASS_SHARES = listOf(30, 40, 50, 60)
    const val CLASS_MIN_STUDENTS = 3        // fewer weak students than this are never "the class"

    // the order of the students
    const val WINDOW = 5                    // the class's latest tests looked at (a weak skill is followed further back)
    const val MIN_TESTS = 2                 // tests of the class, and papers of the student, needed to rank
    const val COVERAGE = 50                 // percent of the class scanned before a test can count as missed

    const val RUN_MIN = 2                   // the same skill weak in this many tests in a row
    const val RUN_POINTS = 10.0; const val RUN_CAP = 35.0          // for each test in a row
    const val FALL_MIN = 10.0; const val FALL_PAPERS = 3
    const val FALL_POINTS = 0.8; const val FALL_CAP = 20.0         // for each percent the trend line falls
    const val LOW_POINTS = 0.5; const val LOW_CAP = 20.0           // for each percent the average is below the pass mark
    const val MISSED_POINTS = 5.0; const val MISSED_CAP = 15.0     // for each test missed
    const val SWING_MIN = 10.0; const val SWING_PAPERS = 4
    const val SWING_POINTS = 0.5; const val SWING_CAP = 10.0       // for each percent away from his own trend line, on average
}

/** One test of a class, oldest first in a list: its questions, the class's papers and each paper's percent by student. */
data class ClassTest(val items: List<SkillItem>, val papers: List<SkillPaper>, val percents: Map<String, Int>)

/** Reasons: the strongest first. */
data class PriorityStudent(val id: String, val name: String, val score: Double, val average: Int, val reasons: List<String>)

/** A student with too little data to rank, and why. */
data class UnrankedStudent(val id: String, val name: String, val why: String)

/** `steady`: enough data and no signal. */
data class PriorityReport(val ranked: List<PriorityStudent>, val steady: List<GroupStudent>, val unranked: List<UnrankedStudent>, val tests: Int) {
    val enoughTests get() = tests >= InterventionConfig.MIN_TESTS
}

object InterventionRules {
    private val C = InterventionConfig

    /**
     * A weakness of the class: enough different students below the pass mark. Each student counts once in the skill, however
     * many of its questions he missed, so one student's repeated mistake is never the class's.
     */
    fun classWide(r: SkillResult, share: Int = InterventionConfig.CLASS_SHARE) =
        r.below.size >= InterventionConfig.CLASS_MIN_STUDENTS && r.below.size * 100 >= share * r.students.size

    fun report(roster: List<GroupStudent>, tests: List<ClassTest>): PriorityReport {
        val ranked = mutableListOf<PriorityStudent>(); val steady = mutableListOf<GroupStudent>(); val unranked = mutableListOf<UnrankedStudent>()
        val complete = tests.map { roster.isNotEmpty() && it.papers.size * 100 >= C.COVERAGE * roster.size }
        val start = maxOf(0, tests.size - C.WINDOW)
        for (s in roster) {
            val taken = tests.indices.filter { s.id in tests[it].percents }
            if (taken.size < C.MIN_TESTS || tests.size < C.MIN_TESTS) {
                val missed = complete.count { it }
                unranked += UnrankedStudent(s.id, s.name, when {
                    taken.isNotEmpty() -> "${papersWord(taken.size)} فقط"
                    missed > 0 -> "لا ورقة له في ${testsWord(missed)}"
                    else -> "لم تُمسح له ورقة بعد"
                })
                continue
            }
            val signals = mutableListOf<Pair<Double, String>>()

            longestRun(s.id, tests)?.let { (skill, count) -> signals += minOf(C.RUN_CAP, count * C.RUN_POINTS) to "ضعيف في «$skill» في ${inARow(count)}" }

            val recent = taken.filter { it >= start }.mapNotNull { tests[it].percents[s.id] }
            val (fall, swing) = trend(recent)
            if (recent.size >= C.FALL_PAPERS && fall >= C.FALL_MIN && recent.last() < recent.first())
                signals += minOf(C.FALL_CAP, fall * C.FALL_POINTS) to "درجاته تنخفض: من ${recent.first()}٪ إلى ${recent.last()}٪ في آخر ${papersWord(recent.size)} له"
            val average = if (recent.isEmpty()) 100 else Math.round(recent.average()).toInt()
            if (recent.size >= C.MIN_TESTS && average < SkillRules.PASS_PERCENT)
                signals += minOf(C.LOW_CAP, (SkillRules.PASS_PERCENT - average) * C.LOW_POINTS) to "متوسطه $average٪ في آخر ${papersWord(recent.size)} له"
            // tests held before his first paper are not his: he may have joined later
            val missed = tests.indices.count { it >= start && it > taken.first() && complete[it] && s.id !in tests[it].percents }
            if (missed > 0) signals += minOf(C.MISSED_CAP, missed * C.MISSED_POINTS) to "لم يُسلّم ${testsWord(missed, true)} من آخر ${testsWord(tests.size - start)}"
            if (recent.size >= C.SWING_PAPERS && swing >= C.SWING_MIN)
                signals += minOf(C.SWING_CAP, swing * C.SWING_POINTS) to "درجاته متذبذبة: بين ${recent.min()}٪ و${recent.max()}٪ في آخر ${papersWord(recent.size)} له"

            if (signals.isEmpty()) steady += s
            else ranked += PriorityStudent(s.id, s.name, signals.sumOf { it.first }, average, signals.sortedByDescending { it.first }.map { it.second })
        }
        return PriorityReport(ranked.sortedWith(compareByDescending<PriorityStudent> { it.score }.thenBy { it.average }), steady, unranked, tests.size)
    }

    /**
     * The skill he has been weak in for the most tests in a row, up to the last test that asked it; null when there is none, or
     * when it all rests on too few questions.
     */
    fun longestRun(id: String, tests: List<ClassTest>): Pair<String, Int>? {
        class Run(var skill: String, var count: Int = 0, var questions: Int = 0)
        val runs = LinkedHashMap<String, Run>()
        for (test in tests) {
            val paper = test.papers.firstOrNull { it.id == id } ?: continue
            for (r in SkillRules.results(test.items, listOf(paper))) {
                val run = runs.getOrPut(SkillRules.key(r.skill)) { Run(r.skill) }
                run.skill = r.skill
                if (r.below.isEmpty()) { run.count = 0; run.questions = 0 } else { run.count++; run.questions += r.questions }
            }
        }
        return runs.values.filter { it.count >= C.RUN_MIN && it.questions >= SkillRules.ENOUGH_QUESTIONS }.maxByOrNull { it.count }?.let { it.skill to it.count }
    }

    /**
     * The straight line through the percents: how far it falls from the first paper to the last, and how far the percents lie
     * from it on average (so a steady fall is not also called unsteady).
     */
    fun trend(percents: List<Int>): Pair<Double, Double> {
        if (percents.size < 2) return 0.0 to 0.0
        val middle = (percents.size - 1) / 2.0; val mean = percents.average()
        val slope = percents.withIndex().sumOf { (i, p) -> (i - middle) * (p - mean) } / percents.indices.sumOf { (it - middle) * (it - middle) }
        return -slope * (percents.size - 1) to percents.withIndex().sumOf { (i, p) -> Math.abs(p - mean - slope * (i - middle)) } / percents.size
    }

    // counted words after «في» or «من», or as an object («لم يُسلّم اختبارًا واحدًا»)
    fun testsWord(n: Int, isObject: Boolean = false) = when {
        n == 1 -> if (isObject) "اختبارًا واحدًا" else "اختبار واحد"
        n == 2 -> "اختبارين"
        n <= 10 -> "$n اختبارات"
        else -> "$n اختبارًا"
    }
    fun inARow(n: Int) = when { n == 2 -> "اختبارين متتاليين"; n <= 10 -> "$n اختبارات متتالية"; else -> "$n اختبارًا متتاليًا" }
    fun papersWord(n: Int) = when (n) { 1 -> "ورقة واحدة"; 2 -> "ورقتين"; else -> "$n أوراق" }
}
