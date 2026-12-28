import SwiftUI

/// One class of the test, or all of them ("").
struct SkillClassPicker: View {
    let quiz: Quiz
    @Binding var classId: String
    @EnvironmentObject private var store: Store

    var body: some View {
        if quiz.classIds.count > 1 {
            Picker("الفصل", selection: $classId) {
                Text("كل الفصول").tag("")
                ForEach(quiz.classIds.filter { !store.className($0).isEmpty }, id: \.self) { id in
                    Text(store.className(id)).tag(id)
                }
            }
        }
    }
}

/// «المهارات التي تحتاج إلى تعزيز»: each skill over the scanned papers, by fixed code (Exam/SkillRules.swift).
struct SkillsView: View {
    let quizId: String
    @State var classId = ""
    @EnvironmentObject private var store: Store
    @State private var byStudent = false

    var body: some View {
        if let quiz = store.quiz(quizId) {
            content(quiz)
        } else {
            Text("حُذف هذا الاختبار.").foregroundColor(.secondary)
        }
    }

    private func content(_ quiz: Quiz) -> some View {
        let data = store.skillPapers(quiz, classId: classId)
        let items = store.skillItems(quiz)
        let results = SkillRules.results(items, papers: data.papers)
        let unnamed = items.filter { !$0.key.isEmpty && SkillRules.key($0.skill).isEmpty }.count
        return List {
            Section {
                SkillClassPicker(quiz: quiz, classId: $classId)
                LabeledContent("سُلّم", value: "\(data.roster - data.missing.count) من \(data.roster)")
                if !data.missing.isEmpty {
                    DisclosureGroup("لم يُسلّم: \(countWord(data.missing.count, studentsForms))") {
                        Text(data.missing.joined(separator: "، ")).font(.callout).foregroundColor(.secondary)
                    }
                }
                if !results.isEmpty {
                    Picker("العرض", selection: $byStudent) {
                        Text("حسب المهارة").tag(false)
                        Text("حسب الطالب").tag(true)
                    }
                    .pickerStyle(.segmented)
                }
                if !results.isEmpty && !byStudent {
                    Picker("ضعف عام إذا ضعف", selection: Binding(get: { store.db.settings.classShare }, set: { store.setClassShare($0) })) {
                        ForEach(InterventionConfig.classShares, id: \.self) { Text("\($0)٪ من الطلاب").tag($0) }
                    }
                }
            } footer: {
                Text("من لم يُسلّم ورقة لا يدخل في النسب. والسؤال المتروك فارغًا لا يُعدّ صحيحًا، ويظهر عدده وحده."
                     + (unnamed > 0 && !results.isEmpty ? " وخارج الحساب \(countWord(unnamed, questionsForms)) بلا مهارة." : "")
                     + (results.isEmpty || byStudent ? "" : "\nويُحسب الطالب مرة واحدة في المهارة مهما تكرر خطؤه، ولا يكون الضعف عامًا بأقل من \(InterventionConfig.classMinStudents) طلاب."))
            }
            if results.isEmpty {
                Section { SkillsEmpty(quiz: quiz, noPapers: data.papers.isEmpty) }
            } else if byStudent {
                ForEach(data.papers, id: \.id) { paper in
                    Section(paper.name) {
                        ForEach(own(results, paper.id), id: \.skill) { row in
                            line(row.skill, row.mark.percent,
                                 "\(row.mark.right) من \(row.mark.questions)", blank: row.mark.blank, early: row.early)
                        }
                    }
                }
            } else {
                ForEach(ordered(results)) { row in
                    let r = row.result
                    Section {
                        line(r.skill, r.percent, "مبني على " + countWord(r.questions, questionsForms), blank: r.blank, early: r.early)
                        ForEach(r.below) { s in
                            HStack {
                                Text(s.name)
                                Spacer()
                                Text("\(s.right) من \(s.questions)" + (s.blank > 0 ? " · فارغ \(s.blank)" : ""))
                                    .font(.callout.monospacedDigit())
                                    .foregroundColor(.secondary)
                            }
                        }
                    } header: {
                        if !row.title.isEmpty { Text(row.title) }
                    } footer: {
                        Text(r.below.isEmpty ? "لا أحد دون \(SkillRules.passPercent)٪"
                             : "دون \(SkillRules.passPercent)٪: " + countWord(r.below.count, studentsForms) + " من \(r.students.count)")
                    }
                }
            }
            if !results.isEmpty {
                Section {
                    NavigationLink {
                        NextLessonView(quizId: quizId, classId: classId)
                    } label: {
                        Label("الحصة القادمة", systemImage: "person.3.sequence")
                    }
                    if let id = classId.isEmpty ? (quiz.classIds.count == 1 ? quiz.classIds.first : nil) : classId {
                        NavigationLink {
                            PriorityView(classId: id)
                        } label: {
                            Label("أولوية المتابعة", systemImage: "list.number")
                        }
                    }
                }
            }
        }
        .themedPage()
        .navigationTitle("المهارات التي تحتاج إلى تعزيز")
        .navigationBarTitleDisplayMode(.inline)
    }

    private struct Row: Identifiable {
        let result: SkillResult
        let title: String             // over the first skill of each part
        var id: String { result.id }
    }

    /// The class's weaknesses, then the students' own, then the rest, each weakest first.
    private func ordered(_ results: [SkillResult]) -> [Row] {
        let share = store.db.settings.classShare
        let wide = results.filter { InterventionRules.classWide($0, share: share) }
        let own = results.filter { !$0.below.isEmpty && !InterventionRules.classWide($0, share: share) }
        let parts = [("ضعف عام: أعد شرحها للفصل كله", wide), ("متابعة فردية", own), ("لا تحتاج إلى تعزيز", results.filter { $0.below.isEmpty })]
        return parts.flatMap { title, list in list.enumerated().map { Row(result: $0.element, title: $0.offset == 0 ? title : "") } }
    }

    private struct Own {
        let skill: String
        let mark: StudentSkill
        let early: Bool
    }

    private func own(_ results: [SkillResult], _ id: String) -> [Own] {
        SkillRules.stable(results.compactMap { r in
            r.students.first { $0.id == id }.map { Own(skill: r.skill, mark: $0, early: r.early) }
        }) { $0.mark.percent < $1.mark.percent }
    }

    private func line(_ name: String, _ percent: Int, _ basis: String, blank: Int, early: Bool) -> some View {
        let color: Color = percent < SkillRules.passPercent ? .red : percent < 80 ? .orange : .green
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(name).font(.headline)
                Spacer()
                Text("\(percent)٪").font(.headline.monospacedDigit()).foregroundColor(color)
            }
            ProgressView(value: Double(percent), total: 100).tint(color)
            HStack(spacing: 8) {
                Text(basis + (blank > 0 ? " · فارغ \(blank)" : ""))
                if early { Text("مؤشر أولي").foregroundColor(.orange) }
            }
            .font(.caption)
            .foregroundColor(.secondary)
        }
        .padding(.vertical, 2)
    }
}

/// «أولوية المتابعة»: the students of a class who need the teacher first, and why (Exam/InterventionRules.swift).
struct PriorityView: View {
    let classId: String
    @EnvironmentObject private var store: Store

    var body: some View {
        let report = store.priorities(classId: classId)
        List {
            Section {
                LabeledContent("الفصل", value: store.className(classId))
                LabeledContent("الاختبارات المصححة", value: "\(report.tests)")
            } footer: {
                Text(report.enoughTests
                     ? "الترتيب حساب ثابت في جوالك بلا ذكاء اصطناعي: تكرار ضعف المهارة نفسها، وانخفاض الدرجات، والمتوسط، والاختبارات التي لم يُسلّمها، وتذبذب الدرجات. ولكل سبب حد أعلى فلا يطغى على غيره."
                     : "البيانات لا تكفي للترتيب بعد: يلزم اختباران مصححان على الأقل لهذا الفصل.")
            }
            if report.enoughTests {
                if report.ranked.isEmpty {
                    Section { Text("لا أحد تظهر عنده علامة تستدعي المتابعة.").foregroundColor(.secondary) }
                } else {
                    Section("ابدأ بهم") {
                        ForEach(Array(report.ranked.enumerated()), id: \.element.id) { i, s in
                            HStack(alignment: .top, spacing: 12) {
                                Text("\(i + 1)").font(.headline.monospacedDigit()).foregroundColor(.accentColor)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(s.name).font(.headline)
                                    ForEach(s.reasons, id: \.self) { Text("• " + $0).font(.callout).foregroundColor(.secondary) }
                                }
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }
                if !report.unranked.isEmpty {
                    Section {
                        ForEach(report.unranked) { s in
                            LabeledContent(s.name, value: s.why)
                        }
                    } header: {
                        Text("بيانات غير كافية")
                    } footer: {
                        Text("لا يُرتَّب الطالب بأقل من ورقتين.")
                    }
                }
                if !report.steady.isEmpty {
                    Section {
                        DisclosureGroup("لا علامات مقلقة: \(countWord(report.steady.count, studentsForms))") {
                            Text(report.steady.map(\.name).joined(separator: "، ")).font(.callout).foregroundColor(.secondary)
                        }
                    }
                }
            }
        }
        .themedPage()
        .navigationTitle("أولوية المتابعة")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Why there is nothing to show yet.
struct SkillsEmpty: View {
    let quiz: Quiz
    let noPapers: Bool

    var body: some View {
        Text(noPapers ? "لم تُمسح أوراق بعد."
             : quiz.paperId == nil ? "لا مهارات لهذا الاختبار بعد. وزّع أسئلته على المهارات من «عدّل المفتاح»."
             : "لا مهارات لهذا الاختبار بعد. اكتب مهارة كل سؤال من «عدّل الأسئلة».")
            .foregroundColor(.secondary)
    }
}
