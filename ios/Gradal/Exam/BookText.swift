import Foundation
import PDFKit

/// A book's pages for the question writer. The text rules (Arabic fix, readability) are in ExamRules.swift (BookRules).
/// Pages are 1-based and inclusive. PDFKit works from the file, so a large book is never held in memory.
enum BookText {
    /// 0 for a file PDFKit cannot open, or one locked by a password.
    static func pageCount(_ url: URL) -> Int {
        guard let doc = PDFDocument(url: url), !doc.isLocked else { return 0 }
        return doc.pageCount
    }

    private static func open(_ url: URL) throws -> PDFDocument {
        guard let doc = PDFDocument(url: url) else { throw BookError("تعذّر فتح ملف PDF") }
        return doc
    }

    /// The text of each of the pages a...b in the PDF's own order; empty for a page that has none.
    static func pages(_ url: URL, from a: Int, to b: Int) throws -> [String] {
        let doc = try open(url)
        try BookRules.checkRange(from: a, to: b, pages: doc.pageCount)
        return (a...b).map { p in autoreleasepool { doc.page(at: p - 1)?.string ?? "" } }
    }

    /// The pages as JPEG images, for Gemini: a known small size, however heavy the pages are in the book.
    static func images(_ url: URL, pages: [Int]) throws -> [Data] {
        let doc = try open(url)
        return try pages.map { p in
            try autoreleasepool {
                guard let page = doc.page(at: p - 1),
                      let data = page.thumbnail(of: CGSize(width: 1240, height: 1754), for: .cropBox).jpegData(compressionQuality: 0.8)
                else { throw BookError("تعذّرت قراءة صفحة \(p)") }
                return data
            }
        }
    }
}
