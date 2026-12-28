import SwiftUI
import UniformTypeIdentifiers

/// A test from a book in three steps: the book and its pages, the paper's parts, how the students answer; then the AI
/// writes a draft to review.
struct NewFromBookView: View {
    let onDone: (String) -> Void
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var subject = ""
    @State private var grade = ""
    @State private var language = "ar"
    @State private var bookId = ""
    @State private var pageFrom = 1
    @State private var pageTo = 10
    @State private var parts: [PaperSection] = PaperSection.defaults("ar")
    @State private var partsEdited = false
    @State private var classIds: [String] = []
    @State private var notes = ""
    @State private var answerWay = AnswerWay.both
    @State private var step = 1
    @FocusState private var typing: Bool
    @State private var picking = false
    @State private var running = false
    @State private var adding: Int?          // the percent of a book being added
    @State private var deleting: Book?
    @State private var lines: [String] = []
    @State private var error: String?

    private var book: Book? { store.db.books.first { $0.id == bookId } }

    var body: some View {
        NavigationStack {
            CardPage {
                Bar(share: Double(step) / 3).padding(.top, 4)
                switch step {
                case 1: bookStep
                case 2: partsStep
                default: waysStep
                }
                if let error { Text(error).font(.callout).foregroundColor(Theme.red) }
            }
            .disabled(running)
            .buttonStyle(.plain)
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("اختبار من كتاب")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(step == 1 ? "إلغاء" : "السابق") {
                        error = nil
                        if step == 1 { dismiss() } else { step -= 1 }
                    }
                    .disabled(running)
                }
                ToolbarItem(placement: .primaryAction) {
                    Text("\(step) من 3").font(.subheadline).foregroundColor(Theme.muted)
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("تم") { typing = false }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                BottomBar {
                    if step < 3 {
                        Button("التالي", action: next).buttonStyle(BigButtonStyle())
                    } else {
                        Button { start() } label: {
                            if running { ProgressView().tint(.white) } else { Label("اكتب الأسئلة", systemImage: "sparkles") }
                        }
                        .buttonStyle(BigButtonStyle())
                        .disabled(running || ai.linked.isEmpty)
                    }
                }
            }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.pdf]) { result in
                guard case .success(let url) = result else { return }
                error = nil
                adding = 0
                Task {
                    do {
                        let b = try await store.addBook(from: url) { if adding != nil { adding = $0 } }
                        bookId = b.id
                        pageFrom = 1
                        pageTo = min(b.pages, 10)
                    } catch {
                        self.error = error.localizedDescription
                    }
                    adding = nil
                }
            }
            .interactiveDismissDisabled(running)
            .confirmationDialog("حذف «\(deleting?.name ?? "")» من التطبيق؟", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                                titleVisibility: .visible, presenting: deleting) { b in
                Button("احذف الكتاب", role: .destructive) {
                    store.deleteBook(b.id)
                    if bookId == b.id { bookId = "" }
                }
            } message: { _ in
                Text("تبقى اختباراتك التي كُتبت منه، ويبقى ملفك الأصلي كما هو.")
            }
            .onAppear { if Demo.screen == "book", let b = store.db.books.first { bookId = b.id } }
            .onChange(of: language) { _, lang in
                if !partsEdited { parts = PaperSection.defaults(lang) }
            }
        }
    }

    // MARK: - The steps

    @ViewBuilder
    private var bookStep: some View {
        if ai.linked.isEmpty {
            Text("اربط مزوّد ذكاء اصطناعي أولًا من «الإعدادات»: Gemini مجاني ويكفي.").font(.callout).foregroundColor(Theme.amber)
        }
        CardTitle("من أي كتاب؟")
        ForEach(store.db.books) { b in
            Button {
                bookId = b.id
                pageFrom = 1
                pageTo = min(b.pages, 10)
            } label: {
                WayRow(icon: "book.closed", title: b.name, note: countWord(b.pages, pagesForms), on: bookId == b.id)
            }
            .contextMenu {
                Button("احذف الكتاب", role: .destructive) {
                    deleting = b
                }
            }
        }
        Button { picking = true } label: {
            WayRow(icon: "plus", title: "أضف كتابًا PDF", note: adding.map { "يُحفظ الكتاب كاملًا: \($0)٪" } ?? "من ملفات الجوال، مهما كان حجمه")
        }
        .disabled(adding != nil)
        if let book {
            CardTitle("الصفحات")
            HStack(spacing: 8) {
                pageField("من", $pageFrom)
                pageField("إلى", $pageTo)
            }
            Text("في الكتاب \(countWord(book.pages, pagesForms)). الأرقام كما في الملف نفسه، وثلاثون صفحة على الأكثر. والكتاب محفوظ كاملًا، ولا يُرسل إلى الذكاء الاصطناعي إلا ما تختاره.")
                .font(.footnote).foregroundColor(Theme.muted)
            Button("احذف الكتاب") { deleting = book }.font(.callout).foregroundColor(Theme.red)
        }
        CardTitle("الاختبار")
        TextField("اسم الاختبار (مثال: اختبار الوحدة الثالثة)", text: $name).focused($typing).modifier(CardField())
        HStack(spacing: 8) {
            TextField("المادة", text: $subject).focused($typing).modifier(CardField())
            TextField("الصف", text: $grade).focused($typing).modifier(CardField())
        }
        Picker("لغة الأسئلة", selection: $language) {
            Text("العربية").tag("ar")
            Text("English").tag("en")
        }
        .pickerStyle(.segmented)
        .padding(.top, 4)
    }

    private func pageField(_ label: String, _ value: Binding<Int>) -> some View {
        HStack {
            Text(label).foregroundColor(Theme.muted)
            TextField(label, value: value, format: .number.grouping(.never))
                .keyboardType(.numberPad)
                .focused($typing)
        }
        .modifier(CardField())
    }

    @ViewBuilder
    private var partsStep: some View {
        CardTitle("أقسام الورقة: " + countWord(parts.reduce(0) { $0 + $1.count }, questionsForms))
        ForEach($parts) { $part in
            Card {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        TextField("اسم القسم", text: $part.name)
                            .font(.body.weight(.semibold))
                            .focused($typing)
                            .onChange(of: part.name) { _, _ in partsEdited = true }
                        if parts.count > 1 {
                            Button {
                                parts.removeAll { $0.id == part.id }
                                partsEdited = true
                            } label: {
                                Image(systemName: "trash").foregroundColor(Theme.red).frame(width: 44, height: 36)
                            }
                            .accessibilityLabel("احذف القسم")
                        }
                    }
                    Picker("النوع", selection: $part.kind) {
                        Text("اختيار من متعدد").tag(Question.Kind.mcq)
                        Text("صح أو خطأ").tag(Question.Kind.tf)
                    }
                    .pickerStyle(.segmented)
                    Stepper("عدد الأسئلة: \(part.count)", value: $part.count, in: 1...60)
                }
                .padding(14)
            }
        }
        Button {
            parts.append(PaperSection(name: language == "ar" ? "السؤال \(ordinal(parts.count + 1))" : "Part \(parts.count + 1)",
                                      kind: .mcq, count: 5))
            partsEdited = true
        } label: {
            Label("أضف قسمًا", systemImage: "plus")
        }
        .buttonStyle(BigButtonStyle(quiet: true))
        Text("المجموع من \(SheetGeometry.minQuestions) إلى \(SheetGeometry.maxQuestions) سؤالًا.").font(.footnote).foregroundColor(Theme.muted)
        CardTitle("ملاحظة للكاتب (اختياري)")
        TextField("مثال: ركّز على المفاهيم لا على الأرقام", text: $notes, axis: .vertical)
            .focused($typing)
            .padding(.vertical, 12)
            .modifier(CardField())
    }

    @ViewBuilder
    private var waysStep: some View {
        CardTitle("كيف يجيب الطلاب؟")
        way(.questions, "doc.text", "على ورقة الأسئلة نفسها", "ورقة واحدة فيها الأسئلة والدوائر، وتختار الطالب عند التصحيح")
        way(.sheet, "circle.grid.3x3", "على ورقة إجابة منفصلة", "الجوال يعرف الطالب من ورقته")
        way(.both, "list.bullet", "الطريقتان", "تُجهَّز الورقتان وتختار عند التصحيح")
        CardTitle("الفصول")
        ClassChips(selected: $classIds)
        if running || !lines.isEmpty {
            Card {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { _, line in Text(line).font(.callout) }
                    if running { ProgressView() }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
            }
        }
    }

    private func way(_ value: AnswerWay, _ icon: String, _ title: String, _ note: String) -> some View {
        Button { answerWay = value } label: { WayRow(icon: icon, title: title, note: note, on: answerWay == value) }
    }

    private var request: PaperRequest {
        PaperRequest(name: name.trimmingCharacters(in: .whitespaces), subject: subject, grade: grade,
                     language: language, classIds: classIds, bookId: bookId, pageFrom: pageFrom, pageTo: pageTo,
                     mcq: parts.filter { $0.kind == .mcq }.reduce(0) { $0 + $1.count },
                     tf: parts.filter { $0.kind == .tf }.reduce(0) { $0 + $1.count },
                     notes: notes, sections: parts, answerWay: answerWay)
    }

    private func next() {
        typing = false
        error = nil
        if step == 1 {
            guard let book else { return error = "اختر الكتاب أولًا" }
            if name.trimmingCharacters(in: .whitespaces).isEmpty { return error = "اكتب اسم الاختبار" }
            if pageFrom < 1 || pageTo < pageFrom || pageTo > book.pages {
                return error = "الصفحات من 1 إلى \(book.pages)، والأولى قبل الأخيرة"
            }
        } else if let book {
            do { try ExamMaker.validate(request, bookPages: book.pages) } catch { return self.error = error.localizedDescription }
        }
        step += 1
    }

    /// Arabic ordinals for new parts' default names.
    private func ordinal(_ n: Int) -> String {
        let words = ["الأول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن", "التاسع", "العاشر"]
        return n <= words.count ? words[n - 1] : String(n)
    }

    /// The written questions (MCQ first, then true/false) dealt to the parts in the paper's order.
    static func assign(_ questions: [Question], to parts: [PaperSection]) -> [Question] {
        var pools: [Question.Kind: [Question]] = [.mcq: questions.filter { $0.kind == .mcq }, .tf: questions.filter { $0.kind == .tf }]
        var out: [Question] = []
        for (i, part) in parts.enumerated() {
            let take = Array((pools[part.kind] ?? []).prefix(part.count))
            pools[part.kind] = Array((pools[part.kind] ?? []).dropFirst(take.count))
            out += take.map { q in var q = q; q.section = i; return q }
        }
        return out
    }

    private func start() {
        guard let book else { return }
        let request = self.request
        error = nil
        lines = []
        do {
            try ExamMaker.validate(request, bookPages: book.pages)
        } catch {
            self.error = error.localizedDescription
            return
        }
        running = true
        Task {
            defer { running = false }
            do {
                let result = try await ExamMaker.write(request, store: store, ai: ai) { line in
                    lines.append(line)
                }
                let paper = Paper(createdAt: Stamp.now(), request: request,
                                  questions: Self.assign(result.questions, to: request.parts),
                                  providers: result.providers, quizId: nil, note: result.note)
                store.saveDraft(paper)
                onDone(paper.id)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
