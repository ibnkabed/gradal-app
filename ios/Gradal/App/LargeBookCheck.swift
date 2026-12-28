#if DEBUG
import Foundation

/// CI only (debug builds): `-check large-book` puts a 300 MB book through the store as a teacher would, in a folder of
/// its own, and writes what it found to Documents/large-book.txt (.github/workflows/screenshots.yml reads it).
@MainActor
enum LargeBookCheck {
    private static var lines: [String] = []

    static func runIfAsked() async {
        guard ProcessInfo.processInfo.arguments.contains("large-book") else { return }
        let fm = FileManager.default
        let out = fm.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("large-book.txt")
        do { try await run() } catch { check(false, "stopped: \(error)") }
        lines.append(lines.contains { $0.hasPrefix("FAIL") } ? "FAILED" : "PASSED")
        try? lines.joined(separator: "\n").write(to: out, atomically: true, encoding: .utf8)
    }

    private static func check(_ ok: Bool, _ what: String) { lines.append((ok ? "ok   " : "FAIL ") + what) }

    /// The memory iOS counts against the app, in MB.
    private static var memory: Int {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        _ = withUnsafeMutablePointer(to: &info) { p in
            p.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return Int(info.phys_footprint / 1_000_000)
    }

    /// Runs one step while watching the memory.
    private static func step<T>(_ name: String, _ work: () async throws -> T) async rethrows -> T {
        var peak = memory
        let watch = Task { @MainActor in
            while !Task.isCancelled { peak = max(peak, memory); try? await Task.sleep(nanoseconds: 20_000_000) }
        }
        defer { watch.cancel() }
        let start = Date()
        let value = try await work()
        peak = max(peak, memory)
        check(peak < 250, String(format: "%@: %.1f s, memory %d MB at most", name, Date().timeIntervalSince(start), peak))
        return value
    }

    private static func run() async throws {
        let fm = FileManager.default
        let base = fm.temporaryDirectory.appendingPathComponent("LargeBookCheck", isDirectory: true)
        try? fm.removeItem(at: base)
        try fm.createDirectory(at: base, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: base) }
        let file = base.appendingPathComponent("Large.pdf")
        try await Task.detached { try writePDF(file, pages: 200, imageBytes: 1_500_000) }.value
        let size = try fm.attributesOfItem(atPath: file.path)[.size] as? Int ?? 0
        check(size > 290_000_000, "the book is \(size / 1_000_000) MB")

        let store = Store(folder: base.appendingPathComponent("data", isDirectory: true))
        var percents = 0
        let book = try await step("add") { try await store.addBook(from: file) { _ in percents += 1 } }
        func saved(_ id: String) -> Int { (try? fm.attributesOfItem(atPath: store.bookURL(id).path)[.size] as? Int) ?? 0 }
        check(book.pages == 200 && saved(book.id) == size && percents > 50, "kept whole: \(book.pages) pages")

        // pages divisible by 3 have text, the others are drawn
        var asked = 0, biggest = 0
        func transcribe(_ images: [Data]) -> String {
            asked += images.count
            biggest = max(biggest, images.reduce(0) { $0 + $1.count })
            return images.map { _ in "[[page]]\nA page read from its image: plants make their food by photosynthesis, using light, water and air." }.joined(separator: "\n")
        }
        func request(_ a: Int, _ b: Int) -> PaperRequest {
            PaperRequest(name: "n", subject: "", grade: "", language: "ar", classIds: [], bookId: book.id, pageFrom: a, pageTo: b, mcq: 5, tf: 0, notes: "")
        }
        let read = try await step("read 12 pages") { try await ExamMaker.sourceText(request(120, 131), store: store, progress: { _ in }) { transcribe($0) } }
        check(asked == 8 && read.note == nil, "only the pages without text are transcribed: \(asked)")
        check(biggest < 8_000_000, "a small request: \(biggest / 1000) KB")
        let own = read.text.range(of: "Page 120 "), image = read.text.range(of: "A page read from its image")
        check(own != nil && image != nil && own!.lowerBound < image!.lowerBound, "the pages stay in their order")
        _ = try await ExamMaker.sourceText(request(125, 134), store: store, progress: { _ in }) { transcribe($0) }
        check(asked == 10, "a page is never transcribed twice: \(asked)")

        // Gemini not linked: questions from the rest with a note, or none when most of the pages are missing
        let part = try await ExamMaker.sourceText(request(3, 4), store: store, progress: { _ in }) { _ in throw AIError("no Gemini") }
        check(part.note?.contains("4") == true && store.pageText(book.id, 4) == nil, "missing pages are named and read again later")
        do {
            _ = try await ExamMaker.sourceText(request(1, 5), store: store, progress: { _ in }) { _ in throw AIError("no Gemini") }
            check(false, "pages mostly unread are refused")
        } catch is AIError { check(true, "pages mostly unread are refused") }

        let backup = try await step("backup") { try await store.exportBackup() }
        store.deleteBook(book.id)
        check(saved(book.id) == 0 && store.pageText(book.id, 121) == nil, "deleted")
        try await step("restore") { try await store.restoreBackup(backup) }
        check(saved(book.id) == size && store.db.books.count == 1 && store.pageText(book.id, 121) != nil, "restored whole")
        let broken = base.appendingPathComponent("broken.zip")
        try fm.copyItem(at: backup, to: broken)
        let handle = try FileHandle(forWritingTo: broken)
        try handle.seek(toOffset: 150_000_000)
        try handle.write(contentsOf: Data(repeating: 7, count: 100))
        try handle.close()
        do {
            try await store.restoreBackup(broken)
            check(false, "a damaged backup is refused")
        } catch { check(saved(book.id) == size && store.db.books.count == 1, "a damaged backup is refused and changes nothing") }
        try? fm.removeItem(at: backup)

        // a damaged store.json is kept, never written over
        let hurt = base.appendingPathComponent("hurt", isDirectory: true)
        try fm.createDirectory(at: hurt, withIntermediateDirectories: true)
        try "{ broken".write(to: hurt.appendingPathComponent("store.json"), atomically: true, encoding: .utf8)
        let second = Store(folder: hurt)
        second.updateSettings(Settings())
        let kept = try fm.contentsOfDirectory(atPath: hurt.path).filter { $0.hasPrefix("store-damaged") }
        check(second.notice != nil && kept.count == 1, "a damaged data file is kept and the teacher told")
        try JSONSerialization.data(withJSONObject: ["books": [["id": "x", "name": "n", "pages": 1, "size": 1, "addedAt": ""], ["name": 1]]]).write(to: hurt.appendingPathComponent("store.json"))
        let third = Store(folder: hurt)
        check(third.notice != nil && third.db.books.count == 1, "one damaged book does not take the others")
    }

    /// Every page has a heavy picture; one whose number divides by 3 has real text, the others shapes only.
    nonisolated private static func writePDF(_ url: URL, pages: Int, imageBytes: Int) throws {
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let file = try FileHandle(forWritingTo: url)
        var at = 0
        var offsets: [Int] = []
        func put(_ d: Data) throws { try file.write(contentsOf: d); at += d.count }
        func object(_ dict: String, _ stream: Data? = nil) throws {
            offsets.append(at)
            try put(Data("\(offsets.count) 0 obj\n<<\(dict)\(stream.map { "/Length \($0.count)" } ?? "")>>".utf8))
            if let stream { try put(Data("\nstream\n".utf8)); try put(stream); try put(Data("\nendstream".utf8)) }
            try put(Data("\nendobj\n".utf8))
        }
        let width = 500, height = imageBytes / 3 / width
        try put(Data("%PDF-1.4\n".utf8))
        try object("/Type/Catalog/Pages 2 0 R")
        try object("/Type/Pages/Count \(pages)/Kids[" + (0..<pages).map { "\(4 + $0 * 3) 0 R" }.joined(separator: " ") + "]")
        try object("/Type/Font/Subtype/Type1/BaseFont/Helvetica")
        for p in 1...pages {
            try autoreleasepool {
                let id = 4 + (p - 1) * 3
                try object("/Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents \(id + 1) 0 R/Resources<</Font<</F1 3 0 R>>/XObject<</Im1 \(id + 2) 0 R>>>>")
                let drawn = (0..<20).map { i in
                    p % 3 == 0 ? "BT /F1 12 Tf 40 \(800 - i * 18) Td (Page \(p) line \(i): roots take in water and leaves make food from light.) Tj ET"
                        : "40 \(800 - i * 18) \(200 + i * 9) 8 re f"
                }.joined(separator: "\n")
                try object("", Data("q 400 0 0 300 90 60 cm /Im1 Do Q\n\(drawn)\n".utf8))
                var pixels = Data(count: width * height * 3)
                pixels.withUnsafeMutableBytes { arc4random_buf($0.baseAddress!, $0.count) }
                try object("/Type/XObject/Subtype/Image/Width \(width)/Height \(height)/ColorSpace/DeviceRGB/BitsPerComponent 8", pixels)
            }
        }
        let table = at
        var end = "xref\n0 \(offsets.count + 1)\n0000000000 65535 f \n"
        for o in offsets { end += String(format: "%010d 00000 n \n", o) }
        try put(Data((end + "trailer\n<</Size \(offsets.count + 1)/Root 1 0 R>>\nstartxref\n\(table)\n%%EOF\n").utf8))
        try file.close()
    }
}
#endif
