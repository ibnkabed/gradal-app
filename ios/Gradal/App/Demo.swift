import Foundation

/// Screenshot mode for the README (2026-11-02): `-demo <screen>` opens the app on sample classes, tests and
/// graded papers in a folder of its own, never the teacher's. Screens: quizzes, ways and pick (grading), new (a test from a book),
/// detail, reports, quizskills and papers (a test's four parts), paper (the self-grading paper), students, settings, about,
/// priority (a class over five tests), skills, next, lesson, draft (a test written in Gradal, with its skills and mistakes).
/// The CI job `screenshots.yml` launches each one in the simulator and saves the screen.
enum Demo {
    static let screen: String? = {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "-demo"), i + 1 < args.count else { return nil }
        return args[i + 1]
    }()

    /// The tab the screen lives in: 0 الاختبارات, 1 الطلاب, 2 الإعدادات.
    static var tab: Int {
        switch screen {
        case "students": return 1
        case "settings", "about": return 2
        default: return 0
        }
    }

    /// The test opened in the tests tab (its results), set by `seed`.
    static var openQuiz: String?
    static var group: NextGroup?

    static var part: QuizDetailView.Part {
        switch screen {
        case "reports": return .reports
        case "quizskills": return .skills
        case "papers": return .papers
        default: return .students
        }
    }

    static func route(_ id: String) -> QuizListView.Route {
        switch screen {
        case "skills": return .skills(id)
        case "next": return .nextLesson(id)
        case "lesson": return .lesson(id)
        case "draft", "note": return .draft(id)
        case "priority": return .priority(id)
        case "paper": return .print(id)
        default: return .quiz(id)
        }
    }

    static func folder() -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("GradalDemo", isDirectory: true)
        try? FileManager.default.removeItem(at: folder)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    /// Two classes, two tests with keys, and graded papers for the first test.
    @MainActor
    static func seed(_ store: Store) {
        let names1 = ["عبدالرحمن خالد العتيبي", "فيصل سعد القحطاني", "محمد عبدالله الشهري", "نواف فهد الدوسري",
                      "سلمان ناصر الغامدي", "يوسف أحمد الزهراني", "تركي سعود المطيري", "عمر حسن الحربي",
                      "زياد علي السبيعي", "مشاري ماجد العنزي"]
        let names2 = ["بدر صالح الشمري", "راكان عادل القرني", "حمد إبراهيم المالكي", "ريان طلال العمري",
                      "سعود منصور الرشيدي", "خالد وليد الجهني"]
        _ = try? store.pasteStudents(names1.joined(separator: "\n"), className: "٣/١")
        _ = try? store.pasteStudents(names2.joined(separator: "\n"), className: "٣/٢")
        let classIds = store.db.classes.map(\.id)
        if ["skills", "next", "lesson", "draft", "note", "ways", "pick", "quizskills", "papers", "paper"].contains(screen) { return seedSkills(store, classIds: classIds) }
        if screen == "priority" { return seedPriority(store, classId: classIds[0]) }
        if screen == "book" { store.addDemoBook(Book(id: "demo", name: "العلوم، الصف السادس", pages: 248, size: 300_000_000, addedAt: Stamp.now())) }
        let letters = ["A", "B", "C", "D"]
        let key = (0..<20).map { letters[($0 * 7 + 3) % 4] }
        guard let quiz = try? store.saveManualQuiz(id: nil, name: "اختبار الفترة الأولى", subject: "الرياضيات",
                                                   language: "ar", classIds: classIds, key: key) else { return }
        _ = try? store.saveManualQuiz(id: nil, name: "اختبار قصير: الكسور", subject: "الرياضيات",
                                      language: "ar", classIds: classIds,
                                      key: (0..<10).map { letters[($0 * 3 + 1) % 4] })
        // each student misses a different number of questions, so the results and the analysis vary
        for (n, student) in store.db.students.prefix(13).enumerated() {
            var answers = key
            for q in 0..<((n * 3) % 9) { answers[(q * 5 + n) % key.count] = letters[(letters.firstIndex(of: key[(q * 5 + n) % key.count])! + 1) % 4] }
            store.addDemoScan(quizId: quiz.id, studentId: student.id, answers: answers)
        }
        store.saveDraft(Paper(createdAt: Stamp.now(), request: PaperRequest(name: "اختبار الفترة الثانية", subject: "الرياضيات", grade: "",
            language: "ar", classIds: classIds, bookId: "", pageFrom: 1, pageTo: 1, mcq: 12, tf: 0, notes: ""),
            questions: (1...12).map { Question(kind: .mcq, text: "سؤال \($0)", options: ["١", "٢", "٣", "٤"], answer: 0) }, providers: [], quizId: nil))
        openQuiz = ["detail", "reports"].contains(screen) ? quiz.id : nil
    }

    /// Five ready-key tests of one class: a repeated weakness, a fall, missed tests, unsteady grades, and a new student.
    @MainActor
    private static func seedPriority(_ store: Store, classId: String) {
        let skills = [QuizSection(name: "جمع الكسور", from: 1, to: 4), QuizSection(name: "مقارنة الكسور", from: 5, to: 10)]
        let wrong: [Int: [Set<Int>?]] = [
            1: [[], [], [0, 1, 2, 3], [0, 1, 2, 3], [0, 1, 2, 3]],
            3: [[], [4], [4, 5], [0, 4, 5], [0, 4, 5, 6]],
            4: [[], [1], nil, nil, [5]],
            6: [[], [0, 1, 4, 5, 6, 7], [], [0, 1, 4, 5, 6, 7], []],
            8: [nil, nil, nil, nil, [2]],
        ]
        for t in 0..<5 {
            guard let quiz = try? store.saveManualQuiz(id: nil, name: "اختبار قصير \(t + 1)", subject: "الرياضيات", language: "ar",
                                                       classIds: [classId], key: Array(repeating: "A", count: 10), skills: skills) else { return }
            for (n, student) in store.students(inClass: classId).enumerated() {
                guard let missed = (wrong[n] ?? Array(repeating: [n % 10], count: 5))[t] else { continue }
                store.addDemoScan(quizId: quiz.id, studentId: student.id, answers: (0..<10).map { missed.contains($0) ? "B" : "A" })
            }
        }
        openQuiz = classId
    }

    /// A test as the question writer leaves it, papers that repeat two mistakes, and one group's saved lesson.
    @MainActor
    private static func seedSkills(_ store: Store, classIds: [String]) {
        let denominators = "جمع المقامين بدل توحيدهما", numerators = "مقارنة البسطين وإهمال المقامين"
        func q(_ text: String, _ options: [String], _ skill: String, _ reasons: [String]) -> Question {
            Question(kind: .mcq, text: text, options: options, answer: 0, section: 0, skill: skill, reasons: [""] + reasons)
        }
        let written = [
            q("ما ناتج ١/٢ + ١/٣؟", ["٥/٦", "٢/٥", "١/٦", "٢/٦"], "جمع الكسور", [denominators, "ضرب الكسرين بدل جمعهما", "توحيد المقامين دون البسطين"]),
            q("ما ناتج ١/٤ + ١/٢؟", ["٣/٤", "٢/٦", "١/٨", "٢/٤"], "جمع الكسور", [denominators, "ضرب الكسرين بدل جمعهما", "توحيد المقامين دون البسطين"]),
            q("ما ناتج ٢/٣ + ١/٦؟", ["٥/٦", "٣/٩", "٢/١٨", "٣/٦"], "جمع الكسور", [denominators, "ضرب الكسرين بدل جمعهما", "توحيد المقامين دون البسطين"]),
            q("أي الكسور هو الأكبر؟", ["١/٢", "٢/٥", "٣/٨", "٤/٩"], "مقارنة الكسور", [numerators, numerators, numerators]),
            q("أي الكسور هو الأصغر؟", ["٣/١٠", "٢/٥", "١/٢", "١/٣"], "مقارنة الكسور", [numerators, "عدّ المقام الأصغر كسرًا أصغر", numerators]),
            q("ما أبسط صورة للكسر ٦/٨؟", ["٣/٤", "٦/٤", "٢/٣", "١/٢"], "تبسيط الكسور", ["قسمة المقام وحده", "قسمة البسط والمقام على عددين مختلفين", "طرح العدد نفسه من البسط والمقام"]),
            q("ما أبسط صورة للكسر ١٠/١٥؟", ["٢/٣", "١٠/٣", "٥/١٠", "٢/٥"], "تبسيط الكسور", ["قسمة المقام وحده", "طرح العدد نفسه من البسط والمقام", "قسمة البسط والمقام على عددين مختلفين"]),
            q("ما أبسط صورة للكسر ٤/١٢؟", ["١/٣", "٤/٣", "١/٤", "٢/٥"], "تبسيط الكسور", ["قسمة المقام وحده", "قسمة البسط والمقام على عددين مختلفين", "قسمة البسط والمقام على عددين مختلفين"]),
        ]
        let truths = [("الكسر ٣/٥ أكبر من النصف.", 0, "مقارنة الكسور"), ("ناتج ١/٢ + ١/٢ هو ٢/٤.", 1, "جمع الكسور"),
                      ("الكسر ٤/٧ في أبسط صورة.", 0, "تبسيط الكسور"), ("كل كسر مقامه أكبر فقيمته أكبر.", 1, "مقارنة الكسور")]
            .map { Question(kind: .tf, text: $0.0, options: [], answer: $0.1, section: 1, skill: $0.2) }
        let choices = written.count
        let questions = written + truths
        let request = PaperRequest(name: "اختبار الكسور", subject: "الرياضيات", grade: "السادس الابتدائي", language: "ar",
                                   classIds: classIds, bookId: "", pageFrom: 1, pageTo: 1, mcq: choices, tf: truths.count, notes: "",
                                   sections: [PaperSection(name: "اختر الإجابة الصحيحة", kind: .mcq, count: choices),
                                              PaperSection(name: "ضع علامة صح أو خطأ", kind: .tf, count: truths.count)])
        let paper = Paper(createdAt: Stamp.now(), request: request, questions: questions, providers: [], quizId: nil,
                          note: screen == "note" ? "لم تدخل في هذه الأسئلة صفحات بلا نص مقروء: 14–15. Gemini: انتهت الحصة المتاحة الآن، جرّب لاحقًا" : nil)
        if screen == "draft" || screen == "note" {
            store.saveDraft(paper)
            openQuiz = paper.id
            return
        }
        guard let quiz = try? store.approve(paper) else { return }
        for (n, student) in store.db.students.prefix(13).enumerated() {
            let wrong: [Int: String] = [[0: "B", 1: "B", 2: "B"], [:], [3: "B", 4: "B", 6: "D"], [0: "B", 1: "B", 4: ""], [5: "C"]][n % 5]
            store.addDemoScan(quizId: quiz.id, studentId: student.id, answers: questions.indices.map { wrong[$0] ?? Grading.letters[questions[$0].answer] })
        }
        let groups = SkillRules.groups(store.skillItems(quiz), papers: store.skillPapers(quiz, classId: "").papers)
        group = groups.first { $0.mistake == denominators }
        if let group {
            let quizItems = [("ما ناتج ١/٣ + ١/٤؟", ["٧/١٢", "٢/٧", "١/١٢", "٢/١٢"]), ("ما ناتج ١/٥ + ١/٢؟", ["٧/١٠", "٢/٧", "١/١٠", "٢/١٠"]),
                             ("ما المقام المشترك للكسرين ١/٣ و١/٤؟", ["١٢", "٧", "٤", "٣"]), ("ما ناتج ٣/٨ + ١/٤؟", ["٥/٨", "٤/١٢", "٣/٣٢", "٤/٨"]),
                             ("ما ناتج ١/٦ + ١/٣؟", ["١/٢", "٢/٩", "١/١٨", "٢/٦"])]
            store.saveLesson(Lesson(quizId: quiz.id, classId: "", groupKey: group.id, createdAt: Stamp.now(), skill: group.skill,
                mistake: group.mistake, size: group.students.count,
                activity: "1. وزّع على كل طالب شريطين ورقيين متساويين.\n2. يطوي الأول نصفين والثاني أثلاثًا، ويلوّن جزءًا من كل منهما.\n3. يعيد طيّ الشريطين إلى ستة أجزاء، ويعدّ الأجزاء الملوّنة.\n4. يكتب الناتج، ويقارنه بناتج جمع المقامين.",
                exercises: [LessonExercise(text: "اجمع ١/٢ + ١/٥ بعد كتابة المقام المشترك.", answer: "٧/١٠"),
                            LessonExercise(text: "أكل خالد ١/٤ الفطيرة وأكل سعد ٣/٨ منها. كم أكلا معًا؟", answer: "٥/٨")],
                quiz: quizItems.map { Question(kind: .mcq, text: $0.0, options: $0.1, answer: 0) }))
        }
        openQuiz = ["ways", "pick"].contains(screen) ? nil : quiz.id
    }
}
