import AudioToolbox
import AVFoundation
import SwiftUI
import UIKit

/// Grades one student's question paper with the camera: the student is picked first; each page
/// may come in any order (its barcode says which it is); while a page is in view its wrong questions are shown.
@MainActor
final class PaperScannerModel: ObservableObject {
    struct Wrong: Hashable, Identifiable {
        enum Kind { case wrong, blank, double }
        let number: Int              // the question's number, from 1
        let kind: Kind
        var id: Int { number }
    }

    struct PageResult {
        let answers: [String]
        let wrong: [Wrong]
        var image: GrayImage?        // nil while its still is on the way
    }

    /// A wrong question's number over its row on the live picture.
    struct Mark: Identifiable {
        let number: Int
        let at: CGPoint
        var id: Int { number }
    }

    @Published private(set) var outline: [CGPoint] = []
    @Published private(set) var marks: [Mark] = []
    @Published private(set) var status = ""
    @Published private(set) var pages: [Int: PageResult] = [:]
    @Published private(set) var saved: Scan?
    @Published private(set) var student: Student
    @Published var torchOn = false
    @Published private(set) var denied = false

    let quiz: Quiz
    @Published private(set) var pageCount: Int
    let camera: CameraController
    weak var previewLayer: AVCaptureVideoPreviewLayer?
    private var paper: PaperSheet             // the layout of the pages in hand
    private let target: PaperTarget
    /// Saves the whole paper once every page is read.
    var onComplete: (@MainActor (Student, [String], Int, Data?) -> Scan)?

    init(quiz: Quiz, student: Student) {
        let paper = quiz.paperSheet ?? PaperSheet(code: 0, version: 0, pages: 1, questions: [])
        self.quiz = quiz
        self.student = student
        self.paper = paper
        pageCount = max(paper.pages, 1)
        target = PaperTarget(layouts: Dictionary(quiz.paperSheets.map { sheet in
            (sheet.code, (0..<max(sheet.pages, 1)).map { n in sheet.indices(onPage: n).map { sheet.questions[$0].bubbles } })
        }, uniquingKeysWith: { _, new in new }))
        camera = CameraController(layouts: PaperLayoutStore.shared, paper: true)
        camera.onEvent = { @Sendable [weak self] event in
            guard let model = self else { return }
            Task { @MainActor in
                model.handle(event)
            }
        }
        status = waiting
    }

    func start() {
        camera.setTarget(target)
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            camera.start()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                Task { @MainActor in
                    if granted { self.camera.start() } else { self.denied = true }
                }
            }
        default:
            denied = true
        }
    }

    func stop() {
        camera.stop()
        torchOn = false
    }

    func toggleTorch() {
        torchOn.toggle()
        camera.setTorch(torchOn)
    }

    /// The next student, or the same one again.
    func begin(_ next: Student) {
        student = next
        pages = [:]
        saved = nil
        marks = []
        status = "ضع ورقة \(next.name)"
        camera.setTarget(target, afterPaper: true)
    }

    private var waiting: String {
        let left = (0..<pageCount).filter { pages[$0] == nil }
        if left.count == pageCount { return pageCount == 1 ? "وجّه الكاميرا إلى الورقة" : "وجّه الكاميرا إلى أي صفحة" }
        return left.first.map { "وجّه الكاميرا إلى الصفحة \($0 + 1)" } ?? ""
    }

    /// The page's wrong questions; a question with no key is not counted.
    private func wrong(_ read: SheetRead) -> [Wrong] {
        let key = quiz.key
        return zip(paper.indices(onPage: read.version), read.answers).compactMap { i, answer in
            let accepted = i < key.count ? key[i] : ""
            guard !accepted.isEmpty, !Grading.isCorrect(answer: answer, key: accepted) else { return nil }
            return Wrong(number: i + 1, kind: answer.isEmpty ? .blank : answer.count > 1 ? .double : .wrong)
        }
    }

    private func convert(_ p: CGPoint, _ size: CGSize) -> CGPoint? {
        guard let layer = previewLayer, size.width > 0, size.height > 0 else { return nil }
        return layer.layerPointConverted(fromCaptureDevicePoint: CGPoint(x: p.x / size.width, y: p.y / size.height))
    }

    /// Each wrong question's number on the paper's left strip, level with its bubbles.
    private func place(_ list: [Wrong], _ read: SheetRead, _ size: CGSize) -> [Mark] {
        list.compactMap { w in
            guard let y = paper.questions[w.number - 1].bubbles.first?.last else { return nil }
            let p = read.homography.apply(15.7, y)
            return convert(CGPoint(x: p.x, y: p.y), size).map { Mark(number: w.number, at: $0) }
        }
    }

    private func handle(_ event: ScanEvent) {
        switch event {
        case .nothing:
            outline = []
            marks = []
            if saved == nil { status = waiting }
        case let .seen(corners, size, _):
            outline = corners.compactMap { convert($0, size) }
            marks = []
            if saved == nil { status = "ارفع الورقة السابقة، ثم ضع ورقة \(student.name)" }
        case let .otherQuiz(corners, size):
            outline = corners.compactMap { convert($0, size) }
            marks = []
            status = "هذه ورقة اختبار آخر"
        case let .page(read, state, corners, size):
            guard saved == nil else { return }
            outline = corners.compactMap { convert($0, size) }
            switch state {
            case .looking:
                marks = []
                status = "ثبّت الجوال…"
            case .agreed:
                use(read.quizCode)
                let list = wrong(read)
                pages[read.version] = PageResult(answers: read.answers, wrong: list, image: nil)
                marks = place(list, read, size)
                UINotificationFeedbackGenerator().notificationOccurred(.success)
                status = "لحظة…"
            case .held:
                guard read.quizCode == paper.code, let page = pages[read.version] else { return }
                marks = place(page.wrong, read, size)
                if page.image != nil { status = waiting }
            }
        case let .pageDone(read, image):
            guard saved == nil, read.quizCode == paper.code, pages[read.version] != nil else { return }
            pages[read.version]?.image = image
            status = waiting
            finishIfComplete()
        case .blocked, .accepted:
            break                                    // answer sheets only (ScannerModel)
        }
    }

    /// A page printed in another layout of the same questions starts the paper again: its pages divide them differently.
    private func use(_ code: Int) {
        guard code != paper.code, let sheet = quiz.paperSheets.first(where: { $0.code == code }) else { return }
        paper = sheet
        pageCount = max(sheet.pages, 1)
        pages = [:]
    }

    private func finishIfComplete() {
        let images = (0..<pageCount).compactMap { pages[$0]?.image }
        guard images.count == pageCount else { return }
        var answers = [String](repeating: "", count: paper.questions.count)
        for n in 0..<pageCount {
            for (i, a) in zip(paper.indices(onPage: n), pages[n]?.answers ?? []) { answers[i] = a }
        }
        camera.setTarget(nil)
        saved = onComplete?(student, answers, paper.code, ReviewImage.column(images).flatMap { GrayJPEG.encode($0, quality: 0.8) })
        for n in 0..<pageCount { pages[n]?.image = nil }          // the picture is on disk now
        marks = []
        outline = []
        AudioServicesPlaySystemSound(1057)
        status = "حُفظت ورقة \(student.name)"
    }

    var wrongAll: [Wrong] { pages.values.flatMap(\.wrong).sorted { $0.number < $1.number } }
}
