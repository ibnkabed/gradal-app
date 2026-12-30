import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// A short list; each part opens on its own page: AI providers (a key pasted once), the school header, backup, about.
struct SettingsView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var ai: AIClient
    @State private var keys: [String: String] = [:]
    @State private var linking: String?
    @State private var aiMessage: [String: String] = [:]
    @State private var settings = Settings()
    @State private var logoItem: PhotosPickerItem?
    @State private var shared: SharedFile?
    @State private var restoring = false
    @State private var backupMessage: String?
    @State private var confirmRestore: URL?
    @State private var busy = false          // a backup is being written or restored: the books in it are large

    private var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
    }

    enum Page: Hashable { case ai, header, backup, about }
    @State private var path: [Page] = Demo.screen == "about" ? [.about] : []

    var body: some View {
        NavigationStack(path: $path) {
            CardPage {
                Card {
                    row(.ai, "الذكاء الاصطناعي", ai.linked.isEmpty ? "يكتب الأسئلة من كتابك، بمفتاح مجاني" : names) {
                        Pill(text: ai.linked.isEmpty ? "لم يُربط" : "مربوط", kind: ai.linked.isEmpty ? .wait : .good)
                    }
                    CardLine()
                    row(.header, "رأس الورقة", "المدرسة والمعلم والشعار") { Forward() }
                    CardLine()
                    row(.backup, "النسخ الاحتياطي", "بياناتك في هذا الجوال وحده") { Forward() }
                    CardLine()
                    Button { UIApplication.shared.open(Support.url) } label: { CardRow(title: "الدعم الفني", note: "بلّغ عن مشكلة أو اسأل سؤالًا") { Forward() } }
                    CardLine()
                    row(.about, "عن التطبيق", "الإصدار \(appVersion)") { Forward() }
                }
            }
            .buttonStyle(.plain)
            .navigationTitle("الإعدادات")
            .navigationDestination(for: Page.self) { page in
                Form {
                    switch page {
                    case .ai: aiPart
                    case .header: headerPart
                    case .backup: backupPart
                    case .about: aboutPart
                    }
                }
                .themedPage()
                .navigationTitle(title(page))
                .navigationBarTitleDisplayMode(.inline)
                .fileImporter(isPresented: $restoring, allowedContentTypes: [.zip]) { result in
                    if case .success(let url) = result { confirmRestore = url }
                }
            }
            .onAppear { settings = store.db.settings }
        }
        .onChange(of: logoItem) { _, item in
            guard let item else { return }
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data) {
                    settings.logoPNG = Self.shrink(img)
                }
            }
        }
        .sheet(item: $shared) { file in
            ShareSheet(items: [file.url])
        }
        .confirmationDialog("تحل النسخة الاحتياطية محل كل بياناتك الحالية؟",
                            isPresented: Binding(get: { confirmRestore != nil }, set: { if !$0 { confirmRestore = nil } }),
                            titleVisibility: .visible) {
            Button("استعدها", role: .destructive) {
                if let url = confirmRestore {
                    backup("تُستعاد النسخة الاحتياطية…") {
                        try await store.restoreBackup(url)
                        settings = store.db.settings
                        return "استُعيدت النسخة الاحتياطية."
                    }
                }
                confirmRestore = nil
            }
            Button("إلغاء", role: .cancel) { confirmRestore = nil }
        }
    }

    private func backup(_ what: String, _ work: @escaping @MainActor () async throws -> String?) {
        if busy { return }
        busy = true
        backupMessage = what
        Task {
            do { backupMessage = try await work() } catch { backupMessage = error.localizedDescription }
            busy = false
        }
    }

    /// The linked providers' names.
    private var names: String {
        AIProviders.all.filter { p in ai.linked.contains { $0.id == p.id } }.map(\.name).joined(separator: "، ")
    }

    private func title(_ page: Page) -> String {
        switch page {
        case .ai: return "الذكاء الاصطناعي"
        case .header: return "رأس الورقة"
        case .backup: return "النسخ الاحتياطي"
        case .about: return "عن التطبيق"
        }
    }

    private func row<End: View>(_ page: Page, _ title: String, _ note: String, @ViewBuilder _ end: () -> End) -> some View {
        NavigationLink(value: page) { CardRow(title: title, note: note, end: end) }
    }

    private var aiPart: some View {
        Section {
            ForEach(AIProviders.all, id: \.id) { p in
                provider(p)
            }
        } footer: {
            Text("يكتب الأسئلة من كتابك. افتح صفحة المفتاح، وأنشئ مفتاحًا مجانيًا، ثم الصقه هنا. يكفي واحد، وربط اثنين يجعل الثاني يراجع ما كتبه الأول. والمفاتيح تبقى في هذا الجوال.")
        }
    }

    private var headerPart: some View {
        Section {
            ForEach(0..<4, id: \.self) { i in
                TextField("سطر \(i + 1) من رأس الورقة", text: lineBinding(i))
            }
            TextField("اسم المدرسة", text: $settings.schoolName)
            TextField("اسم المعلم (اختياري)", text: $settings.teacher)
            if settings.logoPNG == nil {
                Toggle("شعار وزارة التعليم", isOn: $settings.ministryLogo)
            }
            HStack {
                if let data = settings.logoPNG, let img = UIImage(data: data) {
                    Image(uiImage: img).resizable().scaledToFit().frame(height: 40)
                }
                PhotosPicker(selection: $logoItem, matching: .images) {
                    Text(settings.logoPNG == nil ? "اختر شعارًا (اختياري)" : "غيّر الشعار")
                }
                if settings.logoPNG != nil {
                    Spacer()
                    Button("أزله", role: .destructive) { settings.logoPNG = nil }
                        .buttonStyle(.borderless)
                }
            }
            if settings != store.db.settings {
                Button("احفظ رأس الورقة") { store.updateSettings(settings) }
            }
        } footer: {
            Text("يُطبع أعلى ورقة الأسئلة وورقة الإجابة. في الاختبار العربي: أسطر الوزارة يمينًا، والشعار في الوسط، والمدرسة والمادة والصف والمعلم يسارًا. وفي الإنجليزي: الأسطر يمينًا وبيانات الاختبار يسارًا.")
        }
    }

    private var backupPart: some View {
        Section {
            Button {
                backup("تُجهَّز النسخة الاحتياطية…") {
                    shared = SharedFile(url: try await store.exportBackup())
                    return nil
                }
            } label: {
                Label("انسخ بياناتك احتياطًا", systemImage: "externaldrive.badge.icloud")
            }
            Button {
                restoring = true
            } label: {
                Label("استعد نسخة احتياطية", systemImage: "arrow.counterclockwise")
            }
            if let backupMessage {
                HStack(spacing: 8) {
                    if busy { ProgressView() }
                    Text(backupMessage).font(.callout)
                }
            }
        } footer: {
            Text("كل بياناتك في هذا الجوال وحده: الكتب والاختبارات والطلاب والأوراق الممسوحة. احفظ نسخة في «الملفات» أو iCloud Drive من حين لآخر.")
        }
    }

    private var aboutPart: some View {
        Section {
            LabeledContent("النسخة", value: appVersion)
            Link("Gradal على GitHub", destination: URL(string: "https://github.com/ibnkabed/gradal-app")!)
            Text("مجاني ومفتوح المصدر. يكتب الاختبار من كتابك بالذكاء الاصطناعي، ويطبع أوراقه، ويصححها بالكاميرا.")
                .font(.footnote)
                .foregroundColor(.secondary)
            Text("Copyright (c) 2026 IbnKabed")
                .font(.footnote)
                .foregroundColor(.secondary)
                .environment(\.layoutDirection, .leftToRight)
        }
    }

    @ViewBuilder
    private func provider(_ p: AIProvider) -> some View {
        let mine = ai.linked.first { $0.id == p.id }
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(p.name).font(.headline)
                Text(p.free ? "مجاني" : "رخيص")
                    .font(.caption.bold())
                    .padding(.horizontal, 8)
                    .padding(.vertical, 2)
                    .background(Capsule().fill(p.free ? Color.green.opacity(0.15) : Color.orange.opacity(0.15)))
                Spacer()
                if mine != nil {
                    Image(systemName: "checkmark.seal.fill").foregroundColor(.green)
                }
            }
            Text(p.note).font(.footnote).foregroundColor(.secondary)
            if let mine {
                Text("النموذج: \(mine.model)").font(.caption).foregroundColor(.secondary)
                if let err = mine.lastError {
                    Text("آخر خطأ: \(err)").font(.caption).foregroundColor(.red)
                }
                Button("ألغِ الربط", role: .destructive) { ai.unlink(p.id) }
                    .buttonStyle(.borderless)
            } else {
                Link(destination: p.keyURL) {
                    Label("افتح صفحة المفتاح", systemImage: "safari")
                }
                .buttonStyle(.borderless)
                HStack {
                    SecureField("الصق المفتاح هنا", text: Binding(get: { keys[p.id] ?? "" }, set: { keys[p.id] = $0 }))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if linking == p.id {
                        ProgressView()
                    } else {
                        Button("اربط") { link(p.id) }
                            .buttonStyle(.borderless)
                            .disabled((keys[p.id] ?? "").trimmingCharacters(in: .whitespaces).isEmpty || linking != nil)
                    }
                }
            }
            if let msg = aiMessage[p.id] {
                Text(msg).font(.caption).foregroundColor(msg.hasPrefix("رُبط") ? .green : .red)
            }
        }
        .padding(.vertical, 4)
    }

    private func link(_ id: String) {
        linking = id
        aiMessage[id] = nil
        Task {
            defer { linking = nil }
            do {
                let model = try await ai.link(id, key: keys[id] ?? "")
                keys[id] = nil
                aiMessage[id] = "رُبط بنجاح، والنموذج المختار \(model)"
            } catch {
                aiMessage[id] = error.localizedDescription
            }
        }
    }

    private func lineBinding(_ i: Int) -> Binding<String> {
        Binding(get: { i < settings.schoolLines.count ? settings.schoolLines[i] : "" },
                set: { value in
                    while settings.schoolLines.count <= i { settings.schoolLines.append("") }
                    settings.schoolLines[i] = value
                })
    }

    /// The logo printed 30 mm wide: 600 px is plenty, and keeps the saved data small.
    private static func shrink(_ image: UIImage) -> Data? {
        let maxSide: CGFloat = 600
        let scale = min(1, maxSide / max(image.size.width, image.size.height))
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }.pngData()
    }
}
