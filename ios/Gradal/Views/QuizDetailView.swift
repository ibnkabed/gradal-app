import PDFKit
import SwiftUI

/// One test: its numbers, then its students, reports, skills and papers; «صحّح الأوراق» stays below.
struct QuizDetailView: View {
    let quizId: String
    @Binding var path: NavigationPath
    @EnvironmentObject private var store: Store
    @State private var part = Demo.part
    @State private var classId = ""
    @State private var kind = ReportKind.total
    @State private var grading = false
    @State private var shared: SharedFile?
    @State private var problem: String?
    @State private var editingKey = false
    @State private var editingQuestions = false
    @State private var confirmDelete = false

    enum Part: String, CaseIterable, Identifiable {
        case students = "الطلاب", reports = "التقارير", skills = "المهارات", papers = "الأوراق"
        var id: String { rawValue }
    }

    var body: some View {
        if let quiz = store.quiz(quizId) {
            content(quiz)
        } else {
            Text("حُذف هذا الاختبار.").foregroundColor(Theme.muted)
        }
    }

    private func content(_ quiz: Quiz) -> some View {
        CardPage {
            numbers(quiz)
            Picker("القسم", selection: $part) {
                ForEach(Part.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .padding(.vertical, 4)
            if let problem { Text(problem).font(.callout).foregroundColor(Theme.red) }
            switch part {
            case .students: students(quiz)
            case .reports: reports(quiz)
            case .skills: skills(quiz)
            case .papers: papers(quiz)
            }
        }
        .buttonStyle(.plain)
        .navigationTitle(quiz.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    if quiz.paperId != nil {
                        Button { editingQuestions = true } label: { Label("عدّل الأسئلة", systemImage: "pencil") }
                    } else {
                        Button { editingKey = true } label: { Label("عدّل المفتاح", systemImage: "pencil") }
                    }
                    Button(role: .destructive) { confirmDelete = true } label: { Label("احذف الاختبار", systemImage: "trash") }
                } label: {
                    Label("المزيد", systemImage: "ellipsis.circle")
                }
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            BottomBar {
                Button { grading = true } label: { Label("صحّح الأوراق", systemImage: "camera.viewfinder") }
                    .buttonStyle(BigButtonStyle())
            }
        }
        .gradingFlow($grading, quizId: quiz.id)
        .navigationDestination(isPresented: $editingQuestions) {
            if let paperId = quiz.paperId {
                PaperReviewView(paperId: paperId) { _ in editingQuestions = false }
            }
        }
        .sheet(item: $shared) { file in ShareSheet(items: [file.url]) }
        .sheet(isPresented: $editingKey) {
            ManualQuizView(quizId: quiz.id) { _ in }
                .environmentObject(store)
                .environment(\.layoutDirection, .rightToLeft)
        }
        .confirmationDialog("يُحذف «\(quiz.name)» ونتائجه؟", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("احذف", role: .destructive) {
                store.deleteQuiz(quiz.id)
                if !path.isEmpty { path.removeLast() }
            }
            Button("إلغاء", role: .cancel) {}
        }
    }

    private func numbers(_ quiz: Quiz) -> some View {
        let percents = store.countedScans(quiz).map { scan -> Double in
            let g = store.grade(scan, quiz: quiz)
            return percentOf(g.earned, g.possible)
        }
        func percent(_ v: Double?) -> String { v.map { "\(Int($0.rounded()))٪" } ?? "—" }
        let average = percents.isEmpty ? nil : percents.reduce(0, +) / Double(percents.count)
        return Card {
            HStack(spacing: 0) {
                number("\(percents.count)", "ورقة")
                number(percent(average), "المتوسط")
                number(percent(percents.max()), "الأعلى")
                number(percent(percents.min()), "الأدنى")
            }
            .padding(.vertical, 12)
        }
    }

    private func number(_ value: String, _ label: String) -> some View {
        VStack(spacing: 2) {
            Text(value).font(.title3.bold().monospacedDigit())
            Text(label).font(.footnote).foregroundColor(Theme.muted)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    // MARK: - Students

    @ViewBuilder
    private func students(_ quiz: Quiz) -> some View {
        let papers = store.scansByStudent(quiz)
        let all = store.roster(quiz)
        let list = classId.isEmpty ? all : all.filter { $0.classIds.contains(classId) }
        let inList = Set(all.map(\.id))
        // papers of students outside the quiz's classes, or with an unknown number
        let others = store.countedScans(quiz).filter { scan in
            store.resolvedStudent(scan, quiz: quiz).map { !inList.contains($0.id) } ?? true
        }
        if quiz.classIds.count > 1 {
            Chips(options: [("", "الكل")] + quiz.classIds.filter { !store.className($0).isEmpty }.map { ($0, store.className($0)) },
                  selected: $classId)
        }
        if list.isEmpty && others.isEmpty {
            Text("لا طلاب في هذا الاختبار بعد. اختر فصوله من «المزيد»، أو صحّح أول ورقة.")
                .font(.callout).foregroundColor(Theme.muted)
        }
        if !list.isEmpty {
            Card {
                LazyVStack(spacing: 0) {
                    ForEach(list) { student in
                        if student.id != list.first?.id { CardLine() }
                        if let scan = papers[student.id] {
                            NavigationLink { ScanReviewView(scanId: scan.id, quizId: quiz.id) } label: {
                                CardRow(title: student.name, lead: student.gradalId) { MarkLabel(scan: scan, quiz: quiz) }
                            }
                        } else {
                            CardRow(title: student.name, lead: student.gradalId) {
                                Text("لم تُصحح").font(.subheadline).foregroundColor(Theme.muted)
                            }
                        }
                    }
                }
            }
        }
        if classId.isEmpty && !others.isEmpty {
            if !list.isEmpty { CardTitle("أوراق أخرى") }
            Card {
                ForEach(others) { scan in
                    if scan.id != others.first?.id { CardLine() }
                    NavigationLink { ScanReviewView(scanId: scan.id, quizId: quiz.id) } label: {
                        CardRow(title: store.displayName(scan, quiz: quiz),
                                tint: store.resolvedStudent(scan, quiz: quiz) == nil ? Theme.amber : .primary) {
                            MarkLabel(scan: scan, quiz: quiz)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Reports

    @ViewBuilder
    private func reports(_ quiz: Quiz) -> some View {
        let report = store.gradeReport(quiz)
        let kinds = ReportKind.allCases.filter { $0 != .sections || !report.validSections.isEmpty }
        Chips(options: kinds.map { ($0, $0.title) }, selected: $kind)
        ReportTable(report: report, kind: kind)
        HStack(spacing: 10) {
            Button("PDF") { file { shared = SharedFile(url: try store.reportFile(quiz, kind, pdf: true)) } }
            Button("Excel") { file { shared = SharedFile(url: try store.reportFile(quiz, kind, pdf: false)) } }
            Button { file { Printing.printPDF(try store.reportFile(quiz, kind, pdf: true), title: quiz.name) } } label: {
                Label("طباعة", systemImage: "printer")
            }
        }
        .buttonStyle(BigButtonStyle(quiet: true))
        Card {
            Button { file { shared = SharedFile(url: try store.recordFile(quiz)) } } label: {
                CardRow(title: "السجل الكامل", note: "ملف Excel فيه درجة كل سؤال وقسم") { share }
            }
            if !store.countedScans(quiz).isEmpty {
                CardLine()
                Button { file { shared = SharedFile(url: try store.gradedPapersFile(quiz)) } } label: {
                    CardRow(title: "الأوراق المصححة", note: "صور الأوراق وعليها التصحيح، ملف PDF واحد") { share }
                }
            }
        }
    }

    private var share: some View {
        Image(systemName: "square.and.arrow.up").foregroundColor(Theme.muted)
    }

    private func file(_ make: () throws -> Void) {
        problem = nil
        do { try make() } catch { problem = "تعذّر إنشاء الملف: \(error.localizedDescription)" }
    }

    // MARK: - Skills

    @ViewBuilder
    private func skills(_ quiz: Quiz) -> some View {
        let papers = store.skillPapers(quiz, classId: classId).papers
        let results = SkillRules.stable(SkillRules.results(store.skillItems(quiz), papers: papers)) { $0.percent < $1.percent }
        let share = store.db.settings.classShare
        if quiz.classIds.count > 1 {
            Chips(options: [("", "الكل")] + quiz.classIds.filter { !store.className($0).isEmpty }.map { ($0, store.className($0)) },
                  selected: $classId)
        }
        if results.isEmpty {
            SkillsEmpty(quiz: quiz, noPapers: papers.isEmpty).font(.callout)
        } else {
            Card {
                ForEach(results) { r in
                    let wide = InterventionRules.classWide(r, share: share)
                    if r.id != results.first?.id { CardLine() }
                    NavigationLink { SkillsView(quizId: quiz.id, classId: classId) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(Formula.shown(r.skill)).font(.headline).multilineTextAlignment(.leading)
                                Spacer(minLength: 8)
                                Text("\(r.percent)٪").font(.headline.monospacedDigit())
                            }
                            Text((wide ? "ضعف عام في الفصل، " + countWord(r.below.count, studentsForms)
                                  : r.below.isEmpty ? "متقنة" : "متابعة فردية، " + countWord(r.below.count, studentsForms))
                                 + (r.early ? "، مؤشر أولي" : ""))
                                .font(.footnote).foregroundColor(Theme.muted)
                            Bar(share: Double(r.percent) / 100, color: wide ? Theme.red : r.below.isEmpty ? Theme.green : Theme.amber)
                                .padding(.top, 4)
                        }
                        .padding(14)
                        .contentShape(Rectangle())
                    }
                }
            }
        }
        Card {
            NavigationLink { NextLessonView(quizId: quiz.id, classId: classId) } label: {
                CardRow(title: "الحصة القادمة", note: "مجموعات ونشاط لكل مجموعة") { Forward() }
            }
            CardLine()
            NavigationLink { ItemAnalysisView(quizId: quiz.id) } label: {
                CardRow(title: "تحليل الأسئلة", note: "من أصاب في كل سؤال، وماذا اختار الباقون") { Forward() }
            }
        }
    }

    // MARK: - Papers

    @ViewBuilder
    private func papers(_ quiz: Quiz) -> some View {
        let items = store.printItems(quiz)
        Card {
            ForEach(items) { item in
                if item.id != items.first?.id { CardLine() }
                NavigationLink { PrintPreview(quizId: quiz.id, item: item) } label: {
                    CardRow(title: item.title, note: item.note) { Image(systemName: "printer").foregroundColor(Theme.muted) }
                }
            }
        }
        if quiz.paperId != nil && !quiz.paperReady {
            Text("أسئلة هذا الاختبار أطول من أربع صفحات، فيُصحح بورقة الإجابة.").font(.footnote).foregroundColor(Theme.muted)
        }
        Text("رمز الاختبار \(String(quiz.code))").font(.footnote).foregroundColor(Theme.muted)
    }
}

/// A grade report on the screen: numbers and names fixed in columns, the rest scrolls sideways when it is wide.
struct ReportTable: View {
    let report: GradeReport
    let kind: ReportKind

    private struct Row: Identifiable {
        let id: Int
        let cells: [String]
    }

    var body: some View {
        let head = heads
        let rows = self.rows
        GeometryReader { g in
            let middle = head.count - 3
            let fixed: CGFloat = 46 + 150 + 74
            let cell = max(kind == .questions ? 30 : 74, middle > 0 ? (g.size.width - fixed) / CGFloat(middle) : 0)
            let name = middle == 0 ? max(150, g.size.width - 46 - 74) : 150
            ScrollView(.horizontal, showsIndicators: false) {
                LazyVStack(spacing: 0) {
                    line(head, name: name, cell: cell, head: true)
                    ForEach(rows) { row in
                        CardLine()
                        line(row.cells, name: name, cell: cell, head: false)
                    }
                }
                .frame(width: 46 + name + CGFloat(middle) * cell + 74)
            }
        }
        .frame(height: 44 + CGFloat(rows.count) * 41)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 16))
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private var heads: [String] {
        let middle: [String]
        switch kind {
        case .total: middle = []
        case .sections: middle = report.validSections.map(\.name)
        case .questions: middle = report.questionMax.indices.map { String($0 + 1) }
        }
        return ["الرقم", "الطالب"] + middle + ["المجموع"]
    }

    private var rows: [Row] {
        let middle = heads.count - 3
        return report.classes.flatMap(\.students).enumerated().map { i, s in
            let values = report.values(kind, s)?.map { fmt($0) } ?? Array(repeating: "—", count: middle + 1)
            return Row(id: i, cells: [s.gradalId, s.name] + values)
        }
    }

    private func line(_ cells: [String], name: CGFloat, cell: CGFloat, head: Bool) -> some View {
        HStack(spacing: 0) {
            ForEach(cells.indices, id: \.self) { i in
                Text(cells[i])
                    .font(head ? .footnote.weight(.semibold) : .subheadline.monospacedDigit())
                    .foregroundColor(head || i == 0 ? Theme.muted : .primary)
                    .fontWeight(!head && i == cells.count - 1 ? .bold : nil)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                    .padding(.horizontal, 3)
                    .frame(width: i == 0 ? 46 : i == 1 ? name : i == cells.count - 1 ? 74 : cell,
                           alignment: i == 1 ? .leading : .center)
            }
        }
        .frame(height: head ? 44 : 40)
    }
}

/// A paper before printing: the pages as they come out, share and print.
struct PrintPreview: View {
    let quizId: String
    let item: PrintItem
    @EnvironmentObject private var store: Store
    @State private var url: URL?
    @State private var problem: String?
    @State private var shared: SharedFile?

    var body: some View {
        Group {
            if let url {
                PDFPages(url: url)
            } else if let problem {
                Text(problem).foregroundColor(Theme.red).multilineTextAlignment(.center).padding(24)
            } else {
                ProgressView("تُجهَّز الورقة…")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.page.ignoresSafeArea())
        .navigationTitle(item.title)
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            BottomBar {
                HStack(spacing: 10) {
                    Button { if let url { shared = SharedFile(url: url) } } label: { Label("شارك", systemImage: "square.and.arrow.up") }
                        .buttonStyle(BigButtonStyle(quiet: true))
                    Button { if let url { Printing.printPDF(url, title: item.title) } } label: { Label("طباعة", systemImage: "printer") }
                        .buttonStyle(BigButtonStyle())
                }
                .disabled(url == nil)
                Text("الطباعة على A4 بالحجم الكامل، بلا تصغير").font(.footnote).foregroundColor(Theme.muted)
            }
        }
        .task {
            guard url == nil, let quiz = store.quiz(quizId) else { return }
            do { url = try await store.printFile(item, quiz: quiz) } catch { problem = error.localizedDescription }
        }
        .sheet(item: $shared) { file in ShareSheet(items: [file.url]) }
    }
}

struct PDFPages: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.displayMode = .singlePageContinuous
        view.backgroundColor = .clear
        view.document = PDFDocument(url: url)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {}
}

struct ItemAnalysisView: View {
    let quizId: String
    @EnvironmentObject private var store: Store

    private struct Item: Identifiable {
        let id: Int
        let key: String
        let counted: Int
        let correct: Int
        let letters: [Int]
        let blank: Int
        let multiple: Int
    }

    private func items(_ quiz: Quiz) -> [Item] {
        let scans = store.countedScans(quiz)
        return (0..<quiz.questionCount).map { i in
            var counted = 0, correct = 0, blank = 0, multiple = 0
            var letters = [Int](repeating: 0, count: Grading.letters.count)
            for scan in scans {
                let answer = i < scan.answers.count ? scan.answers[i] : ""
                let accepted = i < quiz.key.count ? quiz.key[i] : ""
                if answer.isEmpty {
                    blank += 1
                } else if answer.count > 1 {
                    multiple += 1
                } else if let idx = Grading.letters.firstIndex(of: answer) {
                    letters[idx] += 1
                }
                if !accepted.isEmpty {
                    counted += 1
                    if Grading.isCorrect(answer: answer, key: accepted) { correct += 1 }
                }
            }
            return Item(id: i, key: i < quiz.key.count ? quiz.key[i] : "", counted: counted, correct: correct,
                        letters: letters, blank: blank, multiple: multiple)
        }
    }

    var body: some View {
        if let quiz = store.quiz(quizId) {
            List {
                Section {
                    Text("النسبة نسبة من أجاب صحيحًا، والأعداد عدد من اختار كل حرف. والحرف الأخضر هو الإجابة الصحيحة.")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
                ForEach(items(quiz)) { item in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("السؤال \(item.id + 1)").font(.headline)
                            Spacer()
                            if item.counted == 0 {
                                Text("لا يُحتسب").foregroundColor(.secondary)
                            } else {
                                Text("\(Int((Double(item.correct) / Double(item.counted) * 100).rounded()))٪")
                                    .font(.headline.monospacedDigit())
                            }
                        }
                        HStack(spacing: 12) {
                            ForEach(Grading.letters.indices, id: \.self) { j in
                                let letter = Grading.letters[j]
                                let isKey = item.key.contains(letter)
                                Text("\(Grading.display(letter, language: quiz.language)) \(item.letters[j])")
                                    .font(.callout.monospacedDigit())
                                    .fontWeight(isKey ? .bold : .regular)
                                    .foregroundColor(isKey ? Theme.greenInk : .primary)
                            }
                            Text("فارغ \(item.blank)").font(.caption).foregroundColor(.secondary)
                            if item.multiple > 0 {
                                Text("متعدد \(item.multiple)").font(.caption).foregroundColor(.secondary)
                            }
                        }
                        .environment(\.layoutDirection, quiz.isArabic ? LayoutDirection.rightToLeft : .leftToRight)
                    }
                    .padding(.vertical, 2)
                }
            }
            .themedPage()
            .navigationTitle("تحليل الأسئلة")
        } else {
            Text("حُذف هذا الاختبار.")
        }
    }
}
