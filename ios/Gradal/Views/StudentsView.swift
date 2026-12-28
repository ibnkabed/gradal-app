import SwiftUI
import UniformTypeIdentifiers

/// The class lists, and who needs the teacher first.
struct StudentsView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @State private var adding = false
    @State private var confirmYear = false

    private struct First: Identifiable {
        let student: PriorityStudent
        let classId: String
        var id: String { classId + student.id }
    }

    /// The first three over all the classes, the strongest signals first.
    private var first: [First] {
        let all = store.activeClasses.flatMap { cls in
            store.priorities(classId: cls.id).ranked.prefix(3).map { First(student: $0, classId: cls.id) }
        }
        return Array(SkillRules.stable(all) { $0.student.score > $1.student.score }.prefix(3))
    }

    var body: some View {
        NavigationStack {
            let first = self.first
            CardPage {
                if store.activeClasses.isEmpty {
                    VStack(spacing: 10) {
                        Image(systemName: "person.3").font(.system(size: 36)).foregroundColor(Theme.green)
                        Text("لا فصول بعد").font(.headline)
                        Text("اضغط + لتستورد قائمة نور أو تلصق الأسماء.").font(.callout).foregroundColor(Theme.muted)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 60)
                }
                if !first.isEmpty {
                    CardTitle("الأولى بالمتابعة")
                    Card {
                        ForEach(Array(first.enumerated()), id: \.element.id) { i, f in
                            if i > 0 { CardLine() }
                            NavigationLink { PriorityView(classId: f.classId) } label: {
                                CardRow(title: f.student.name, note: f.student.reasons.first ?? "") {
                                    Pill(text: ["أولًا", "ثانيًا", "ثالثًا"][i], kind: i == 0 ? .bad : .wait)
                                }
                            }
                        }
                    }
                }
                if !store.activeClasses.isEmpty {
                    CardTitle("الفصول")
                    Card {
                        ForEach(store.activeClasses) { cls in
                            if cls.id != store.activeClasses.first?.id { CardLine() }
                            NavigationLink { ClassView(classId: cls.id) } label: {
                                CardRow(title: cls.name, note: countWord(store.students(inClass: cls.id).count, studentsForms)) { Forward() }
                            }
                        }
                    }
                }
            }
            .buttonStyle(.plain)
            .navigationTitle("الطلاب")
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { adding = true } label: { Label("إضافة", systemImage: "plus") }
                }
                if !store.activeClasses.isEmpty {
                    ToolbarItem(placement: .secondaryAction) {
                        Button("ابدأ سنة دراسية جديدة", role: .destructive) { confirmYear = true }
                    }
                }
            }
            .sheet(isPresented: $adding) {
                AddClassView()
                    .environmentObject(store)
                    .environmentObject(ai)
                    .environment(\.layoutDirection, .rightToLeft)
            }
            .confirmationDialog("تُنقل كل الفصول الحالية إلى الأرشيف لتبدأ سنة جديدة؟ تبقى الأسماء في نتائج الاختبارات القديمة.",
                                isPresented: $confirmYear, titleVisibility: .visible) {
                Button("ابدأ سنة جديدة", role: .destructive) { store.startNewYear() }
                Button("إلغاء", role: .cancel) {}
            }
        }
    }
}

/// One class: its students and their numbers.
struct ClassView: View {
    let classId: String
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var confirm = false
    @State private var problem: String?

    var body: some View {
        let list = store.students(inClass: classId)
        CardPage {
            if let problem { Text(problem).foregroundColor(Theme.red) }
            Card {
                NavigationLink { PriorityView(classId: classId) } label: {
                    CardRow(title: "أولوية المتابعة", note: "من يحتاج إليك أولًا، ولماذا") { Forward() }
                }
            }
            CardTitle(countWord(list.count, studentsForms))
            Card {
                LazyVStack(spacing: 0) {
                    ForEach(list) { s in
                        if s.id != list.first?.id { CardLine() }
                        CardRow(title: s.name, lead: s.gradalId) { EmptyView() }
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .navigationTitle(store.className(classId))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .secondaryAction) {
                Button("انقل الفصل إلى الأرشيف", role: .destructive) { confirm = true }
            }
        }
        .confirmationDialog("يُنقل الفصل وطلابه إلى الأرشيف، وتبقى نتائجه القديمة؟", isPresented: $confirm, titleVisibility: .visible) {
            Button("انقل إلى الأرشيف", role: .destructive) {
                do {
                    try store.archiveClass(classId)
                    dismiss()
                } catch { problem = error.localizedDescription }
            }
            Button("إلغاء", role: .cancel) {}
        }
    }
}

/// «إضافة»: a class from Noor's file or pasted names, or one student.
private struct AddClassView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @Environment(\.dismiss) private var dismiss
    @State private var className = ""
    @State private var adding = false
    @State private var reading = false
    @State private var importing = false
    @State private var pasting = false
    @State private var message: String?
    @State private var failed = false

    var body: some View {
        NavigationStack {
            CardPage {
                Button { importing = true } label: {
                    WayRow(icon: "square.and.arrow.down", title: "ملف نور", note: "قائمة الطلاب ملف Excel أو PDF، ويعرف Gradal الفصول وحده")
                }
                Button { pasting = true } label: {
                    WayRow(icon: "doc.on.clipboard", title: "الصق الأسماء", note: "اسم في كل سطر")
                }
                Button { adding = true } label: {
                    WayRow(icon: "person.badge.plus", title: "طالب واحد", note: "إلى فصل موجود أو جديد")
                }
                TextField("اسم الفصل، إن لم يكن في الملف", text: $className).modifier(CardField())
                if reading {
                    HStack {
                        ProgressView()
                        Text("أقرأ الملف…").foregroundColor(Theme.muted)
                    }
                }
                if let message {
                    Text(message).font(.callout).foregroundColor(failed ? Theme.red : Theme.greenInk)
                }
                Text("لكل طالب رقم من ثلاث خانات يُطبع في ورقته: الأولى رقم الفصل، والباقيتان ترتيبه. والفصول تسعة على الأكثر في السنة. وملف PDF يقرؤه الذكاء الاصطناعي إن رُبط.")
                    .font(.footnote).foregroundColor(Theme.muted)
            }
            .buttonStyle(.plain)
            .disabled(reading)
            .navigationTitle("إضافة طلاب")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("تم") { dismiss() }.disabled(reading) }
            }
            .fileImporter(isPresented: $importing,
                          allowedContentTypes: [.spreadsheet, .pdf, .commaSeparatedText, .html, .plainText, .data]) { result in
                guard case .success(let url) = result else { return }
                let access = url.startAccessingSecurityScopedResource()
                defer { if access { url.stopAccessingSecurityScopedResource() } }
                guard let data = try? Data(contentsOf: url) else {
                    failed = true
                    message = "تعذّرت قراءة الملف"
                    return
                }
                if data.starts(with: Array("%PDF-".utf8)) {
                    reading = true
                    Task {
                        defer { reading = false }
                        do {
                            let summary = try await store.importStudentsPDF(data, className: className, ai: ai)
                            run { summary }
                        } catch {
                            failed = true
                            message = error.localizedDescription
                        }
                    }
                } else {
                    run { try store.importStudents(data, filename: url.lastPathComponent, className: className) }
                }
            }
            .sheet(isPresented: $adding) {
                AddStudentView { name, cls in
                    let student = try store.addStudent(name: name, className: cls)
                    failed = false
                    message = "أُضيف \(student.name) برقم \(student.gradalId)"
                }
                .environmentObject(store)
                .environment(\.layoutDirection, .rightToLeft)
            }
            .sheet(isPresented: $pasting) {
                PasteNamesView(className: className) { text, name in
                    run { try store.pasteStudents(text, className: name) }
                }
                .environment(\.layoutDirection, .rightToLeft)
            }
        }
    }

    private func run(_ action: () throws -> [RosterSummary]) {
        do {
            let summary = try action()
            failed = false
            message = summary.isEmpty ? nil : summary.map {
                "\($0.name): \(countWord($0.count, studentsForms))" + ($0.added > 0 ? "، الجدد \($0.added)" : "")
            }.joined(separator: " · ")
        } catch {
            failed = true
            message = error.localizedDescription
        }
    }
}

private struct AddStudentView: View {
    let onAdd: (String, String) throws -> Void
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var classId = ""
    @State private var newClass = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                TextField("اسم الطالب", text: $name)
                Picker("الفصل", selection: $classId) {
                    ForEach(store.activeClasses) { Text($0.name).tag($0.id) }
                    Text("فصل جديد").tag("")
                }
                if classId.isEmpty {
                    TextField("اسم الفصل الجديد", text: $newClass)
                }
                if let error {
                    Text(error).foregroundColor(.red)
                }
            }
            .themedPage()
            .navigationTitle("أضف طالبًا")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("أضف") {
                        do {
                            try onAdd(name, classId.isEmpty ? newClass : store.className(classId))
                            dismiss()
                        } catch {
                            self.error = error.localizedDescription
                        }
                    }
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear { if classId.isEmpty { classId = store.activeClasses.first?.id ?? "" } }
        }
    }
}

private struct PasteNamesView: View {
    @State var className: String
    let onAdd: (String, String) -> Void
    @State private var text = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                TextField("اسم الفصل", text: $className)
                Section("الأسماء، اسم في كل سطر") {
                    TextEditor(text: $text).frame(minHeight: 260)
                }
            }
            .themedPage()
            .navigationTitle("الصق الأسماء")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("أضف") {
                        onAdd(text, className)
                        dismiss()
                    }
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }
}
