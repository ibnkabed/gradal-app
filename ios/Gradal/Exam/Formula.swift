import Foundation

/// A formula with Latin digits or letters is read from the left also inside an Arabic sentence: without this a reaction
/// A → B shows as B → A, and the point (−1, 5) with its sides swapped. A point, vector, set or matrix is one piece with its
/// commas. The arrow ← stays outside: it is written between items read from the right. Only what is drawn passes through
/// here; the stored text never changes. The Swift and Kotlin versions hold the same patterns and the same cases.
enum Formula {
    private static let piece = try! NSRegularExpression(pattern: #"(?:[(\[⟨\{](?=[^()\[\]⟨⟩\{\}]*[,،;]|[\[(])(?:[^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]|[(\[⟨\{][^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]*[)\]⟩\}])*[)\]⟩\}]|\|[^|\n\u0600-\u06ff←]*;[^|\n\u0600-\u06ff←]*\||[A-Za-z0-9½⅓⅔¼¾⅕-⅞√∛∜∫∑Σπσα∠~ℓ(\[|]|[²³¹⁰⁴-⁹₀-₉]+(?=[A-Za-z√])|[\-−+](?=[A-Za-z0-9(√]))(?:[(\[⟨\{](?=[^()\[\]⟨⟩\{\}]*[,،;]|[\[(])(?:[^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]|[(\[⟨\{][^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]*[)\]⟩\}])*[)\]⟩\}]|\|[^|\n\u0600-\u06ff←]*;[^|\n\u0600-\u06ff←]*\||[A-Za-z0-9√∛∜∫∑Σ∞πθλµμσαΩΔ∠∘≅∥→⇌~ℓ′`_)\]−+\-*×÷·=<>≤≥≠^°%/ ²³¹⁰⁴-⁹⁻⁺ⁿ₀-₉₋ₓᵢᵣᴬ½⅓⅔¼¾⅕-⅞\u200e]+|[(\[|]|(?<=[0-9])[.,:](?=[0-9]))*"#)
    private static let signs = #"[\-−+*×÷=<>≤≥≠^√∛∜∫∑Σ∠∘≅∥→⇌′`_/|⁺⁻ⁿ½⅓⅔¼¾⅕-⅞⟨\{]|[(\[].*[,،;]"#
    private static let lead = #"^(?:[ =<>≤≥≠+×÷*·^/→⇌]|[\-−]\s)+"#
    private static let trail = #"[ =<>≤≥≠+\-−*×÷·^/→⇌]+$"#
    private static let start = "\u{2066}", end = "\u{2069}", rightToLeft = "\u{200F}"

    /// The text as it is drawn, line by line: Arabic with its formulas kept whole, or a line with no Arabic read from the left.
    static func shown(_ text: String) -> String {
        text.components(separatedBy: "\n").map { line in
            if line.trimmingCharacters(in: .whitespaces).isEmpty { return line }
            // a question's own number, 1., keeps the paper's direction
            return has(#"[\u0600-\u06ff]|^[0-9]+\.$"#, line) ? rightToLeft + isolate(line) : start + line + end
        }.joined(separator: "\n")
    }

    static func isolate(_ text: String) -> String {
        var out = "", at = text.startIndex
        for m in piece.matches(in: text, range: NSRange(text.startIndex..<text.endIndex, in: text)) {
            guard let r = Range(m.range, in: text), !r.isEmpty else { continue }
            let run = String(text[r]), next = r.upperBound < text.endIndex ? String(text[r.upperBound]) : ""
            // 10 + 2م stays as written: its last number belongs to the Arabic letter
            let arabic = !has("[A-Za-z]", run) && has("[0-9]$", run) && has(#"^[\u0621-\u064a]"#, next)
            out += String(text[at..<r.lowerBound])
            out += arabic ? run : wrap(run)
            at = r.upperBound
        }
        return out + String(text[at...])
    }

    private static func wrap(_ run: String) -> String {
        var open: [String.Index] = [], cut: String.Index?
        for i in run.indices {
            if "([".contains(run[i]) { open.append(i) } else if ")]".contains(run[i]) {
                if open.isEmpty { cut = i; break }
                open.removeLast()
            }
        }
        if let c = [cut, open.first].compactMap({ $0 }).min() {       // a bracket whose partner is outside stays outside
            return wrap(String(run[..<c])) + String(run[c]) + wrap(String(run[run.index(after: c)...]))
        }
        let f = Pattern.replace(lead, in: Pattern.replace(trail, in: run, with: ""), with: "")
        guard has("[A-Za-z0-9½⅓⅔¼¾⅕-⅞]", f), has(signs, f), let r = run.range(of: f) else { return run }
        return "\(run[..<r.lowerBound])\(start)\(f)\(end)\(run[r.upperBound...])"
    }

    private static func has(_ pattern: String, _ s: String) -> Bool { s.range(of: pattern, options: .regularExpression) != nil }

    /// The lines `text` was broken into (as UTF-16 ranges), each as it is drawn: a formula broken between two lines stays a
    /// formula in both. The marks have no width and are added after the break, so nothing moves.
    static func rows(_ text: String, _ lines: [Range<Int>]) -> [String] {
        let raw = Array(text.utf16), a = start.utf16.first!, b = end.utf16.first!, r = rightToLeft.utf16.first!
        var runs: [Range<Int>] = [], arabic: Set<Int> = [], i = 0, opened = 0
        for c in shown(text).utf16 {
            if i < raw.count, c == raw[i] { i += 1 } else if c == a { opened = i } else if c == b { runs.append(opened..<i) } else if c == r { arabic.insert(i) }
        }
        return lines.map { line in
            let paragraph = (raw[..<line.lowerBound].lastIndex(of: 10) ?? -1) + 1
            var out: [UInt16] = arabic.contains(paragraph) ? [r] : [], at = line.lowerBound
            for run in runs where run.upperBound > line.lowerBound && run.lowerBound < line.upperBound {
                let from = max(run.lowerBound, line.lowerBound), to = min(run.upperBound, line.upperBound)
                out += raw[at..<from] + [a] + raw[from..<to] + [b]
                at = to
            }
            return String(decoding: out + raw[at..<line.upperBound], as: UTF16.self)
        }
    }

    /// A field holding a formula alone is written and read from the left.
    static func alone(_ text: String) -> Bool { has("[A-Za-z0-9]", text) && !has(#"[\u0600-\u06ff]"#, text) }
}
