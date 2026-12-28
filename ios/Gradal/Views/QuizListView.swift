import SwiftUI

/// The tests: drafts to review, each test with its grading, a new one with «+», and «صحّح الأوراق» below.
struct QuizListView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @State private var grading = false
    @State private var path: NavigationPath = {
        var p = NavigationPath()
        if let id = Demo.openQuiz { p.append(Demo.route(id)) }   // screenshot mode only
        return p
    }()
    @State private var sheet: NewSheet? = ["new", "book"].contains(Demo.screen) ? .book : nil

    private enum NewSheet: String, Identifiable {
        case new, book, manual
        var id: String { rawValue }
    }

    enum Route: Hashable {
        case quiz(String)
        case draft(String)
        case priority(String)     // a class; priority, skills, nextLesson and lesson: opened directly in screenshot mode only
        case skills(String)
        case nextLesson(String)
        case lesson(String)
        case print(String)
    }

    var body: some View {
        NavigationStack(path: $path) {
            CardPage {
                if store.drafts.isEmpty && store.activeQuizzes.isEmpty { empty }
                ForEach(store.drafts) { paper in
                    NavigationLink(value: Route.draft(paper.id)) {
                        QuizCard(name: paper.request.name,
                                 line: countWord(paper.questions.count, questionsForms) + "، راجعها ثم اعتمدها") {
                            Pill(text: "مسودة", kind: .wait)
                        }
                    }
                }
                if !store.drafts.isEmpty && !store.activeQuizzes.isEmpty { CardTitle("اختباراتي") }
                ForEach(store.activeQuizzes) { quiz in
                    NavigationLink(value: Route.quiz(quiz.id)) { card(quiz) }
                }
            }
            .buttonStyle(.plain)
            .navigationTitle("الاختبارات")
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { sheet = .new } label: { Label("اختبار جديد", systemImage: "plus") }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                BottomBar {
                    Button { grading = true } label: { Label("صحّح الأوراق", systemImage: "camera.viewfinder") }
                        .buttonStyle(BigButtonStyle())
                        .disabled(store.activeQuizzes.isEmpty)
                }
            }
            .gradingFlow($grading)
            .navigationDestination(for: Route.self) { route in
                switch route {
                case .quiz(let id):
                    QuizDetailView(quizId: id, path: $path)
                case .priority(let id):
                    PriorityView(classId: id)
                case .skills(let id):
                    SkillsView(quizId: id)
                case .nextLesson(let id):
                    NextLessonView(quizId: id)
                case .lesson(let id):
                    if let g = Demo.group { LessonView(quizId: id, classId: "", group: g) }
                case .print(let id):
                    if let quiz = store.quiz(id), let item = store.printItems(quiz).first { PrintPreview(quizId: id, item: item) }
                case .draft(let id):
                    PaperReviewView(paperId: id) { quiz in
                        path = NavigationPath()
                        path.append(Route.quiz(quiz.id))
                    }
                }
            }
            .sheet(item: $sheet) { which in
                Group {
                    switch which {
                    case .new: ways
                    case .book:
                        NewFromBookView { paperId in
                            sheet = nil
                            path.append(Route.draft(paperId))
                        }
                    case .manual:
                        ManualQuizView(quizId: nil) { quiz in
                            sheet = nil
                            path.append(Route.quiz(quiz.id))
                        }
                    }
                }
                .environmentObject(store)
                .environmentObject(ai)
                .environment(\.layoutDirection, .rightToLeft)
            }
        }
    }

    private var empty: some View {
        VStack(spacing: 10) {
            Image(systemName: "checklist").font(.system(size: 40)).foregroundColor(Theme.green)
            Text("لا اختبارات بعد").font(.headline)
            Text(ai.linked.isEmpty ? "اضغط + لاختبار بمفتاح جاهز. ولكتابة الأسئلة من كتابك اربط الذكاء الاصطناعي من «الإعدادات»."
                 : "اضغط + ليكتب الذكاء الاصطناعي الأسئلة من كتابك، أو لاختبار بمفتاح جاهز.")
                .font(.callout)
                .foregroundColor(Theme.muted)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 60)
        .padding(.horizontal, 24)
    }

    private func card(_ quiz: Quiz) -> some View {
        let roster = store.roster(quiz)
        let papers = store.scansByStudent(quiz)
        let done = roster.filter { papers[$0.id] != nil }.count
        let scans = roster.isEmpty ? store.countedScans(quiz).count : done
        let classes = quiz.classIds.map { store.className($0) }.filter { !$0.isEmpty }
        let line = [quiz.header.grade, classes.count == 1 ? classes[0] : classes.isEmpty ? "" : countWord(classes.count, classesForms),
                    countWord(quiz.questionCount, questionsForms)].filter { !$0.isEmpty }.joined(separator: "، ")
        return QuizCard(name: quiz.name, line: line, share: done > 0 && done < roster.count ? Double(done) / Double(roster.count) : nil) {
            if scans == 0 {
                Text("لم يُصحح بعد").font(.subheadline).foregroundColor(Theme.muted)
            } else if roster.isEmpty {
                Text(countWord(scans, sheetsForms)).font(.subheadline).foregroundColor(Theme.muted)
            } else if done == roster.count {
                Pill(text: "اكتمل التصحيح")
            } else {
                Text("\(done) من \(roster.count)").font(.subheadline.monospacedDigit()).foregroundColor(Theme.muted)
            }
        }
    }

    private var ways: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("اختبار جديد").font(.title3.bold()).padding(.bottom, 4)
            Button { sheet = .book } label: {
                WayRow(icon: "sparkles", title: "من كتاب", note: "الذكاء الاصطناعي يكتب الأسئلة وتراجعها")
            }
            Button { sheet = .manual } label: {
                WayRow(icon: "list.number", title: "بمفتاح جاهز", note: "اختبار أعددته بنفسك، وتُدخل إجاباته")
            }
            Spacer(minLength: 0)
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 16)
        .padding(.top, 26)
        .background(Theme.page.ignoresSafeArea())
        .presentationDetents([.height(290), .medium])
        .presentationDragIndicator(.visible)
    }
}

let classesForms = (one: "فصل واحد", two: "فصلان", few: "فصول", many: "فصلًا")

/// A test in the list: its name, one line about it and how far its grading is.
struct QuizCard<End: View>: View {
    let name: String
    let line: String
    var share: Double? = nil
    @ViewBuilder let end: End

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(name).font(.headline).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                end
            }
            Text(line).font(.subheadline).foregroundColor(Theme.muted).multilineTextAlignment(.leading)
            if let share { Bar(share: share).padding(.top, 4) }
        }
        .padding(14)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 16))
        .contentShape(Rectangle())
    }
}
