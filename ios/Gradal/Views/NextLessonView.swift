import SwiftUI

/// «الحصة القادمة»: the groups to work with, by weak skill and by repeated mistake (Exam/SkillRules.swift).
struct NextLessonView: View {
    let quizId: String
    @State var classId = ""
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient

    var body: some View {
        if let quiz = store.quiz(quizId) {
            content(quiz)
        } else {
            Text("حُذف هذا الاختبار.").foregroundColor(.secondary)
        }
    }

    private func content(_ quiz: Quiz) -> some View {
        let papers = store.skillPapers(quiz, classId: classId).papers
        let items = store.skillItems(quiz)
        let groups = SkillRules.groups(items, papers: papers, share: store.db.settings.classShare)
        let named = items.contains { !SkillRules.key($0.skill).isEmpty }
        return List {
            Section {
                SkillClassPicker(quiz: quiz, classId: $classId)
            } footer: {
                Text("تجمع المجموعة من هم دون \(SkillRules.passPercent)٪ في مهارة، أو من كرروا الخطأ نفسه في سؤالين أو أكثر. وقد يكون الطالب في أكثر من مجموعة."
                     + (ai.linked.isEmpty ? "\nولكتابة نشاط المجموعة اربط مزوّد ذكاء اصطناعي من «الإعدادات»." : ""))
            }
            if groups.isEmpty {
                Section {
                    if papers.isEmpty || !named {
                        SkillsEmpty(quiz: quiz, noPapers: papers.isEmpty)
                    } else {
                        Text("لا مجموعات تحتاج إلى تعزيز.").foregroundColor(.secondary)
                    }
                }
            }
            section("إعادة شرح للفصل كله", groups.filter(\.classWide), quiz)
            section("متابعة فردية حسب المهارة", groups.filter { $0.mistake.isEmpty && !$0.classWide }, quiz)
            section("حسب الخطأ المتكرر", groups.filter { !$0.mistake.isEmpty }, quiz)
        }
        .themedPage()
        .navigationTitle("الحصة القادمة")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder
    private func section(_ title: String, _ groups: [NextGroup], _ quiz: Quiz) -> some View {
        if !groups.isEmpty {
            Section(title) {
                ForEach(groups) { g in
                    NavigationLink {
                        LessonView(quizId: quiz.id, classId: classId, group: g)
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(Formula.shown(g.mistake.isEmpty ? g.skill : g.mistake)).font(.headline)
                            HStack(spacing: 8) {
                                Text(countWord(g.students.count, studentsForms) + " · " + countWord(g.questions, questionsForms))
                                if g.early { Text("مؤشر أولي").foregroundColor(.orange) }
                                if store.lesson(lessonId(quiz.id, classId, g.id)) != nil {
                                    Text("النشاط جاهز").foregroundColor(.green)
                                }
                            }
                            .font(.caption)
                            .foregroundColor(.secondary)
                            Text(g.students.map(\.name).joined(separator: "، "))
                                .font(.caption)
                                .foregroundColor(.secondary)
                                .lineLimit(2)
                        }
                    }
                }
            }
        }
    }
}

func lessonId(_ quizId: String, _ classId: String, _ groupKey: String) -> String {
    quizId + "|" + classId + "|" + groupKey
}

/// One group: its students, and on request its activity, two exercises and follow-up quiz, to edit, share and print.
struct LessonView: View {
    let quizId: String
    let classId: String
    let group: NextGroup
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @Environment(\.scenePhase) private var phase
    @State private var lesson: Lesson?
    @State private var making = false
    @State private var teacher = false
    @State private var problem: String?
    @State private var shared: SharedFile?

    private var id: String { lessonId(quizId, classId, group.id) }
    private var writing: Bool { store.writingLessons.contains(id) }

    var body: some View {
        if let quiz = store.quiz(quizId) {
            content(quiz)
        } else {
            Text("حُذف هذا الاختبار.").foregroundColor(.secondary)
        }
    }

    private func content(_ quiz: Quiz) -> some View {
        List {
            Section {
                if !group.skill.isEmpty { LabeledContent("المهارة", value: Formula.shown(group.skill)) }
                if !group.mistake.isEmpty { LabeledContent("الخطأ المتكرر", value: Formula.shown(group.mistake)) }
                DisclosureGroup("المجموعة: \(countWord(group.students.count, studentsForms))") {
                    ForEach(group.students) { Text($0.name) }
                }
            }
            Section {
                if writing {
                    HStack { ProgressView(); Text("أكتب النشاط والتمارين…").foregroundColor(.secondary) }
                } else {
                    Button {
                        write(quiz)
                    } label: {
                        Label(lesson == nil ? "اكتب نشاط المجموعة" : "اكتب نشاطًا آخر بدلًا منه", systemImage: "sparkles")
                    }
                    .disabled(ai.linked.isEmpty || making)
                }
                if let problem { Text(problem).font(.caption).foregroundColor(.red) }
            } footer: {
                Text(ai.linked.isEmpty ? "اربط مزوّد ذكاء اصطناعي من «الإعدادات» لكتابة النشاط."
                     : "يُرسل إلى مزوّدك المهارة والخطأ وعدد المجموعة والصف والمادة فقط، بلا أسماء ولا أرقام ولا إجابات. وراجع ما يُكتب قبل استعماله.")
            }
            if let binding = Binding($lesson), !writing {
                editor(binding, quiz)
            }
        }
        .themedPage()
        .navigationTitle(group.mistake.isEmpty ? group.skill : "خطأ متكرر")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $shared) { ShareSheet(items: [$0.url]) }
        .onAppear { if lesson == nil { lesson = store.lesson(id) } }
        .onChange(of: store.lesson(id)?.createdAt) { _, _ in lesson = store.lesson(id) }
        .onDisappear(perform: keep)
        .onChange(of: phase) { _, now in if now != .active { keep() } }
    }

    private func shared(_ l: Lesson, _ quiz: Quiz) -> String {
        let text = LessonRules.text(l, language: quiz.language, teacher: teacher)
        return quiz.isArabic ? Formula.shown(text) : text
    }

    @ViewBuilder
    private func editor(_ l: Binding<Lesson>, _ quiz: Quiz) -> some View {
        let letters = quiz.isArabic ? Grading.arabicLetters : Grading.letters
        Section("نشاط \(LessonRules.minutes) دقائق") {
            TextField("النشاط", text: l.activity, axis: .vertical)
        }
        Section("التمارين") {
            ForEach(l.wrappedValue.exercises.indices, id: \.self) { i in
                VStack(alignment: .leading, spacing: 6) {
                    TextField("التمرين \(i + 1)", text: l.exercises[i].text, axis: .vertical)
                    TextField("الإجابة", text: l.exercises[i].answer, axis: .vertical)
                        .modifier(FormulaField(text: l.wrappedValue.exercises[i].answer))
                        .font(.callout)
                        .foregroundColor(.secondary)
                }
            }
        }
        Section("اختبار المتابعة") {
            ForEach(l.quiz) { $q in
                VStack(alignment: .leading, spacing: 8) {
                    TextField("نص السؤال", text: $q.text, axis: .vertical).font(.body.weight(.semibold))
                    ForEach(q.options.indices, id: \.self) { k in
                        HStack {
                            Button {
                                q.answer = k
                            } label: {
                                Image(systemName: q.answer == k ? "checkmark.circle.fill" : "circle")
                                    .foregroundColor(q.answer == k ? .green : .secondary)
                            }
                            .buttonStyle(.borderless)
                            Text(letters[min(k, 3)] + ")")
                            TextField("البديل", text: $q.options[k]).modifier(FormulaField(text: q.options[k]))
                        }
                    }
                }
                .padding(.vertical, 4)
            }
        }
        Section {
            Picker("النسخة", selection: $teacher) {
                Text("ورقة الطلاب").tag(false)
                Text("نسخة المعلم").tag(true)
            }
            .pickerStyle(.segmented)
            Button {
                export(l.wrappedValue, quiz, share: false)
            } label: {
                HStack { Label("اطبع", systemImage: "printer"); Spacer(); if making { ProgressView() } }
            }
            .disabled(making)
            Button {
                export(l.wrappedValue, quiz, share: true)
            } label: {
                Label("مشاركة PDF", systemImage: "square.and.arrow.up")
            }
            .disabled(making)
            ShareLink(item: shared(l.wrappedValue, quiz)) {
                Label("مشاركة النص", systemImage: "text.bubble")
            }
        } footer: {
            Text("ورقة الطلاب فيها التمارين والاختبار بلا إجابات، ونسخة المعلم تضيف النشاط والإجابات.")
        }
    }

    private func keep() {
        guard let lesson, !writing, store.quiz(quizId) != nil, store.lesson(lesson.id) != lesson else { return }
        store.saveLesson(lesson)
    }

    private func write(_ quiz: Quiz) {
        problem = nil
        keep()
        store.writingLessons.insert(id)
        Task {
            defer { store.writingLessons.remove(id) }
            do {
                let made = try await LessonMaker.make(group, quiz: quiz, classId: classId, ai: ai)
                if store.quiz(quizId) != nil { store.saveLesson(made) }
            } catch {
                problem = error.localizedDescription
            }
        }
    }

    private func export(_ l: Lesson, _ quiz: Quiz, share: Bool) {
        problem = nil
        keep()
        making = true
        Task {
            defer { making = false }
            do {
                let title = LessonRules.title(l, language: quiz.language)
                let page = PaperPDF.lessonHTML(l, quiz: quiz, settings: store.db.settings, teacher: teacher)
                let url = FileManager.default.temporaryDirectory
                    .appendingPathComponent(teacher ? "متابعة - المعلم.pdf" : "متابعة - الطلاب.pdf")
                try await PaperPDF.render(page, title: title).write(to: url, options: .atomic)
                if share { shared = SharedFile(url: url) } else { Printing.printPDF(url, title: title) }
            } catch {
                problem = error.localizedDescription
            }
        }
    }
}
