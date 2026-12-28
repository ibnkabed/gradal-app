import AVFoundation
import SwiftUI

/// «صحّح الأوراق»: which paper, whose paper, then the camera. One modifier for the tests list (quizId nil) and a test's page.
struct GradingFlow: ViewModifier {
    @Binding var active: Bool
    let quizId: String?
    @EnvironmentObject private var store: Store
    @State private var sheet: Step?
    @State private var pending: Camera?
    @State private var camera: Camera?
    @State private var backTo: Step?

    enum Step: Identifiable, Hashable {
        case way, quizzes, student(String)

        var id: String {
            switch self {
            case .way: return "way"
            case .quizzes: return "quizzes"
            case .student(let id): return id
            }
        }
    }

    private enum Camera: Identifiable {
        case answerSheet
        case paper(Quiz, Student)

        var id: String {
            switch self {
            case .answerSheet: return "answers"
            case .paper(let quiz, let student): return quiz.id + student.id
            }
        }
    }

    private var quizzes: [Quiz] {
        (quizId.map { id in store.activeQuizzes.filter { $0.id == id } } ?? store.activeQuizzes).filter(\.paperReady)
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: active) { _, on in
                guard on else { return }
                active = false
                if quizzes.isEmpty { camera = .answerSheet } else { sheet = .way }
            }
            .onAppear {
                // screenshot mode only
                if Demo.screen == "ways" { sheet = .way }
                if Demo.screen == "pick", let id = quizzes.first?.id { sheet = .student(id) }
            }
            .sheet(item: $sheet, onDismiss: {
                camera = pending
                pending = nil
            }) { step in
                Group {
                    switch step {
                    case .way: ways
                    case .quizzes: quizList
                    case .student(let id):
                        PickStudentView(quizId: id) { quiz, student in
                            pending = .paper(quiz, student)
                            sheet = nil
                        }
                    }
                }
                .environmentObject(store)
                .environment(\.layoutDirection, .rightToLeft)
                .presentationDragIndicator(.visible)
            }
            .fullScreenCover(item: $camera, onDismiss: {
                sheet = backTo
                backTo = nil
            }) { camera in
                Group {
                    switch camera {
                    case .answerSheet: ScannerView()
                    case .paper(let quiz, let student):
                        PaperScannerView(quiz: quiz, student: student) { backTo = .student(quiz.id) }
                    }
                }
                .environmentObject(store)
                .environment(\.layoutDirection, .rightToLeft)
            }
    }

    private var ways: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("أي ورقة تصحح؟").font(.title3.bold()).padding(.bottom, 4)
            Button {
                pending = .answerSheet
                sheet = nil
            } label: {
                WayRow(icon: "circle.grid.3x3", title: "ورقة الإجابة", note: "الجوال يعرف الاختبار والطالب منها")
            }
            Button {
                let list = quizzes
                sheet = list.count == 1 ? .student(list[0].id) : .quizzes
            } label: {
                WayRow(icon: "doc.text", title: "ورقة الأسئلة", note: "تختار الطالب، ثم تصوّر صفحاته بأي ترتيب")
            }
            Spacer(minLength: 0)
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 16)
        .padding(.top, 26)
        .background(Theme.page.ignoresSafeArea())
        .presentationDetents([.height(290), .medium])
    }

    private var quizList: some View {
        CardPage {
            Text("أي اختبار؟").font(.title3.bold()).padding(.top, 18)
            Card {
                ForEach(Array(quizzes.enumerated()), id: \.element.id) { i, quiz in
                    if i > 0 { CardLine() }
                    Button { sheet = .student(quiz.id) } label: {
                        CardRow(title: quiz.name, note: countWord(quiz.questionCount, questionsForms)) { Forward() }
                    }
                }
            }
            .buttonStyle(.plain)
        }
        .presentationDetents([.medium, .large])
    }
}

extension View {
    func gradingFlow(_ active: Binding<Bool>, quizId: String? = nil) -> some View {
        modifier(GradingFlow(active: active, quizId: quizId))
    }
}

/// «من صاحب الورقة؟»: the quiz's students by number, with the marks of those already graded.
struct PickStudentView: View {
    let quizId: String
    let onPick: (Quiz, Student) -> Void
    @EnvironmentObject private var store: Store
    @State private var search = ""
    @State private var asking: Student?

    var body: some View {
        if let quiz = store.quiz(quizId) {
            list(quiz)
        } else {
            Text("حُذف هذا الاختبار.").foregroundColor(Theme.muted)
        }
    }

    private func list(_ quiz: Quiz) -> some View {
        let all = store.paperStudents(quiz)
        let papers = store.scansByStudent(quiz)
        let wanted = search.trimmingCharacters(in: .whitespaces)
        let shown = wanted.isEmpty ? all : all.filter { $0.name.contains(wanted) || $0.gradalId.hasPrefix(wanted) }
        return CardPage {
            Text("من صاحب الورقة؟").font(.title3.bold()).padding(.top, 18)
            Text("صُحح \(all.filter { papers[$0.id] != nil }.count) من \(all.count)").font(.subheadline).foregroundColor(Theme.muted)
            TextField("اسم الطالب أو رقمه", text: $search).autocorrectionDisabled().modifier(CardField())
            if all.isEmpty {
                Text("لا طلاب بعد: أضفهم من تبويب «الطلاب».").foregroundColor(Theme.muted)
            }
            Card {
                LazyVStack(spacing: 0) {
                    ForEach(shown) { student in
                        if student.id != shown.first?.id { CardLine() }
                        Button {
                            if papers[student.id] == nil { onPick(quiz, student) } else { asking = student }
                        } label: {
                            CardRow(title: student.name, note: quiz.classIds.count > 1 ? store.className(of: student, in: quiz) : "",
                                    lead: student.gradalId) {
                                if let scan = papers[student.id] { MarkLabel(scan: scan, quiz: quiz) } else { Forward() }
                            }
                        }
                    }
                }
            }
            .buttonStyle(.plain)
        }
        .alert("صُححت ورقة هذا الطالب من قبل", isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }),
               presenting: asking) { student in
            Button("صحّح من جديد") { onPick(quiz, student) }
            Button("إلغاء", role: .cancel) {}
        } message: { student in
            Text("\(student.name). تحل الدرجة الجديدة محل القديمة بعد تصوير الورقة كاملة.")
        }
        .presentationDetents([.large])
    }
}

/// A student's mark: green, or red below the pass percent.
struct MarkLabel: View {
    let scan: Scan
    let quiz: Quiz
    @EnvironmentObject private var store: Store

    var body: some View {
        let g = store.grade(scan, quiz: quiz)
        Text(markText(g.earned, g.possible))
            .font(.callout.bold().monospacedDigit())
            .foregroundColor(percentOf(g.earned, g.possible) < Double(SkillRules.passPercent) ? Theme.red : Theme.greenInk)
    }
}

/// The camera on one student's question paper: the name on top, the wrong questions in red, then the mark.
struct PaperScannerView: View {
    let onList: () -> Void
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @StateObject private var model: PaperScannerModel

    init(quiz: Quiz, student: Student, onList: @escaping () -> Void) {
        self.onList = onList
        _model = StateObject(wrappedValue: PaperScannerModel(quiz: quiz, student: student))
    }

    /// The next student by number whose paper is not graded yet.
    private var next: Student? {
        let papers = store.scansByStudent(model.quiz)
        let all = store.paperStudents(model.quiz)
        let at = all.firstIndex { $0.id == model.student.id } ?? -1
        let order = Array(all.suffix(from: min(at + 1, all.count))) + Array(all.prefix(max(at, 0)))
        return order.first { papers[$0.id] == nil }
    }

    private var place: String {
        if model.saved != nil { return "حُفظت الورقة" }
        if model.pageCount == 1 { return "صفحة واحدة" }
        return "صُوّر \(model.pages.count) من \(model.pageCount)"
    }

    var body: some View {
        VStack(spacing: 0) {
            top
            CameraPreview(session: model.camera.session) { model.previewLayer = $0 }
                .overlay(MarkerOutline(points: model.outline).stroke(Theme.green, lineWidth: 4))
                .overlay {
                    ZStack {
                        ForEach(model.marks) { mark in
                            Text("\(mark.number)")
                                .font(.system(size: 15, weight: .heavy).monospacedDigit())
                                .foregroundColor(.white)
                                .padding(.horizontal, 5)
                                .background(Color.red, in: Capsule())
                                .position(mark.at)
                        }
                    }
                }
                .environment(\.layoutDirection, .leftToRight)
                .clipped()
                .overlay(alignment: .bottom) {
                    if model.saved == nil, !model.status.isEmpty {
                        Text(model.status)
                            .font(.headline)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 8)
                            .background(Color.black.opacity(0.65), in: Capsule())
                            .padding(12)
                    }
                }
                .overlay {
                    if model.denied {
                        Text("لا يمكن استخدام الكاميرا. اسمح لـ Gradal باستخدامها من الإعدادات، ثم ارجع.")
                            .multilineTextAlignment(.center)
                            .padding(24)
                            .background(Color.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 16))
                            .padding()
                    }
                }
            if !model.pages.isEmpty || model.saved != nil { bottom }
        }
        .foregroundColor(.white)
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .onAppear {
            let store = self.store
            let quiz = model.quiz
            model.onComplete = { student, answers, code, jpeg in
                store.addPaperScan(quiz: quiz, student: student, answers: answers, code: code, jpeg: jpeg)
            }
            model.start()
        }
        .onDisappear { model.stop() }
    }

    private var top: some View {
        HStack(spacing: 12) {
            round("xmark", "إغلاق") { dismiss() }
            VStack(alignment: .leading, spacing: 1) {
                Text(model.student.name).font(.headline).lineLimit(1).minimumScaleFactor(0.7)
                Text(place).font(.subheadline).foregroundColor(.white.opacity(0.7))
            }
            Spacer(minLength: 0)
            round(model.torchOn ? "flashlight.on.fill" : "flashlight.off.fill", "المصباح") { model.toggleTorch() }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
    }

    private func round(_ icon: String, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.headline).frame(width: 44, height: 44)
                .background(Color.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 14))
        }
        .accessibilityLabel(label)
    }

    private var bottom: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let scan = model.saved {
                let g = store.grade(scan, quiz: model.quiz)
                Text(markText(g.earned, g.possible)).font(.system(size: 32, weight: .bold).monospacedDigit())
            }
            WrongNumbers(list: model.wrongAll)
            if model.saved != nil {
                if let next {
                    Button("الطالب التالي: \(next.name)") { model.begin(next) }.buttonStyle(BigButtonStyle())
                } else {
                    Text("صُححت أوراق كل الطلاب").font(.headline)
                }
                HStack(spacing: 10) {
                    Button("أعد التصوير") { model.begin(model.student) }
                    Button("قائمة الطلاب") {
                        onList()
                        dismiss()
                    }
                }
                .buttonStyle(BigButtonStyle(quiet: true))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
    }
}

/// The wrong questions' numbers in red boxes; which of them were left blank or marked twice is said under them.
struct WrongNumbers: View {
    let list: [PaperScannerModel.Wrong]

    private func numbers(_ kind: PaperScannerModel.Wrong.Kind) -> String {
        list.filter { $0.kind == kind }.map { String($0.number) }.joined(separator: "، ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if list.isEmpty {
                Label("كل الإجابات صحيحة", systemImage: "checkmark.circle.fill").foregroundColor(Theme.greenInk)
            } else {
                Text("الأسئلة الخاطئة").font(.subheadline)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 40), spacing: 7)], alignment: .leading, spacing: 7) {
                    ForEach(list) { wrong in
                        Text("\(wrong.number)")
                            .font(.headline.monospacedDigit())
                            .frame(maxWidth: .infinity, minHeight: 32)
                            .background(Color(light: 0xC8372D, dark: 0xC8372D), in: RoundedRectangle(cornerRadius: 9))
                    }
                }
                if !numbers(.blank).isEmpty { Text("بلا إجابة: \(numbers(.blank))").font(.footnote).opacity(0.75) }
                if !numbers(.double).isEmpty { Text("أكثر من إجابة: \(numbers(.double))").font(.footnote).opacity(0.75) }
            }
        }
    }
}
