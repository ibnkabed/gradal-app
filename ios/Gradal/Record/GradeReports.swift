import CoreGraphics
import CoreText
import Foundation

/// The three grade reports of a quiz, as .xlsx and as a PDF for printing and sharing.
enum ReportKind: String, CaseIterable, Identifiable {
    case total, sections, questions
    var id: String { rawValue }
    var title: String {
        switch self {
        case .sections: return "الأقسام"
        case .total: return "المجموع"
        case .questions: return "الأسئلة"
        }
    }
}

struct GradeReport {
    var quizName: String
    var code: Int
    var questionMax: [Double]        // per question; 0 = not counted
    var sections: [RecordSection]
    var classes: [RecordClass]

    var max: Double { questionMax.reduce(0, +) }

    /// Sections inside the quiz's questions only, in the quiz's order.
    var validSections: [RecordSection] {
        sections.filter { 1 <= $0.from && $0.from <= $0.to && $0.to <= questionMax.count }
    }

    private func part(_ v: [Double], _ s: RecordSection) -> Double { v[(s.from - 1)..<s.to].reduce(0, +) }

    /// Points per question, exactly questionMax.count long.
    private func full(_ points: [Double]) -> [Double] {
        questionMax.indices.map { $0 < points.count ? points[$0] : 0 }
    }

    /// Header row texts; a section or total column names its maximum: «القراءة (10)».
    func header(_ kind: ReportKind) -> [String] {
        let middle: [String]
        switch kind {
        case .sections: middle = validSections.map { "\($0.name) (\(XLSXWriter.number(part(questionMax, $0))))" }
        case .total: middle = []
        case .questions: middle = questionMax.indices.map { String($0 + 1) }
        }
        return ["ID", "اسم الطالب"] + middle + ["المجموع (\(XLSXWriter.number(max)))"]
    }

    /// The numbers after the name, the total last; nil = no paper (the row stays empty, never a zero).
    func values(_ kind: ReportKind, _ student: RecordStudent) -> [Double]? {
        guard let points = student.points else { return nil }
        let all = full(points)
        let total = [all.reduce(0, +)]
        switch kind {
        case .sections: return validSections.map { part(all, $0) } + total
        case .total: return total
        case .questions: return all + total
        }
    }

    // MARK: - Excel

    func workbook(_ kind: ReportKind) -> Data {
        let head = header(kind)
        let middle = head.count - 3
        let widths = [8.0, 34.0] + [Double](repeating: kind == .questions ? 5 : 16, count: middle) + [14.0]
        return XLSXWriter.workbook(classes.map { cls in
            var rows: [[XLSXCell]] = [head.enumerated().map { i, text in
                if kind == .questions, i >= 2, i < head.count - 1, let q = Double(text) { return .number(q) }
                return .text(text)
            }]
            for st in cls.students {
                var row: [XLSXCell] = []
                if let id = Int(st.gradalId) {
                    row.append(.number(Double(id)))
                } else {
                    row.append(st.gradalId.isEmpty ? .empty : .text(st.gradalId))
                }
                row.append(.text(st.name))
                if let v = values(kind, st) {
                    row += v.map { .number($0) }
                } else {
                    row += [XLSXCell](repeating: .empty, count: middle + 1)
                }
                rows.append(row)
            }
            return XLSXSheet(name: cls.name, rightToLeft: true, columnWidths: widths, defaultWidth: 13,
                             rows: rows, boldFirstRow: true)
        })
    }

    // MARK: - PDF

    private static let grid = CGColor(srgbRed: 0.6, green: 0.6, blue: 0.6, alpha: 1)
    private static let shade = CGColor(srgbRed: 0.91, green: 0.93, blue: 0.957, alpha: 1)
    private static let ink = CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 1)

    /// A4, right to left, each class on its own page (or pages); the per-question report lies on its side.
    func pdf(_ kind: ReportKind) -> Data {
        let short: CGFloat = 595.276, long: CGFloat = 841.89
        let wide = kind == .questions
        var box = CGRect(x: 0, y: 0, width: wide ? long : short, height: wide ? short : long)
        let data = NSMutableData()
        guard let consumer = CGDataConsumer(data: data as CFMutableData),
              let ctx = CGContext(consumer: consumer, mediaBox: &box, nil) else { return Data() }

        let margin: CGFloat = 36, titleHeight: CGFloat = 46, headHeight: CGFloat = 24
        let rowHeight: CGFloat = wide ? 15.5 : 21, size: CGFloat = wide ? 8 : 11
        let head = header(kind)
        let middle = head.count - 3
        let area = box.width - 2 * margin
        let idWidth: CGFloat = wide ? 28 : 44, totalWidth: CGFloat = wide ? 58 : 90
        let nameWidth: CGFloat
        if middle == 0 {
            nameWidth = area - idWidth - totalWidth
        } else {
            nameWidth = wide ? 150 : Swift.max(130, Swift.min(200, area - idWidth - totalWidth - CGFloat(middle) * 80))
        }
        let cell = middle == 0 ? 0 : (area - idWidth - totalWidth - nameWidth) / CGFloat(middle)
        let widths = [idWidth, nameWidth] + [CGFloat](repeating: cell, count: middle) + [totalWidth]
        let perPage = Swift.max(1, Int((box.height - 2 * margin - titleHeight - headHeight) / rowHeight))

        for cls in classes {
            let pages = Swift.max(1, (cls.students.count + perPage - 1) / perPage)
            for page in 0..<pages {
                ctx.beginPDFPage(nil)
                let right = box.width - margin
                let top = box.height - margin      // PDF y grows upwards
                Self.draw(ctx, quizName, in: CGRect(x: margin, y: top - 20, width: area, height: 20), size: 14, bold: true)
                let line = "\(cls.name) — \(kind.title)" + (pages > 1 ? " — \(page + 1) / \(pages)" : "")
                Self.draw(ctx, line, in: CGRect(x: margin, y: top - 40, width: area, height: 18), size: 11, bold: false)

                func row(_ texts: [String], y: CGFloat, height: CGFloat, header: Bool) {
                    var x = right
                    for (i, w) in widths.enumerated() {
                        x -= w
                        let r = CGRect(x: x, y: y, width: w, height: height)
                        if header {
                            ctx.setFillColor(Self.shade)
                            ctx.fill(r)
                        }
                        ctx.setStrokeColor(Self.grid)
                        ctx.setLineWidth(0.5)
                        ctx.stroke(r)
                        Self.draw(ctx, texts[i], in: r.insetBy(dx: 1.5, dy: 0), size: size, bold: header || i == widths.count - 1)
                    }
                }

                var y = top - titleHeight - headHeight
                row(head, y: y, height: headHeight, header: true)
                for st in cls.students.dropFirst(page * perPage).prefix(perPage) {
                    y -= rowHeight
                    let numbers = values(kind, st).map { $0.map { XLSXWriter.number($0) } }
                        ?? [String](repeating: "", count: middle) + ["—"]
                    row([st.gradalId, st.name] + numbers, y: y, height: rowHeight, header: false)
                }
                ctx.endPDFPage()
            }
        }
        ctx.closePDF()
        return data as Data
    }

    /// One line centred in the box, shrunk to its width when longer.
    private static func draw(_ ctx: CGContext, _ s: String, in r: CGRect, size: CGFloat, bold: Bool) {
        guard !s.isEmpty else { return }
        func make(_ size: CGFloat) -> (CTLine, CGFloat, CGFloat, CGFloat) {
            let font = CTFontCreateUIFontForLanguage(bold ? .emphasizedSystem : .system, size, nil)
                ?? CTFontCreateWithName((bold ? "Helvetica-Bold" : "Helvetica") as CFString, size, nil)
            let attrs: [NSAttributedString.Key: Any] = [
                NSAttributedString.Key(kCTFontAttributeName as String): font,
                NSAttributedString.Key(kCTForegroundColorAttributeName as String): ink,
            ]
            let line = CTLineCreateWithAttributedString(NSAttributedString(string: s, attributes: attrs) as CFAttributedString)
            var ascent: CGFloat = 0, descent: CGFloat = 0, leading: CGFloat = 0
            let w = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, &leading))
            return (line, w, ascent, descent)
        }
        var made = make(size)
        if made.1 > r.width { made = make(size * r.width / made.1) }
        ctx.textMatrix = .identity
        ctx.textPosition = CGPoint(x: r.midX - made.1 / 2, y: r.midY - (made.2 - made.3) / 2)
        CTLineDraw(made.0, ctx)
    }

    // MARK: - CI sample

    /// A fixed sample (OMRCheck --paper-selftest): two classes, 17 questions, Midterm sections, question 17
    /// worth 2, one student without a paper.
    static func sample() -> GradeReport {
        var worth = [Double](repeating: 1, count: 17)
        worth[16] = 2
        var some = worth
        some[0] = 0
        some[16] = 0
        return GradeReport(quizName: "اختبار الفترة", code: 4407, questionMax: worth,
                           sections: RecordSection.midtermSections, classes: [
            RecordClass(name: "أول ثانوي 1", students: [
                RecordStudent(gradalId: "101", name: "ابراهيم خالد", points: worth),
                RecordStudent(gradalId: "102", name: "احمد سعد", points: some),
                RecordStudent(gradalId: "103", name: "خالد محمد", points: nil),
            ]),
            RecordClass(name: "أول ثانوي 2", students: [
                RecordStudent(gradalId: "201", name: "سعود فهد", points: some),
                RecordStudent(gradalId: "202", name: "فيصل ناصر", points: nil),
            ]),
        ])
    }
}
