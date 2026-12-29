import CoreGraphics
import Foundation

/// OMRCheck --paper-selftest: draws the self-grading question paper with GradedPaperPDF (the app's own drawing), in
/// Arabic and English, short and long, then marks random answers in pencil grey on the rendered pages and reads each page
/// back at its own places. Code, page and every answer must match, and an unmarked page must read as blank.
func paperSelfTest(layouts: SheetLayouts, outDir: URL?) -> [String] {
    var failures: [String] = []
    var rng = SelfTestRandom(seed: 0x7061_7065_72)
    let pxPerMm = 6.0
    if let outDir { try? FileManager.default.createDirectory(at: outDir, withIntermediateDirectories: true) }
    var settings = Settings()
    settings.schoolLines = ["المملكة العربية السعودية", "وزارة التعليم", "الإدارة العامة للتعليم", ""]
    settings.schoolName = "المدرسة النموذجية"
    settings.teacher = "اسم المعلم"
    settings.logoPNG = try? Data(contentsOf: URL(fileURLWithPath: "ios/Gradal/Resources/moe-logo.png"))

    let arabic: [(String, [String])] = [
        ("ما وحدة بناء جسم الكائن الحي؟", ["الخلية", "النسيج", "العضو", "الجهاز"]),
        ("أي مما يلي يصف عملية البناء الضوئي في النبات وصفًا صحيحًا كما وردت في الدرس الثاني من هذه الوحدة، مع ذكر المواد الداخلة والناتجة؟",
         ["تصنع النبتة غذاءها من الماء وثاني أكسيد الكربون", "تتنفس النبتة ليلًا فقط", "تمتص الجذور الضوء من التربة", "تتحول البذرة إلى زهرة مباشرة"]),
        ("ما ناتج ١/٢ + ١/٣؟", ["٥/٦", "٢/٥", "١/٦", "٢/٦"]),
        ("ما الغاز الناتج عن البناء الضوئي (O2 أم CO2)؟", ["الأكسجين", "ثاني أكسيد الكربون", "النيتروجين", "الهيدروجين"]),
        ("ما شحنة أيون الأمونيوم NH₄⁺ إذا كانت النقطة (−1, 5) على y = 2x + 7؟", ["(−1, 5)", "SO₄²⁻", "−2", "5 × 2"]),
        ("يتفاعل النيتروجين مع الهيدروجين لإنتاج الأمونيا وفق المعادلة الموزونة N₂(g) + 3H₂(g) ⇌ 2NH₃(g) + 92 kJ عند الاتزان، فما أثر الضغط؟",
         ["يزيد NH₃", "A → B", "12 − 5 × 2", "3/4 + 1/2"]),
    ]
    let english: [(String, [String])] = [
        ("What is the basic unit of life?", ["The cell", "The tissue", "The organ", "The system"]),
        ("Which of the following sentences best describes photosynthesis as it was explained in the second lesson of this unit?",
         ["Plants make food from water, carbon dioxide and light", "Plants breathe only at night", "Roots take light from the soil", "A seed turns into a flower at once"]),
        ("She ____ to school every day.", ["goes", "go", "going", "gone"]),
    ]

    for language in ["ar", "en"] {
        for (mcq, tf) in [(4, 1), (14, 6), (30, 10), (45, 15)] {
            let label = "\(language) \(mcq)+\(tf)"
            let bank = language == "ar" ? arabic : english
            var questions = (0..<mcq).map { i in
                Question(kind: .mcq, text: bank[i % bank.count].0, options: bank[i % bank.count].1, answer: Int(rng.next() % 4), section: 0)
            }
            questions += (0..<tf).map { i in
                Question(kind: .tf, text: language == "ar" ? "النواة تتحكم في أنشطة الخلية." : "The nucleus controls the cell.",
                         options: [], answer: i % 2, section: 1)
            }
            let request = PaperRequest(name: language == "ar" ? "اختبار الوحدة الثالثة" : "Unit 3 test", subject: "", grade: "", language: language,
                                       classIds: [], bookId: "", pageFrom: 1, pageTo: 1, mcq: mcq, tf: tf, notes: "")
            let paper = Paper(createdAt: "2026-12-28", request: request, questions: questions, providers: [], quizId: nil)
            let names = language == "ar" ? ["السؤال الأول: ظلّل دائرة الإجابة الصحيحة", "السؤال الثاني: صح أو خطأ"] : ["Choose the correct answer", "True or false"]
            var quiz = Quiz(code: 0, name: request.name, date: "2026-12-28", classIds: [], language: language,
                            key: questions.map { Grading.letters[$0.answer] },
                            sections: [QuizSection(name: names[0], from: 1, to: mcq), QuizSection(name: names[1], from: mcq + 1, to: mcq + tf)],
                            header: QuizHeader(subject: language == "ar" ? "العلوم" : "Science", title: request.name,
                                               grade: language == "ar" ? "الأول المتوسط" : "Grade 7", extra: ""))
            quiz.questionCount = questions.count
            let code = 1000 + Int(rng.next() % 9000)
            guard let made = GradedPaperPDF.make(quiz: quiz, paper: paper, settings: settings, layout: layouts, code: code) else {
                failures.append("\(label): not laid out")
                continue
            }
            let again = GradedPaperPDF.make(quiz: quiz, paper: paper, settings: settings, layout: layouts, code: code)
            if again?.sheet != made.sheet { failures.append("\(label): a second drawing moved the bubbles") }

            for n in 0..<made.sheet.pages {
                let indices = made.sheet.indices(onPage: n)
                let rows = indices.map { made.sheet.questions[$0].bubbles }
                guard let page = rasterizePage(made.pdf, n + 1, pxPerMm: pxPerMm) else {
                    failures.append("\(label) page \(n + 1): cannot rasterise")
                    continue
                }
                for (i, q) in indices.enumerated() where rows[i].count != (questions[q].kind == .mcq ? 4 : 2) {
                    failures.append("\(label): question \(q + 1) has \(rows[i].count) bubbles")
                }
                // random answers: one letter, now and then none or two
                let marks = rows.map { row -> String in
                    let roll = rng.next() % 12
                    if roll == 0 { return "" }
                    let a = Int(rng.next() % UInt64(row.count))
                    if roll == 1 { return Grading.normalized(Grading.letters[a] + Grading.letters[(a + 1) % row.count]) }
                    return Grading.letters[a]
                }
                for (kind, wanted) in [("blank", rows.map { _ in "" }), ("marked", marks)] {
                    guard let drawn = pencil(page.image, rows: rows, marks: wanted, radiusMm: layouts.bubbleDiameterMm / 2 * 0.85, pxPerMm: pxPerMm) else {
                        failures.append("\(label): no bitmap")
                        continue
                    }
                    if kind == "marked", mcq == 14 || n == 0, let outDir {
                        writePNG(drawn.image, to: outDir.appendingPathComponent("paper-\(language)-\(mcq + tf)q-\(n + 1).png"))
                    }
                    guard let located = SheetReader.locate(drawn.gray, layouts) else {
                        failures.append("\(label) page \(n + 1) \(kind): NOT FOUND by the reader")
                        continue
                    }
                    if located.code != code || located.version != n {
                        failures.append("\(label) page \(n + 1): barcode \(located.code)/\(located.version), expected \(code)/\(n)")
                    }
                    let read = SheetReader.readBubbles(drawn.gray, layouts, located, questionCount: rows.count, questionBubbles: rows)
                    if read.answers != wanted { failures.append("\(label) page \(n + 1) \(kind): read \(read.answers), marked \(wanted)") }
                }
            }
            print("\(label): \(made.sheet.pages) page(s)")
        }
    }
    if let outDir {
        let report = GradeReport.sample()
        for kind in ReportKind.allCases {
            if let page = rasterizePage(report.pdf(kind), 1, pxPerMm: 4) {
                writePNG(page.image, to: outDir.appendingPathComponent("report-\(kind.rawValue).png"))
            } else {
                failures.append("report \(kind.rawValue): cannot rasterise")
            }
        }
        if report.values(.sections, report.classes[0].students[0])?.last != report.max { failures.append("report: a full paper is not the maximum") }
    }
    return failures
}

/// Pencil marks on a rendered page, as an image and as the reader's gray picture.
private func pencil(_ image: CGImage, rows: [[[Double]]], marks: [String], radiusMm: Double, pxPerMm: Double) -> (gray: GrayImage, image: CGImage)? {
    let w = image.width, h = image.height
    guard let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                              space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
    ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
    ctx.setFillColor(CGColor(gray: 0.28, alpha: 1))
    let r = radiusMm * pxPerMm
    for (row, letters) in zip(rows, marks) {
        for (i, p) in row.enumerated() where letters.contains(Grading.letters[i]) {
            ctx.fillEllipse(in: CGRect(x: p[0] * pxPerMm - r, y: Double(h) - p[1] * pxPerMm - r, width: 2 * r, height: 2 * r))
        }
    }
    guard let out = ctx.makeImage(), let data = ctx.data else { return nil }
    let stride = ctx.bytesPerRow
    var pixels = [UInt8](repeating: 0, count: w * h)
    for y in 0..<h {
        for x in 0..<w { pixels[y * w + x] = data.load(fromByteOffset: y * stride + x, as: UInt8.self) }
    }
    return (GrayImage(width: w, height: h, pixels: pixels), out)
}
