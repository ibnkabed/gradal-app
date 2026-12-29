import CoreGraphics
import CoreText
import Foundation

/// The self-grading question paper: the questions with a bubble at every option, so the student answers on the
/// paper itself and the camera grades it. The frame (four markers, orientation mark, barcode) comes from
/// shared/paper-layout.json; the barcode carries the paper's code and, as its version, the page (0-3). The bubbles'
/// places are returned with the PDF and kept in the quiz (PaperSheet), and the reader reads them there.
///
/// CoreGraphics and CoreText only (no UIKit), so OMRCheck composes the same pages on macOS and reads them back
/// (`OMRCheck --paper-selftest`).
enum GradedPaperPDF {
    static let maxPages = 4
    /// The text column, clear of the markers and the barcode, in page millimetres.
    static let left = 22.0, right = 188.0
    static let firstTop = 35.0, nextTop = 16.0, bottom = 283.0
    static let sizes: [CGFloat] = [11.5, 10.5, 9.5, 8.5]
    static let numberWidth = 8.5, bubbleGap = 1.6, columnGap = 3.0

    private static let k = AnswerSheetPDF.k
    private static let grey = CGColor(gray: 0.45, alpha: 1)
    private static let ring = CGColor(gray: 0.3, alpha: 1)
    private static let hair = CGColor(gray: 0.82, alpha: 1)
    private static let band = CGColor(gray: 0.9, alpha: 1)

    private struct Texts {
        let name, cls, note: String
        let letters, tf: [String]

        static func of(_ language: String) -> Texts {
            language == "ar"
                ? Texts(name: "اسم الطالب:", cls: "الفصل:", note: "ظلّل دائرة واحدة لكل سؤال تظليلًا كاملًا، وامسح الخطأ جيدًا.",
                        letters: Grading.arabicLetters, tf: ["صح", "خطأ"])
                : Texts(name: "Student's name:", cls: "Class:", note: "Fill one circle per question completely, and erase mistakes well.",
                        letters: Grading.letters, tf: ["True", "False"])
        }
    }

    // MARK: - Wrapped text

    /// Text wrapped to a width: its lines and their height, in millimetres.
    private struct Block {
        var lines: [CTLine] = []
        var pitch = 0.0
        var ascent = 0.0, descent = 0.0
        var height: Double { Double(lines.count) * pitch }
    }

    private static func block(_ text: String, size: CGFloat, bold: Bool, rtl: Bool, width: Double) -> Block {
        let font = AnswerSheetPDF.systemFont(size, bold: bold)
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): AnswerSheetPDF.ink,
            NSAttributedString.Key(kCTParagraphStyleAttributeName as String): AnswerSheetPDF.paragraphStyle(rtl: rtl),
        ]
        let string = NSAttributedString(string: text, attributes: attributes)
        let setter = CTTypesetterCreateWithAttributedString(string as CFAttributedString)
        var out = Block()
        out.pitch = Double(size) * 1.42 / Double(k)
        out.ascent = Double(CTFontGetAscent(font)) / Double(k)
        out.descent = Double(CTFontGetDescent(font)) / Double(k)
        var start = 0
        var ranges: [Range<Int>] = []
        while start < string.length {
            let n = max(1, CTTypesetterSuggestLineBreak(setter, start, width * Double(k)))
            // without the space the line breaks at, so the words start exactly at the edge
            var shown = n
            while shown > 1, let c = Unicode.Scalar((text as NSString).character(at: start + shown - 1)), CharacterSet.whitespacesAndNewlines.contains(c) { shown -= 1 }
            if rtl { ranges.append(start..<(start + shown)) } else { out.lines.append(CTTypesetterCreateLine(setter, CFRange(location: start, length: shown))) }
            start += n
        }
        // broken on the text itself, so the bubbles stay where they are; then each line with its formulas read from the left
        if rtl { out.lines = Formula.rows(text, ranges).map { CTLineCreateWithAttributedString(NSAttributedString(string: $0, attributes: attributes) as CFAttributedString) } }
        return out
    }

    /// The block with its leading edge at x (its right edge on a right-to-left paper) and its top at y.
    private static func draw(_ ctx: CGContext, _ b: Block, x: Double, y: Double, rtl: Bool) {
        for (i, line) in b.lines.enumerated() {
            let width = Double(CTLineGetTypographicBounds(line, nil, nil, nil))
            let at = rtl ? x * Double(k) - width : x * Double(k)
            let baseline = y + Double(i) * b.pitch + b.pitch / 2 + (b.ascent - b.descent) / 2
            AnswerSheetPDF.draw(line, in: ctx, at: CGPoint(x: at, y: baseline * Double(k)))
        }
    }

    // MARK: - Layout

    private struct Option {
        let text: Block
        let x: Double                // the leading edge of its cell
        let y: Double                // from the question's top
    }

    private enum Item {
        case section(Block)
        case question(index: Int, number: Int, stem: Block, options: [Option], height: Double)

        var height: Double {
            switch self {
            case .section(let b): return b.height + 5.0
            case .question(_, _, _, _, let h): return h
            }
        }
    }

    private struct Placed {
        let y: Double
        let item: Item
    }

    /// The questions at one text size, over as many pages as they need. A section's title stays with its first question.
    private static func lay(quiz: Quiz, paper: Paper, size: CGFloat, start: Double, radius r: Double) -> [[Placed]] {
        let rtl = quiz.isArabic, T = Texts.of(quiz.language)
        let dir = rtl ? -1.0 : 1.0
        let edge = rtl ? right : left
        let inner = right - left - numberWidth
        var titles: [Int: String] = [:]
        for s in quiz.sections { titles[s.from] = s.name }

        var pages: [[Placed]] = [[]]
        var y = start
        for (i, q) in paper.questions.enumerated() {
            var group: [Item] = []
            if let title = titles[i + 1], !title.isEmpty {
                group.append(.section(block(title, size: size, bold: true, rtl: rtl, width: right - left - 4)))
            }
            let stem = block(q.text, size: size, bold: true, rtl: rtl, width: inner)
            let words = q.kind == .mcq ? Array(q.options.prefix(4)) : T.tf
            let lead = 2 * r + bubbleGap
            var columns = 1
            var texts: [Block] = []
            for n in [4, 2, 1] {
                let cell = (inner - Double(n - 1) * columnGap) / Double(n)
                texts = words.map { block($0, size: size, bold: false, rtl: rtl, width: cell - lead) }
                columns = n
                if (texts.map(\.lines.count).max() ?? 0) <= (n == 4 ? 1 : n == 2 ? 2 : .max) { break }
            }
            let cell = (inner - Double(columns - 1) * columnGap) / Double(columns)
            var top = stem.height + 0.8
            var options: [Option] = []
            var row = 0
            while row * columns < texts.count {
                let part = Array(texts[(row * columns)..<min((row + 1) * columns, texts.count)])
                for (c, text) in part.enumerated() {
                    options.append(Option(text: text, x: edge + dir * (numberWidth + Double(c) * (cell + columnGap)), y: top))
                }
                top += max(part.map(\.height).max() ?? 0, 2 * r + 1.0) + 0.6
                row += 1
            }
            group.append(.question(index: i, number: i + 1, stem: stem, options: options, height: top + 2.4))
            let need = group.reduce(0) { $0 + $1.height }
            if y + need > bottom, !(pages[pages.count - 1].isEmpty) {
                pages.append([])
                y = nextTop + 10
            }
            for item in group {
                pages[pages.count - 1].append(Placed(y: y, item: item))
                y += item.height
            }
        }
        return pages
    }

    /// The paper and the places of its bubbles; nil when its questions do not fit in the pages the barcode can say.
    static func make(quiz: Quiz, paper: Paper, settings: Settings, layout: SheetLayouts, code: Int)
        -> (pdf: Data, sheet: PaperSheet)? {
        guard !paper.questions.isEmpty, paper.questions.count == quiz.questionCount else { return nil }
        let r = layout.bubbleDiameterMm / 2
        let rtl = quiz.isArabic, T = Texts.of(quiz.language)
        let title = block(quiz.name, size: 12.5, bold: true, rtl: rtl, width: right - left)
        let bodyTop = firstTop + title.height + 16.5
        let tries = sizes.map { ($0, lay(quiz: quiz, paper: paper, size: $0, start: bodyTop, radius: r)) }
        // two pages at the largest size that allows it; a longer test keeps a readable size
        guard let (size, pages) = tries.first(where: { $0.1.count <= 2 }) ?? tries.first(where: { $0.1.count <= maxPages })
        else { return nil }

        let width = CGFloat(layout.page.widthMm) * k, height = CGFloat(layout.page.heightMm) * k
        var box = CGRect(x: 0, y: 0, width: width, height: height)
        let data = NSMutableData()
        let info = [kCGPDFContextTitle as String: quiz.name, kCGPDFContextCreator as String: "Gradal"] as CFDictionary
        guard let consumer = CGDataConsumer(data: data as CFMutableData),
              let ctx = CGContext(consumer: consumer, mediaBox: &box, info) else { return nil }
        var places = [PaperSheet.Question](repeating: .init(page: 1, bubbles: []), count: paper.questions.count)
        let edge = rtl ? right : left, dir = rtl ? -1.0 : 1.0

        for (n, page) in pages.enumerated() {
            ctx.beginPDFPage(nil)
            ctx.saveGState()
            ctx.translateBy(x: 0, y: height)
            ctx.scaleBy(x: k, y: -k)
            ctx.setFillColor(AnswerSheetPDF.paper)
            ctx.fill(CGRect(x: 0, y: 0, width: layout.page.widthMm, height: layout.page.heightMm))
            frame(ctx, layout, code: code, page: n)

            var nameY = nextTop + 2.0
            if n == 0 {
                AnswerSheetPDF.header(ctx, quiz: quiz, settings: settings, layout: layout)
                let w = Double(CTLineGetTypographicBounds(title.lines[0], nil, nil, nil)) / Double(k)
                if title.lines.count == 1 {
                    draw(ctx, title, x: (left + right) / 2 + (rtl ? w / 2 : -w / 2), y: firstTop, rtl: rtl)
                } else {
                    draw(ctx, title, x: edge, y: firstTop, rtl: rtl)
                }
                nameY = firstTop + title.height + 4.0
                AnswerSheetPDF.drawText(ctx, T.note, at: CGPoint(x: edge, y: nameY + 7.6), sizeMm: 3.1,
                                        anchor: rtl ? .end : .start, color: grey, vCenter: true)
            }
            nameLine(ctx, T.name, from: edge, to: rtl ? left + 58 : right - 58, label: rtl ? 26 : 32, y: nameY, rtl: rtl)
            nameLine(ctx, T.cls, from: rtl ? left + 53 : right - 53, to: rtl ? left : right, label: 13, y: nameY, rtl: rtl)

            for placed in page {
                switch placed.item {
                case .section(let b):
                    let rect = CGRect(x: left, y: placed.y + 1.0, width: right - left, height: b.height + 1.6)
                    ctx.setFillColor(band)
                    ctx.addPath(CGPath(roundedRect: rect, cornerWidth: 1.4, cornerHeight: 1.4, transform: nil))
                    ctx.fillPath()
                    draw(ctx, b, x: edge + dir * 2, y: placed.y + 1.8, rtl: rtl)
                case .question(let index, let number, let stem, let options, let h):
                    let numberBlock = block("\(number).", size: size, bold: true, rtl: rtl, width: numberWidth)
                    draw(ctx, numberBlock, x: edge, y: placed.y, rtl: rtl)
                    draw(ctx, stem, x: edge + dir * numberWidth, y: placed.y, rtl: rtl)
                    var bubbles: [[Double]] = []
                    for (j, option) in options.enumerated() {
                        let cx = option.x + dir * r, cy = placed.y + option.y + option.text.pitch / 2
                        ctx.setStrokeColor(ring)
                        ctx.setLineWidth(0.22)
                        ctx.strokeEllipse(in: CGRect(x: cx - r, y: cy - r, width: 2 * r, height: 2 * r))
                        AnswerSheetPDF.drawText(ctx, T.letters[j], at: CGPoint(x: cx, y: cy), sizeMm: 2.2, anchor: .middle,
                                                color: AnswerSheetPDF.letter, vCenter: true)
                        draw(ctx, option.text, x: option.x + dir * (2 * r + bubbleGap), y: placed.y + option.y, rtl: rtl)
                        bubbles.append([(cx * 1000).rounded() / 1000, (cy * 1000).rounded() / 1000])
                    }
                    places[index] = .init(page: n + 1, bubbles: bubbles)
                    ctx.setStrokeColor(hair)
                    ctx.setLineWidth(0.2)
                    ctx.move(to: CGPoint(x: left, y: placed.y + h - 1.2))
                    ctx.addLine(to: CGPoint(x: right, y: placed.y + h - 1.2))
                    ctx.strokePath()
                }
            }
            if pages.count > 1 {
                AnswerSheetPDF.drawText(ctx, "\(n + 1) / \(pages.count)", at: CGPoint(x: (left + right) / 2, y: 288.5),
                                        sizeMm: 3.2, anchor: .middle, color: grey, vCenter: true)
            }
            ctx.restoreGState()
            ctx.endPDFPage()
        }
        ctx.closePDF()
        return (data as Data, PaperSheet(code: code, version: layout.version, pages: pages.count, questions: places))
    }

    /// A label and the dotted line to write on.
    private static func nameLine(_ ctx: CGContext, _ label: String, from: Double, to: Double, label w: Double, y: Double, rtl: Bool) {
        AnswerSheetPDF.drawText(ctx, label, at: CGPoint(x: from, y: y), sizeMm: 3.8, anchor: rtl ? .end : .start,
                                weight: .bold, vCenter: true)
        ctx.saveGState()
        ctx.setStrokeColor(AnswerSheetPDF.ink)
        ctx.setLineWidth(0.25)
        ctx.setLineDash(phase: 0, lengths: [0.4, 0.8])
        ctx.move(to: CGPoint(x: from + (rtl ? -w : w), y: y + 2))
        ctx.addLine(to: CGPoint(x: to, y: y + 2))
        ctx.strokePath()
        ctx.restoreGState()
    }

    private static func frame(_ ctx: CGContext, _ L: SheetLayouts, code: Int, page: Int) {
        ctx.setFillColor(AnswerSheetPDF.ink)
        func fill(_ c: [Double], _ w: Double, _ h: Double) {
            ctx.fill(CGRect(x: c[0] - w / 2, y: c[1] - h / 2, width: w, height: h))
        }
        for c in L.markers.centers { fill(c, L.markers.sizeMm, L.markers.sizeMm) }
        fill(L.orientationMark.center, L.orientationMark.sizeMm, L.orientationMark.sizeMm)
        for (bit, cell) in zip(SheetBarcode.encode(code, version: page, layout: L) ?? [], L.barcode.cells) where bit != 0 {
            fill(cell, L.barcode.cellMm[0], L.barcode.cellMm[1])
        }
    }
}
