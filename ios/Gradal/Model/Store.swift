import CryptoKit
import Foundation
import SwiftUI

/// What the scanner needs to read a quiz's answers.
struct ScanGrid {
    let questionCount: Int
    let bubbles: [[[Double]]]?
}

/// Everything Gradal keeps, in one JSON file (docs/DATA.md).
struct StoreFile: Codable {
    var classes: [SchoolClass] = []
    var students: [Student] = []
    var quizzes: [Quiz] = []
    var scans: [Scan] = []
    var papers: [Paper] = []
    var books: [Book] = []
    var lessons: [Lesson] = []
    var settings = Settings()

    /// Some of the file could not be read (never saved).
    var lost = false

    enum CodingKeys: String, CodingKey { case classes, students, quizzes, scans, papers, books, lessons, settings }

    init() {}

    /// One record of a list, nil when it is damaged, so it does not take the others with it.
    private struct Record<T: Decodable>: Decodable {
        let value: T?
        init(from decoder: Decoder) throws { value = try? T(from: decoder) }
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        var damaged = false
        func list<T: Decodable>(_ key: CodingKeys) -> [T] {
            let all = (try? c.decodeIfPresent([Record<T>].self, forKey: key)) ?? []
            let good = all.compactMap(\.value)
            if good.count < all.count { damaged = true }
            return good
        }
        classes = list(.classes)
        students = list(.students)
        quizzes = list(.quizzes)
        scans = list(.scans)
        papers = list(.papers)
        books = list(.books)
        lessons = list(.lessons)
        settings = (try? c.decodeIfPresent(Settings.self, forKey: .settings)) ?? Settings()
        lost = damaged
    }
}

/// What the scanner shows after a paper is accepted.
struct ResultCard: Equatable {
    let quizName: String
    let name: String
    let known: Bool
    let score: String
    let percent: Int?        // nil when the quiz is unknown
}

/// One printable paper of a quiz.
struct PrintItem: Identifiable, Hashable {
    enum Kind: Hashable { case graded, paper, model, key, students(String), blank }
    let kind: Kind
    let title: String
    var note = ""
    var id: String {
        switch kind {
        case .graded: return "graded"
        case .paper: return "paper"
        case .model: return "model"
        case .key: return "key"
        case .students(let c): return "class-" + c
        case .blank: return "blank"
        }
    }
}

struct StoreError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// Local store: Application Support/Gradal/ store.json, books/<id>.pdf, scans/<id>.jpg, prints/<quizId>/ (cache),
/// texts/<bookId>-p<page>.txt (a page Gemini transcribed, kept because reading it costs a call).
@MainActor
final class Store: ObservableObject {
    @Published private(set) var db: StoreFile
    /// What the teacher must know about their data (a damaged file, a save that failed), until they close it.
    @Published var notice: String?
    /// Lessons being written now, so leaving their screen and coming back shows it.
    @Published var writingLessons: Set<String> = []

    let folder: URL
    private var imagesFolder: URL { folder.appendingPathComponent("scans", isDirectory: true) }
    private var booksFolder: URL { folder.appendingPathComponent("books", isDirectory: true) }
    private var textsFolder: URL { folder.appendingPathComponent("texts", isDirectory: true) }
    private var printsFolder: URL { folder.appendingPathComponent("prints", isDirectory: true) }

    nonisolated static var dataFolder: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Gradal", isDirectory: true)
    }

    init(folder: URL = Store.dataFolder) {
        self.folder = folder
        db = StoreFile()
        load()
    }

    private func load() {
        for dir in [folder, imagesFolder, booksFolder, printsFolder, textsFolder] {
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        readFile()
        upgradeSheets()
    }

    private func readFile() {
        let fm = FileManager.default
        let url = folder.appendingPathComponent("store.json")
        db = StoreFile()
        guard fm.fileExists(atPath: url.path) else { return }
        let file = (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(StoreFile.self, from: $0) }
        if let file { db = file }
        if let file, !file.lost { return }
        // a file that cannot be read whole is kept beside the new one, never written over
        let kept = folder.appendingPathComponent("store-damaged-\(Int(Date().timeIntervalSince1970 * 1000)).json")
        let saved: Bool
        if file == nil { saved = (try? fm.moveItem(at: url, to: kept)) != nil } else { saved = (try? fm.copyItem(at: url, to: kept)) != nil }
        notice = "ملف بياناتك تالف" + (file == nil ? "، فبدأ التطبيق ببيانات فارغة." : " في جزء منه، فلم يُقرأ ذلك الجزء.")
            + (saved ? " وبقيت نسخة من الملف التالف في الجوال." : "") + " إن كانت عندك نسخة احتياطية فاستعدها من «الإعدادات»."
        if file != nil && saved { save() }       // told once
    }

    /// Quizzes saved with an older sheet layout get their positions again (their printouts are made anew).
    private func upgradeSheets() {
        guard let layout = LayoutStore.shared else { return }
        var changed = false
        for i in db.quizzes.indices where !db.quizzes[i].deleted && db.quizzes[i].sheet?.version != SheetGeometry.version {
            let q = db.quizzes[i]
            if let sheet = try? SheetGeometry.compute(questionCount: q.questionCount, sections: q.sections,
                                                      rtl: q.isArabic, layout: layout) {
                db.quizzes[i].sheet = sheet
                changed = true
            }
        }
        for i in db.quizzes.indices where !db.quizzes[i].deleted && db.quizzes[i].paperSheet?.version != PaperLayoutStore.shared?.version {
            guard let paper = paper(db.quizzes[i].paperId) else { continue }
            var quiz = db.quizzes[i]
            layOutPaper(&quiz, paper: paper, keepOld: false)
            if quiz.paperReady {
                db.quizzes[i] = quiz
                changed = true
            }
        }
        if changed {
            clearAllPrints()
            save()
        }
    }

    private func save() {
        do {
            try JSONEncoder().encode(db).write(to: folder.appendingPathComponent("store.json"), options: .atomic)
        } catch {
            notice = "تعذّر حفظ بياناتك في الجوال. تحقق من المساحة الفارغة، ثم أعد ما فعلته."
        }
    }

    func imageURL(_ scanId: String) -> URL {
        imagesFolder.appendingPathComponent("\(scanId).jpg")
    }

    func bookURL(_ id: String) -> URL {
        booksFolder.appendingPathComponent("\(id).pdf")
    }

    // MARK: - Reading

    var activeQuizzes: [Quiz] {
        db.quizzes.filter { !$0.deleted }.sorted { a, b in
            a.date != b.date ? a.date > b.date : a.name < b.name
        }
    }

    var drafts: [Paper] {
        db.papers.filter { $0.quizId == nil }.sorted { $0.createdAt > $1.createdAt }
    }

    func paper(_ id: String?) -> Paper? {
        guard let id else { return nil }
        return db.papers.first { $0.id == id }
    }

    /// Current classes (not archived) by prefix, then name.
    var activeClasses: [SchoolClass] {
        db.classes.filter { !$0.deleted && $0.archived == nil }
            .sorted { $0.prefix != $1.prefix ? $0.prefix < $1.prefix : $0.name < $1.name }
    }

    var activeStudents: [Student] {
        db.students.filter { !$0.deleted && $0.archived == nil }
    }

    private static func listOrder(_ a: Student, _ b: Student) -> Bool {
        a.order != b.order ? a.order < b.order : a.name < b.name
    }

    /// Active students of a class in list order. An archived class keeps those who were active when archived.
    func students(inClass classId: String) -> [Student] {
        let archived = db.classes.first { $0.id == classId }?.archived != nil
        return db.students
            .filter { s in
                guard !s.deleted, s.classIds.contains(classId) else { return false }
                return archived ? (s.archivedActive ?? false) : (s.archived == nil && s.active)
            }
            .sorted(by: Self.listOrder)
    }

    func className(_ id: String) -> String {
        db.classes.first { $0.id == id }?.name ?? ""
    }

    /// The quiz's classes first, then everyone else (active students only).
    func studentsFor(_ quiz: Quiz) -> [Student] {
        let all = activeStudents.filter(\.active).sorted { $0.name < $1.name }
        let inQuiz = all.filter { !Set($0.classIds).isDisjoint(with: quiz.classIds) }
        let others = all.filter { Set($0.classIds).isDisjoint(with: quiz.classIds) }
        return inQuiz + others
    }

    func quiz(_ id: String) -> Quiz? {
        db.quizzes.first { $0.id == id && !$0.deleted }
    }

    func quiz(code: Int) -> Quiz? {
        db.quizzes.first { $0.code == code && !$0.deleted }
    }

    func scan(_ id: String) -> Scan? {
        db.scans.first { $0.id == id && !$0.deleted }
    }

    func student(_ id: String?) -> Student? {
        guard let id else { return nil }
        return db.students.first { $0.id == id && !$0.deleted }
    }

    /// First among the students of the quiz's classes (archived or not), then among current students,
    /// so a new year's «101» never hits last year's «101».
    func studentFor(gradalId: String, preferring classIds: [String]) -> Student? {
        guard !gradalId.isEmpty, !gradalId.contains("?") else { return nil }
        let inQuiz = db.students.filter {
            !$0.deleted && $0.gradalId == gradalId && !Set($0.classIds).isDisjoint(with: classIds)
        }
        if let s = inQuiz.first(where: { $0.archived == nil && $0.active })
            ?? inQuiz.first(where: { $0.archived == nil })
            ?? inQuiz.first(where: { $0.archivedActive ?? $0.active })
            ?? inQuiz.first {
            return s
        }
        let current = activeStudents.filter { $0.gradalId == gradalId }
        return current.first { $0.active } ?? current.first
    }

    func resolvedStudent(_ scan: Scan, quiz: Quiz) -> Student? {
        student(scan.studentId) ?? studentFor(gradalId: scan.gradalId, preferring: quiz.classIds)
    }

    func displayName(_ scan: Scan, quiz: Quiz) -> String {
        if let s = resolvedStudent(scan, quiz: quiz) { return s.name }
        let digits = scan.gradalId.replacingOccurrences(of: "?", with: "")
        return digits.isEmpty ? "بلا رقم" : "رقم غير معروف \(scan.gradalId)"
    }

    func scans(for quizId: String) -> [Scan] {
        db.scans.filter { $0.quizId == quizId && !$0.deleted }.sorted { $0.scannedAt > $1.scannedAt }
    }

    /// The newest scan per student counts; unknown IDs count per read ID.
    func countedScans(_ quiz: Quiz) -> [Scan] {
        var seen = Set<String>()
        var out: [Scan] = []
        for scan in scans(for: quiz.id) {
            let key: String
            if let s = resolvedStudent(scan, quiz: quiz) {
                key = "s:" + s.id
            } else if !scan.gradalId.isEmpty && !scan.gradalId.contains("?") {
                key = "g:" + scan.gradalId
            } else {
                key = "x:" + scan.id
            }
            if seen.insert(key).inserted { out.append(scan) }
        }
        return out
    }

    func grade(_ scan: Scan, quiz: Quiz) -> (earned: Double, possible: Double) {
        Grading.grade(quiz, answers: scan.answers)
    }

    func card(for scan: Scan, quiz: Quiz) -> ResultCard {
        let g = grade(scan, quiz: quiz)
        return ResultCard(quizName: quiz.name, name: displayName(scan, quiz: quiz),
                          known: resolvedStudent(scan, quiz: quiz) != nil,
                          score: "\(fmt(g.earned)) من \(fmt(g.possible))",
                          percent: Int(percentOf(g.earned, g.possible).rounded()))
    }

    var scanGrids: [Int: ScanGrid] {
        var out: [Int: ScanGrid] = [:]
        for q in db.quizzes where !q.deleted {
            out[q.code] = ScanGrid(questionCount: q.questionCount, bubbles: q.sheetReady ? q.sheet?.questionBubbles : nil)
        }
        return out
    }

    // MARK: - Quizzes

    private func freeCode() -> Int {
        let used = Set(db.quizzes.flatMap { [$0.code] + $0.paperSheets.map(\.code) })
        let free = (1000...9999).filter { !used.contains($0) }
        return free.randomElement() ?? 1000
    }

    /// Inserts or replaces a quiz: code, sheet geometry, re-grading of its scans, fresh printouts.
    @discardableResult
    func saveQuiz(_ input: Quiz, paper newPaper: Paper? = nil) throws -> Quiz {
        guard let layout = LayoutStore.shared else { throw StoreError(message: "ملف شكل الورقة مفقود من التطبيق") }
        var quiz = input
        quiz.name = quiz.name.trimmingCharacters(in: .whitespaces)
        if quiz.name.isEmpty { throw StoreError(message: "اكتب اسم الاختبار") }
        quiz.questionCount = quiz.key.count
        while quiz.points.count < quiz.questionCount { quiz.points.append(1) }
        quiz.points = Array(quiz.points.prefix(quiz.questionCount))
        if quiz.code == 0 { quiz.code = freeCode() }
        quiz.sheet = try SheetGeometry.compute(questionCount: quiz.questionCount, sections: quiz.sections,
                                               rtl: quiz.isArabic, layout: layout)
        let oldPaper = paper(quiz.paperId)
        if let current = newPaper ?? oldPaper {
            layOutPaper(&quiz, paper: current, keepOld: oldPaper?.questions.map(\.id) == current.questions.map(\.id))
        }
        if let i = db.quizzes.firstIndex(where: { $0.id == quiz.id }) {
            db.quizzes[i] = quiz
        } else {
            db.quizzes.append(quiz)
        }
        for i in db.scans.indices where db.scans[i].quizId == quiz.id {
            let g = Grading.grade(quiz, answers: db.scans[i].answers)
            db.scans[i].earned = g.earned
            db.scans[i].possible = g.possible
        }
        clearPrints(quiz.id)
        save()
        return quiz
    }

    /// The self-grading question paper's places. When the bubbles moved, the new layout gets a code of its own; the
    /// copies printed before stay readable while they ask the same questions in the same order.
    private func layOutPaper(_ quiz: inout Quiz, paper: Paper, keepOld: Bool) {
        let old = keepOld ? quiz.paperSheets.filter { $0.questions.count == quiz.questionCount } : []
        guard let frame = PaperLayoutStore.shared,
              let made = GradedPaperPDF.make(quiz: quiz, paper: paper, settings: db.settings, layout: frame,
                                             code: old.last?.code ?? 1000)?.sheet else {
            quiz.paperSheets = []
            return
        }
        if let last = old.last, last.matches(made) {
            quiz.paperSheets = old
            return
        }
        var sheet = made
        repeat { sheet.code = freeCode() } while sheet.code == quiz.code || quiz.paperSheets.contains { $0.code == sheet.code }
        quiz.paperSheets = Array((old + [sheet]).suffix(4))
    }

    /// A quiz with a key the teacher typed (a test prepared elsewhere).
    @discardableResult
    func saveManualQuiz(id: String?, name: String, subject: String, language: String, classIds: [String],
                        key: [String], skills: [QuizSection] = []) throws -> Quiz {
        if let problem = SkillRules.problem(skills, count: key.count) { throw StoreError(message: problem) }
        var quiz = id.flatMap { self.quiz($0) }
            ?? Quiz(code: 0, name: name, date: DayFormat.today(), classIds: classIds, language: language,
                    key: key, sections: [], header: QuizHeader())
        quiz.name = name
        quiz.language = language
        quiz.classIds = classIds
        quiz.key = key
        quiz.skills = SkillRules.cleaned(skills, count: key.count)
        quiz.header.subject = subject
        quiz.header.title = name
        quiz.header.extra = teacherLine(language)
        return try saveQuiz(quiz)
    }

    func deleteQuiz(_ id: String) {
        guard let i = db.quizzes.firstIndex(where: { $0.id == id }) else { return }
        db.quizzes[i].deleted = true
        db.papers.removeAll { $0.quizId == id }
        db.lessons.removeAll { $0.quizId == id }
        clearPrints(id)
        save()
    }

    // MARK: - Skills and the next lesson

    /// The counted papers of a class ("" = every paper of the test, unknown IDs too), and the active students of the
    /// class (or of the test's classes) who have none.
    func skillPapers(_ quiz: Quiz, classId: String) -> (papers: [SkillPaper], roster: Int, missing: [String]) {
        var seen = Set<String>()
        let roster = (classId.isEmpty ? quiz.classIds : [classId]).flatMap { students(inClass: $0) }
            .filter { seen.insert($0.id).inserted }
        var papers: [SkillPaper] = []
        var handed = Set<String>()
        for scan in countedScans(quiz) {
            let student = resolvedStudent(scan, quiz: quiz)
            if !classId.isEmpty && student?.classIds.contains(classId) != true { continue }
            if let student { handed.insert(student.id) }
            papers.append(SkillPaper(id: student?.id ?? scan.id, name: displayName(scan, quiz: quiz), answers: scan.answers))
        }
        let order = Dictionary(roster.enumerated().map { ($0.element.id, $0.offset) }, uniquingKeysWith: { a, _ in a })
        papers = SkillRules.stable(papers) { (order[$0.id] ?? .max) < (order[$1.id] ?? .max) }
        return (papers, roster.count, roster.filter { !handed.contains($0.id) }.map(\.name))
    }

    func skillItems(_ quiz: Quiz) -> [SkillItem] { SkillRules.items(quiz, paper: paper(quiz.paperId)) }

    /// «أولوية المتابعة»: the class's active students over its scanned tests, oldest first.
    func priorities(classId: String) -> PriorityReport {
        let roster = students(inClass: classId)
        let ids = Set(roster.map(\.id))
        let quizzes = SkillRules.stable(db.quizzes.filter { !$0.deleted && $0.classIds.contains(classId) }) { $0.date < $1.date }
        let tests = quizzes.compactMap { quiz -> ClassTest? in
            let papers = skillPapers(quiz, classId: classId).papers.filter { ids.contains($0.id) }
            var percents: [String: Int] = [:]
            for p in papers {
                let g = Grading.grade(quiz, answers: p.answers)
                if g.possible > 0 { percents[p.id] = Int(percentOf(g.earned, g.possible).rounded()) }
            }
            return percents.isEmpty ? nil : ClassTest(items: skillItems(quiz), papers: papers, percents: percents)
        }
        return InterventionRules.report(roster.map { GroupStudent(id: $0.id, name: $0.name) }, tests: tests)
    }

    /// Nothing printed depends on it, so the printouts are kept.
    func setClassShare(_ percent: Int) {
        db.settings.classShare = percent
        save()
    }

    func lesson(_ id: String) -> Lesson? { db.lessons.first { $0.id == id } }

    func saveLesson(_ lesson: Lesson) {
        if let i = db.lessons.firstIndex(where: { $0.id == lesson.id }) {
            db.lessons[i] = lesson
        } else {
            db.lessons.append(lesson)
        }
        save()
    }

    private func teacherLine(_ language: String) -> String {
        let t = db.settings.teacher.trimmingCharacters(in: .whitespaces)
        guard !t.isEmpty else { return "" }
        return (language == "ar" ? "المعلم: " : "Teacher: ") + t
    }

    // MARK: - Papers (questions written in Gradal)

    func saveDraft(_ paper: Paper) {
        if let i = db.papers.firstIndex(where: { $0.id == paper.id }) {
            db.papers[i] = paper
        } else {
            db.papers.append(paper)
        }
        save()
    }

    func deleteDraft(_ id: String) {
        db.papers.removeAll { $0.id == id && $0.quizId == nil }
        save()
    }

    /// The paper becomes (or updates) its quiz: MCQ first, then true/false, a section for each kind.
    @discardableResult
    func approve(_ input: Paper) throws -> Quiz {
        var paper = input
        for (n, q) in paper.questions.enumerated() {
            let blank = q.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            let badOptions = q.kind == .mcq && (q.options.count != 4
                || q.options.contains { $0.trimmingCharacters(in: .whitespaces).isEmpty })
            if blank || badOptions {
                throw StoreError(message: "السؤال \(n + 1) ناقص: نص السؤال وأربعة بدائل")
            }
        }
        let parts = paper.request.parts
        let names = ExamMaker.sectionNames[paper.request.language] ?? [:]
        // in the parts' order; questions without a part (older drafts, or added by hand) follow, MCQ then true/false
        var groups: [(name: String, questions: [Question])] = parts.enumerated().map { i, part in
            (part.name, paper.questions.filter { $0.section == i })
        }
        for kind in [Question.Kind.mcq, .tf] {
            let loose = paper.questions.filter { ($0.section == nil || $0.section! >= parts.count) && $0.kind == kind }
            if !loose.isEmpty { groups.append((names[kind] ?? "", loose)) }
        }
        groups = groups.filter { !$0.questions.isEmpty }
        paper.questions = groups.flatMap { $0.questions }
        for i in paper.questions.indices { paper.questions[i].skill = ExamMaker.squash(paper.questions[i].skill) }
        let count = paper.questions.count
        guard count >= SheetGeometry.minQuestions, count <= SheetGeometry.maxQuestions else {
            throw StoreError(message: "عدد الأسئلة من \(SheetGeometry.minQuestions) إلى \(SheetGeometry.maxQuestions)")
        }
        let req = paper.request
        var sections: [QuizSection] = []
        var start = 1
        for g in groups {
            sections.append(QuizSection(name: g.name, from: start, to: start + g.questions.count - 1))
            start += g.questions.count
        }
        let key = paper.questions.map(\.letter)
        let header = QuizHeader(subject: req.subject, title: req.name, grade: req.grade, extra: teacherLine(req.language))
        var quiz = self.quiz(paper.quizId ?? "")
            ?? Quiz(code: 0, name: req.name, date: DayFormat.today(), classIds: req.classIds, language: req.language,
                    key: key, sections: sections, header: header, paperId: paper.id)
        quiz.name = req.name
        quiz.classIds = req.classIds
        quiz.language = req.language
        quiz.key = key
        quiz.points = Array(repeating: 1, count: key.count)
        quiz.sections = sections
        quiz.header = header
        quiz.paperId = paper.id
        let saved = try saveQuiz(quiz, paper: paper)
        paper.quizId = saved.id
        saveDraft(paper)
        return saved
    }

    // MARK: - Books

    /// Copies the whole PDF in, whatever its size (a school book reaches 300 MB): piece by piece to the disk, never
    /// in memory. `progress`: the percent.
    func addBook(from url: URL, progress: @escaping @MainActor (Int) -> Void = { _ in }) async throws -> Book {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).pdf")
        defer { try? fm.removeItem(at: tmp) }
        let (id, size) = try await Task.detached(priority: .userInitiated) { try Self.copyBook(url, to: tmp, progress: progress) }.value
        if let existing = db.books.first(where: { $0.id == id }) { return existing }
        let pages = await Task.detached(priority: .userInitiated) { BookText.pageCount(tmp) }.value
        guard pages > 0 else { throw StoreError(message: "تعذّر فتح ملف PDF: قد يكون تالفًا أو محميًا بكلمة مرور") }
        if let existing = db.books.first(where: { $0.id == id }) { return existing }
        do {
            try? fm.removeItem(at: bookURL(id))
            try fm.moveItem(at: tmp, to: bookURL(id))
        } catch {
            throw StoreError(message: "تعذّر حفظ الكتاب في الجوال")
        }
        let book = Book(id: id, name: url.deletingPathExtension().lastPathComponent, pages: pages, size: size, addedAt: Stamp.now())
        db.books.append(book)
        save()
        return book
    }

    /// Screenshot mode: a book in the list, without its file.
    func addDemoBook(_ book: Book) { db.books.append(book) }

    /// The PDF in `out`; returns the book's id, from its SHA-256, and its size.
    nonisolated private static func copyBook(_ url: URL, to out: URL, progress: @escaping @MainActor (Int) -> Void) throws -> (String, Int) {
        let noSpace = StoreError(message: "لا تكفي المساحة الفارغة في الجوال")
        let total = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        let free = (try? out.deletingLastPathComponent().resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?
            .volumeAvailableCapacityForImportantUsage ?? 0
        if free > 0 && Int64(total) > free { throw noSpace }
        guard let input = try? FileHandle(forReadingFrom: url) else { throw StoreError(message: "تعذّر فتح الملف") }
        defer { try? input.close() }
        FileManager.default.createFile(atPath: out.path, contents: nil)
        do {
            let output = try FileHandle(forWritingTo: out)
            defer { try? output.close() }
            var sha = SHA256()
            var done = 0, shown = -1
            var more = true
            while more {
                try autoreleasepool {
                    guard let piece = try input.read(upToCount: 1 << 20), !piece.isEmpty else { more = false; return }
                    if done == 0 && !piece.starts(with: Array("%PDF-".utf8)) { throw StoreError(message: "الملف ليس PDF") }
                    sha.update(data: piece)
                    try output.write(contentsOf: piece)
                    done += piece.count
                }
                let percent = total > 0 ? min(done * 100 / total, 100) : 0
                if percent != shown {
                    shown = percent
                    Task { @MainActor in progress(percent) }
                }
            }
            if done == 0 { throw StoreError(message: "الملف فارغ") }
            return (sha.finalize().prefix(8).map { String(format: "%02x", $0) }.joined(), done)
        } catch let e as StoreError {
            throw e
        } catch {
            throw (error as NSError).code == NSFileWriteOutOfSpaceError ? noSpace
                : StoreError(message: "انقطعت قراءة الملف. نزّله في الجوال أولًا ثم أضفه.")
        }
    }

    func deleteBook(_ id: String) {
        for name in (try? FileManager.default.contentsOfDirectory(atPath: textsFolder.path)) ?? [] where name.hasPrefix("\(id)-p") {
            try? FileManager.default.removeItem(at: textsFolder.appendingPathComponent(name))
        }
        db.books.removeAll { $0.id == id }
        try? FileManager.default.removeItem(at: bookURL(id))
        save()
    }

    private func pageURL(_ bookId: String, _ page: Int) -> URL { textsFolder.appendingPathComponent("\(bookId)-p\(page).txt") }

    /// A page Gemini transcribed, kept for every test that has it.
    func pageText(_ bookId: String, _ page: Int) -> String? { try? String(contentsOf: pageURL(bookId, page), encoding: .utf8) }

    func savePageText(_ bookId: String, _ page: Int, _ text: String) {
        guard db.books.contains(where: { $0.id == bookId }) else { return }
        try? text.write(to: pageURL(bookId, page), atomically: true, encoding: .utf8)
    }

    // MARK: - Students

    func importStudents(_ data: Data, filename: String, className: String) throws -> [RosterSummary] {
        try applyRoster(StudentsImport.read(data, filename: filename, className: className))
    }

    func pasteStudents(_ text: String, className: String) throws -> [RosterSummary] {
        try applyRoster(StudentsImport.pasted(text, className: className))
    }

    /// A class list printed to PDF: read by the linked AI (or by Gradal from its text), then merged like Excel.
    func importStudentsPDF(_ data: Data, className: String, ai: AIClient) async throws -> [RosterSummary] {
        try applyRoster(await StudentsPDF.read(data, className: className, ai: ai))
    }

    /// One student by hand; the class is created when new.
    func addStudent(name: String, className: String) throws -> Student {
        var classes = db.classes, students = db.students
        let student = try Roster.addStudent(name: name, className: className, classes: &classes, students: &students)
        db.classes = classes
        db.students = students
        relinkUnknown()
        clearAllPrints()
        save()
        return student
    }

    private func applyRoster(_ imported: [ImportedClass]) throws -> [RosterSummary] {
        var classes = db.classes, students = db.students
        let summary = try Roster.merge(imported, classes: &classes, students: &students)
        db.classes = classes
        db.students = students
        relinkUnknown()
        clearAllPrints()
        save()
        return summary
    }

    func archiveClass(_ id: String) throws {
        var classes = db.classes, students = db.students
        try Roster.archiveClass(id, label: Roster.yearLabel(Date()), classes: &classes, students: &students)
        db.classes = classes
        db.students = students
        save()
    }

    func startNewYear() {
        var classes = db.classes, students = db.students
        Roster.archiveAll(label: Roster.yearLabel(Date()), classes: &classes, students: &students)
        db.classes = classes
        db.students = students
        save()
    }

    /// Scans of unknown IDs get their student once the class list has them.
    private func relinkUnknown() {
        for i in db.scans.indices where db.scans[i].studentId == nil {
            guard let quiz = quiz(db.scans[i].quizId) else { continue }
            db.scans[i].studentId = studentFor(gradalId: db.scans[i].gradalId, preferring: quiz.classIds)?.id
        }
    }

    // MARK: - Settings

    func updateSettings(_ settings: Settings) {
        let share = db.settings.classShare      // set in the skills screen, not in the sheet header's form
        db.settings = settings
        db.settings.classShare = share
        clearAllPrints()
        save()
    }

    // MARK: - Scans

    /// Saves an accepted paper; nil (nothing saved) when its quiz is not on this phone.
    func addScan(read: SheetRead, jpeg: Data?) -> ResultCard? {
        guard let quiz = quiz(code: read.quizCode) else { return nil }
        let id = UUID().uuidString.lowercased()
        var hasImage = false
        if let jpeg {
            hasImage = (try? jpeg.write(to: imageURL(id), options: .atomic)) != nil
        }
        var answers = Array(read.answers.prefix(quiz.questionCount))
        while answers.count < quiz.questionCount { answers.append("") }
        let g = Grading.grade(quiz, answers: answers)
        let scan = Scan(id: id, quizId: quiz.id,
                        studentId: studentFor(gradalId: read.studentId, preferring: quiz.classIds)?.id,
                        gradalId: read.studentId, answers: answers, earned: g.earned, possible: g.possible,
                        scannedAt: Stamp.now(), hasImage: hasImage)
        db.scans.append(scan)
        save()
        return card(for: scan, quiz: quiz)
    }

    /// The students of the quiz's classes, by number.
    func roster(_ quiz: Quiz) -> [Student] {
        var seen = Set<String>()
        return quiz.classIds.flatMap { students(inClass: $0) }.filter { seen.insert($0.id).inserted }
            .sorted { $0.gradalId != $1.gradalId ? $0.gradalId < $1.gradalId : $0.name < $1.name }
    }

    /// The students to pick from for a question paper: the quiz's own, or every current one when it has no class.
    func paperStudents(_ quiz: Quiz) -> [Student] {
        let mine = roster(quiz)
        return mine.isEmpty ? activeStudents.filter(\.active).sorted { $0.gradalId < $1.gradalId } : mine
    }

    /// The student's class in this quiz.
    func className(of student: Student, in quiz: Quiz) -> String {
        className(student.classIds.first { quiz.classIds.contains($0) } ?? student.classIds.first ?? "")
    }

    /// The counted paper of each known student.
    func scansByStudent(_ quiz: Quiz) -> [String: Scan] {
        var out: [String: Scan] = [:]
        for scan in countedScans(quiz) {
            if let s = resolvedStudent(scan, quiz: quiz), out[s.id] == nil { out[s.id] = scan }
        }
        return out
    }

    /// Saves a question paper once all its pages are read; the student was picked by the teacher.
    func addPaperScan(quiz: Quiz, student: Student, answers: [String], code: Int, jpeg: Data?) -> Scan {
        let id = UUID().uuidString.lowercased()
        let hasImage = jpeg.map { (try? $0.write(to: imageURL(id), options: .atomic)) != nil } ?? false
        let g = Grading.grade(quiz, answers: answers)
        var scan = Scan(id: id, quizId: quiz.id, studentId: student.id, gradalId: student.gradalId, answers: answers,
                        earned: g.earned, possible: g.possible, scannedAt: Stamp.now(), hasImage: hasImage)
        scan.paperCode = code
        db.scans.append(scan)
        save()
        return scan
    }

    /// A scan for the README screenshots only (App/Demo.swift): graded like a real one, with no image.
    func addDemoScan(quizId: String, studentId: String, answers: [String]) {
        guard let quiz = quiz(quizId), let student = student(studentId) else { return }
        let g = Grading.grade(quiz, answers: answers)
        db.scans.append(Scan(quizId: quiz.id, studentId: student.id, gradalId: student.gradalId, answers: answers,
                             earned: g.earned, possible: g.possible, scannedAt: Stamp.now(), hasImage: false))
        save()
    }

    /// Teacher edits (answers, student). Re-grades.
    func updateScan(_ scan: Scan) {
        guard let i = db.scans.firstIndex(where: { $0.id == scan.id }) else { return }
        var s = scan
        if let quiz = quiz(s.quizId) {
            let g = Grading.grade(quiz, answers: s.answers)
            s.earned = g.earned
            s.possible = g.possible
        }
        s.edited = true
        db.scans[i] = s
        save()
    }

    func deleteScan(_ id: String) {
        guard let i = db.scans.firstIndex(where: { $0.id == id }) else { return }
        db.scans[i].deleted = true
        try? FileManager.default.removeItem(at: imageURL(id))
        save()
    }

    // MARK: - Printing

    /// The papers of a quiz, in print order.
    func printItems(_ quiz: Quiz) -> [PrintItem] {
        var items: [PrintItem] = []
        let paper = self.paper(quiz.paperId)
        if let pages = quiz.paperReady ? quiz.paperSheet?.pages : nil {
            items.append(PrintItem(kind: .graded, title: "ورقة الأسئلة للتصحيح",
                                   note: "الأسئلة والدوائر في ورقة واحدة، " + countWord(pages, pagesForms)))
        }
        if paper != nil {
            items.append(PrintItem(kind: .paper, title: "ورقة الأسئلة", note: "للاستعمال مع ورقة الإجابة"))
        }
        let sheets = items.count
        for cid in quiz.classIds {
            let n = students(inClass: cid).count
            if n > 0 {
                items.append(PrintItem(kind: .students(cid), title: "أوراق الإجابة \(className(cid))",
                                       note: "باسم كل طالب، " + countWord(n, sheetsForms)))
            }
        }
        items.append(PrintItem(kind: .blank, title: "ورقة إجابة فارغة", note: "يظلّل الطالب رقمه بنفسه"))
        if paper != nil {
            if paper?.request.answerWay == .sheet, quiz.paperReady {      // the way chosen for this test comes first
                items = Array(items[1..<sheets]) + items[sheets...] + [items[0]]
            }
            items.append(PrintItem(kind: .model, title: "نموذج الإجابة", note: "للمعلم"))
        }
        items.append(PrintItem(kind: .key, title: "مفتاح ورقة الإجابة", note: "للمعلم"))
        return items
    }

    /// The PDF of one paper, made on first use and kept until the quiz, its class list or the settings change.
    func printFile(_ item: PrintItem, quiz: Quiz) async throws -> URL {
        let dir = printsFolder.appendingPathComponent(quiz.id, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let safe = String(quiz.name.filter { !"/\\:?*\"<>|".contains($0) }).trimmingCharacters(in: .whitespaces)
        let url = dir.appendingPathComponent("\(safe.isEmpty ? "Gradal" : safe) - \(item.title.replacingOccurrences(of: "/", with: "-")).pdf")
        if FileManager.default.fileExists(atPath: url.path) { return url }
        guard let layout = LayoutStore.shared else { throw StoreError(message: "ملف شكل الورقة مفقود من التطبيق") }
        let data: Data
        switch item.kind {
        case .graded:
            guard let paper = paper(quiz.paperId), let frame = PaperLayoutStore.shared, let sheet = quiz.paperSheet,
                  let made = GradedPaperPDF.make(quiz: quiz, paper: paper, settings: db.settings, layout: frame, code: sheet.code)
            else { throw StoreError(message: "تعذّر تجهيز ورقة الأسئلة للتصحيح") }
            if !made.sheet.matches(sheet) {        // a system update changed the font: this printing has new places
                let saved = try saveQuiz(quiz)
                guard saved.paperSheet != sheet else { throw StoreError(message: "تعذّر تجهيز ورقة الأسئلة للتصحيح") }
                return try await printFile(item, quiz: saved)
            }
            data = made.pdf
        case .paper, .model:
            guard let paper = paper(quiz.paperId) else { throw StoreError(message: "لا أسئلة محفوظة لهذا الاختبار") }
            data = try await PaperPDF.make(quiz: quiz, paper: paper, settings: db.settings, mark: item.kind == .model)
        case .key:
            data = AnswerSheetPDF.make(quiz: quiz, people: [], settings: db.settings, layout: layout, key: true)
        case .students(let cid):
            let people = students(inClass: cid).map { SheetPerson(studentName: $0.name, gradalId: $0.gradalId, className: className(cid)) }
            data = AnswerSheetPDF.make(quiz: quiz, people: people, settings: db.settings, layout: layout, key: false)
        case .blank:
            data = AnswerSheetPDF.make(quiz: quiz, people: [], settings: db.settings, layout: layout, key: false)
        }
        try data.write(to: url, options: .atomic)
        return url
    }

    private func clearPrints(_ quizId: String) {
        try? FileManager.default.removeItem(at: printsFolder.appendingPathComponent(quizId, isDirectory: true))
    }

    private func clearAllPrints() {
        try? FileManager.default.removeItem(at: printsFolder)
        try? FileManager.default.createDirectory(at: printsFolder, withIntermediateDirectories: true)
    }

    // MARK: - Record sheet

    /// The quiz's classes with each student's points per question.
    private func recordClasses(_ quiz: Quiz) -> [RecordClass] {
        let counted = countedScans(quiz)
        var byStudent: [String: Scan] = [:]
        for scan in counted {
            if let s = resolvedStudent(scan, quiz: quiz), byStudent[s.id] == nil { byStudent[s.id] = scan }
        }
        let quizClasses = quiz.classIds.compactMap { id in db.classes.first { $0.id == id && !$0.deleted } }
        var classes: [RecordClass] = quizClasses.map { cls in
            let rows = students(inClass: cls.id).map { st -> RecordStudent in
                RecordStudent(gradalId: st.gradalId, name: st.name,
                              points: byStudent[st.id].map { Grading.perQuestion(quiz, answers: $0.answers) })
            }
            return RecordClass(name: cls.name, students: rows)
        }
        if classes.isEmpty {
            let rows = counted.compactMap { scan -> RecordStudent? in
                guard let st = self.resolvedStudent(scan, quiz: quiz) else { return nil }
                return RecordStudent(gradalId: st.gradalId, name: st.name,
                                     points: Grading.perQuestion(quiz, answers: scan.answers))
            }
            classes = [RecordClass(name: quiz.name.isEmpty ? "السجل" : quiz.name, students: rows)]
        }
        return classes
    }

    func gradeReport(_ quiz: Quiz) -> GradeReport {
        GradeReport(quizName: quiz.name, code: quiz.code,
                    questionMax: (0..<quiz.questionCount).map { $0 < quiz.key.count && !quiz.key[$0].isEmpty ? quiz.point($0) : 0 },
                    sections: quiz.sections.map { RecordSection(name: $0.name, from: $0.from, to: $0.to) },
                    classes: recordClasses(quiz))
    }

    /// A grade report as a PDF or an Excel file, for printing and the share sheet.
    func reportFile(_ quiz: Quiz, _ kind: ReportKind, pdf: Bool) throws -> URL {
        let report = gradeReport(quiz)
        let safe = String(quiz.name.filter { !"/\\:?*\"<>|".contains($0) }).trimmingCharacters(in: .whitespaces)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("reports", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent("\(safe.isEmpty ? "Gradal" : safe) - \(kind.title).\(pdf ? "pdf" : "xlsx")")
        try (pdf ? report.pdf(kind) : report.workbook(kind)).write(to: url, options: .atomic)
        return url
    }

    /// The record sheet (.xlsx) for a quiz, written to a temporary file for the share sheet.
    func recordFile(_ quiz: Quiz) throws -> URL {
        let classes = recordClasses(quiz)
        let sections = quiz.sections.map { RecordSection(name: $0.name, from: $0.from, to: $0.to) }
        let data = RecordSheet.workbook(classes, questionCount: quiz.questionCount, sections: sections)
        let safe = String(quiz.name.filter { !"/\\:?*\"<>|".contains($0) }).trimmingCharacters(in: .whitespaces)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("records", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent("\(safe.isEmpty ? "Record" : safe) (\(quiz.code)).xlsx")
        try data.write(to: url, options: .atomic)
        return url
    }

    // MARK: - Correction copies

    /// The stored review copy, kept as JPEG so a PDF embeds it as it is.
    func reviewImage(_ scanId: String) -> CGImage? {
        guard let data = try? Data(contentsOf: imageURL(scanId)),
              let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(jpegDataProviderSource: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    /// The paper as its correction copy: the photo with a green ring on each right letter and a red one on each
    /// wrong or extra mark, each question's points and the score.
    func gradedPage(_ scan: Scan, quiz: Quiz) -> GradedPage.Page {
        let bubbles = quiz.sheet?.questionBubbles ?? []
        let earned = Grading.perQuestion(quiz, answers: scan.answers)
        let questions = (0..<max(quiz.questionCount, 0)).map { i in
            GradedPage.Question(bubbles: i < bubbles.count ? bubbles[i] : [],
                                answer: i < scan.answers.count ? scan.answers[i] : "",
                                key: i < quiz.key.count ? quiz.key[i] : "", earned: i < earned.count ? earned[i] : 0)
        }
        let g = grade(scan, quiz: quiz)
        return GradedPage.Page(image: reviewImage(scan.id), questions: questions, earned: g.earned, possible: g.possible,
                               scoreLabel: quiz.isArabic ? "الدرجة" : "Score",
                               noImage: quiz.isArabic ? "صورة هذه الورقة غير متاحة" : "No photo of this paper")
    }

    /// The pages of the paper's correction copy: one, or a question paper's own pages.
    func gradedPages(_ scan: Scan, quiz: Quiz) -> [GradedPage.Page] {
        guard let code = scan.paperCode else { return [gradedPage(scan, quiz: quiz)] }
        let whole = gradedPage(scan, quiz: quiz)
        guard let sheet = quiz.paperSheets.first(where: { $0.code == code }) else { return [whole] }
        return (0..<max(sheet.pages, 1)).map { n in
            var page = whole
            page.image = whole.image.flatMap { ReviewImage.part($0, n, of: max(sheet.pages, 1)) }
            page.questions = sheet.indices(onPage: n).filter { $0 < whole.questions.count }.map { i in
                var q = whole.questions[i]
                q.bubbles = sheet.questions[i].bubbles
                return q
            }
            page.place = n == 0 ? .questionPaperFirst : .questionPaperNext
            return page
        }
    }

    /// The correction copy for the screen, a question paper's pages under each other.
    func gradedImage(_ scan: Scan, quiz: Quiz) -> CGImage? {
        GradedPage.column(gradedPages(scan, quiz: quiz).compactMap { GradedPage.image($0, bubbleRadiusMm: bubbleRadiusMm) })
    }

    var bubbleRadiusMm: Double { (LayoutStore.shared?.bubbleDiameterMm ?? 3.6) / 2 }

    /// Every counted paper of the quiz as its correction copy, one page each, in one PDF: class by class in the
    /// quiz's order, list order inside a class, then the papers whose student is unknown.
    func gradedPapersFile(_ quiz: Quiz) throws -> URL {
        let classIds = quiz.classIds
        func rank(_ scan: Scan) -> (Int, Int, String) {
            guard let st = resolvedStudent(scan, quiz: quiz) else { return (Int.max, Int.max, scan.gradalId) }
            return (classIds.firstIndex { st.classIds.contains($0) } ?? classIds.count, st.order, st.name)
        }
        let scans = countedScans(quiz).sorted { rank($0) < rank($1) }
        let data = GradedPage.pdf(scans.flatMap { gradedPages($0, quiz: quiz) }, bubbleRadiusMm: bubbleRadiusMm)
        let safe = String(quiz.name.filter { !"/\\:?*\"<>|".contains($0) }).trimmingCharacters(in: .whitespaces)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("graded", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let tail = quiz.isArabic ? "الأوراق المصححة" : "Graded papers"
        let url = dir.appendingPathComponent("\(safe.isEmpty ? "Papers" : safe) (\(quiz.code)) — \(tail).pdf")
        try data.write(to: url, options: .atomic)
        return url
    }

    // MARK: - Backup

    /// Off the main thread: the books in a backup are large.
    func exportBackup() async throws -> URL {
        save()
        let folder = folder
        return try await Task.detached(priority: .userInitiated) { try Backup.export(folder: folder) }.value
    }

    func restoreBackup(_ url: URL) async throws {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let folder = folder
        try await Task.detached(priority: .userInitiated) { try Backup.restore(url, into: folder) }.value
        load()
    }
}
