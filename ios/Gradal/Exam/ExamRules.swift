import Foundation

/// The question writer's pure rules (port of reference/exam_maker.py and the text part of reference/books.py):
/// prompts, JSON parsing, the local checks on each question, the answer-letter balance and the Arabic text fix.
/// Foundation only, so it is also compiled into OMRCheck (`--exam-selftest`). The steps that talk to the
/// providers and read the PDF are in ExamMaker.swift and BookText.swift.

/// A message for the teacher, in Arabic.
struct ExamError: LocalizedError, Equatable {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// A message for the teacher about the book or its pages, in Arabic.
struct BookError: LocalizedError, Equatable {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

// MARK: - Book text

enum BookRules {
    /// Pages per exam: enough for a unit, small enough for every provider.
    static let maxPages = 30
    static let minCharsPerPage = 120
    static let commonArabic: Set<String> = ["في", "من", "على", "إلى", "الى", "عن", "أن", "ان", "التي", "الذي",
                                            "هذا", "هذه", "مع", "كان", "لا", "ما", "هو", "هي"]

    /// Pages a...b (1-based) of a book of `pages` pages; reference/books.py _check_range.
    @discardableResult
    static func checkRange(from a: Int, to b: Int, pages: Int) throws -> (from: Int, to: Int) {
        guard 1 <= a, a <= b, b <= pages else {
            throw BookError("الصفحات من 1 إلى \(pages)، والأولى قبل الأخيرة")
        }
        if b - a + 1 > maxPages {
            throw BookError("اختر \(maxPages) صفحة على الأكثر للاختبار الواحد")
        }
        return (a, b)
    }

    static func isArabic(_ u: Unicode.Scalar) -> Bool { (0x0600...0x06FF).contains(u.value) }

    /// Presentation forms -> letters (NFKC); lines stored backwards (visual order) -> turned around, but only
    /// when the reversed common words clearly outnumber the forward ones.
    static func fixArabic(_ raw: String) -> String {
        var text = raw.precomposedStringWithCompatibilityMapping
        var words: [String] = []
        var word = String.UnicodeScalarView()
        for u in text.unicodeScalars {
            if isArabic(u) {
                word.append(u)
            } else if !word.isEmpty {
                words.append(String(word))
                word = String.UnicodeScalarView()
            }
        }
        if !word.isEmpty { words.append(String(word)) }
        let forward = words.filter { commonArabic.contains($0) }.count
        let backward = words.filter { commonArabic.contains(reversed($0)) }.count
        if backward > forward * 2 && backward >= 3 {
            text = text.split(omittingEmptySubsequences: false, whereSeparator: { $0.isNewline })
                .map { reversed(String($0)) }
                .joined(separator: "\n")
        }
        return text
    }

    /// Code point order reversed (Python's s[::-1]).
    static func reversed(_ s: String) -> String {
        String(String.UnicodeScalarView(s.unicodeScalars.reversed()))
    }

    /// The pages' joined text as the AI gets it: Arabic fixed, blank runs and spaces squeezed, trimmed.
    static func tidy(_ raw: String) -> String {
        var text = raw
        if text.unicodeScalars.contains(where: isArabic) {
            text = fixArabic(text)
        }
        text = Pattern.replace(#"\n{3,}"#, in: text, with: "\n\n")
        text = Pattern.replace(#"[ \t]+"#, in: text, with: " ")
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Under this a page holds nothing to ask about: a page number, a running title.
    static let emptyPage = 40
    /// Page images sent to Gemini in one call.
    static let imagesPerCall = 10

    /// Which of the pages (by index) have almost no text of their own: scanned, or drawn as shapes. Judged page
    /// by page, because one full page would hide many empty ones in the whole range.
    static func unreadPages(_ pages: [String]) -> [Int] {
        pages.indices.filter { tidy(pages[$0]).unicodeScalars.count < minCharsPerPage }
    }

    /// Page numbers as the teacher reads them: «20–23، 27».
    static func pageList(_ pages: [Int]) -> String {
        var runs: [(Int, Int)] = []
        for p in pages.sorted() {
            if let last = runs.last, last.1 == p - 1 { runs[runs.count - 1].1 = p } else { runs.append((p, p)) }
        }
        return runs.map { $0.0 == $0.1 ? "\($0.0)" : "\($0.0)–\($0.1)" }.joined(separator: "، ")
    }
}

// MARK: - Questions

enum ExamMaker {
    static let maxText = 60000
    /// Questions asked for in one call. With a skill and the reasons a question takes about 300 tokens, so twelve stay
    /// under the 4096 a free model may stop at; a 60-question test is written in five calls.
    static let perCall = 12
    static let extraCalls = 2
    static let minQuestions = 5
    static let maxQuestions = 60

    static let sectionNames: [String: [Question.Kind: String]] = [
        "ar": [.mcq: "اختيار من متعدد", .tf: "صح أو خطأ"],
        "en": [.mcq: "Multiple Choice", .tf: "True or False"],
    ]

    static let pageMark = "[[page]]"
    static let transcribePrompt = "Each image is one page of a book. Transcribe all the text of every page faithfully, in its original language "
        + "and reading order, in the order of the images. Before each page write a line holding only \(pageMark), even when the page has no text. "
        + "Plain text only, no commentary."

    /// The transcription of `count` page images, one text each; nil when the marks do not match the pages.
    static func splitPages(_ reply: String, count: Int) -> [String]? {
        let parts = reply.components(separatedBy: pageMark).dropFirst().map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        return parts.count == count ? parts : nil
    }

    private static let banned = #"(all of the above|none of the above|جميع ما سبق|كل ما سبق|لا شيء مما سبق|جميع الإجابات)"#

    private static let outline = #"(وفق|حسب)[ًا]*\s+ل?(ل|ال)?(فهرس|جدول\s+المحتويات|محتويات\s+(الكتاب|الوحدة|الفصل))|(ورد|جاء|ذكر|يظهر|المذكور|الوارد)\S*\s+في\s+(ال)?فهرس"#
        + #"|(عنوان|موضوع)\s+(هذا\s+|هذه\s+)?(الدرس|الوحدة|الفصل|الباب)(?!\w|\s+(الوطنية|العربية|الإسلامية))"#
        + #"|(الدرس|الوحدة|الفصل|الباب)\s+(الأولى?|الاولى?|الثانية?|الثالثة?|الرابعة?|الخامسة?|السادسة?|السابعة?|الثامنة?|التاسعة?|العاشرة?|\d+)(?!\w)\s+((في|من)\s+(الدرس|الوحدة|الفصل|الباب|الكتاب|المقرر|المنهج|الجزء)|[يت]تناول|عنوان|بعنوان)"#
        + #"|(اسم|[يت]تناول(ه|ها)?|[يت]تحدث\s+(عنه|عنها))\s+(الدرس|الوحدة|الفصل|الباب)\s+(الأولى?|الاولى?|الثانية?|الثالثة?|الرابعة?|الخامسة?|السادسة?|السابعة?|الثامنة?|التاسعة?|العاشرة?|\d+)(?!\w)"#
        + #"|عدد\s+(دروس|وحدات|فصول|أبواب)\s+(هذا\s+|هذه\s+)?(الكتاب|الوحدة|الفصل|الباب|المقرر|المنهج)(?!\w)|كم\s+درس[ًا]*\s|في\s+أي\s+(درس|صفحة)(?!\w)"#
        + #"|\b(according\s+to|per|listed\s+in|shown\s+in)\s+the\s+table\s+of\s+contents\b|\b(title|topic)\s+of\s+(the\s+|this\s+)?((first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\s+)?(unit|lesson|chapter)\b"#
        + #"|\bname\s+of\s+(the\s+)?((first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\s+(unit|lesson|chapter)|(unit|lesson|chapter)\s+\d+)\b|\bwhich\s+(lesson|chapter|page)\b|\bhow\s+many\s+(lessons|chapters)\b"#

    /// Whether a stem asks about the book's outline (its contents page, the names or order of its units), not its subject.
    static func asksOutline(_ text: String) -> Bool {
        Pattern.firstMatch(outline, in: text, options: [.caseInsensitive]) != nil
    }

    // MARK: prompts

    static func systemPrompt(_ language: String) -> String {
        if language == "ar" {
            return "أنت معلم سعودي خبير يكتب أسئلة اختبار مدرسي من صفحات الكتاب المعطاة فقط، بالعربية الفصحى السليمة. "
                + "القواعد: كل سؤال يُجاب من النص وحده؛ اسأل عن المادة العلمية نفسها لا عن الكتاب: لا تسأل عن الفهرس ولا عن أسماء الوحدات والفصول والدروس أو موضوعاتها أو ترتيبها أو عددها، ولا عن الغلاف أو المؤلفين أو قائمة الأهداف، وتجاهل هذه الأجزاء إن وردت في النص؛ لا تكرار في المعنى؛ عبارة السؤال قصيرة وواضحة (لا تتجاوز 150 حرفًا)؛ "
                + "في الاختيار من متعدد أربعة بدائل مختلفة ومعقولة وقصيرة، واحد منها فقط صحيح، ولا «جميع ما سبق» ولا «لا شيء مما سبق»؛ "
                + "في الصح والخطأ عبارة واحدة صحيحة تمامًا أو خاطئة تمامًا بحسب النص، بلا نفي مزدوج؛ "
                + "لكل سؤال skill: اسم قصير للمهارة التي يقيسها (كلمتان إلى خمس)، ومهارات الاختبار كله من 3 إلى 6 تتكرر بالكلمات نفسها حرفيًا؛ "
                + "وفي الاختيار من متعدد why: لكل بديل خاطئ الفهم الخاطئ الذي يجعل الطالب يختاره في عشر كلمات على الأكثر، بلا ذكر حرف البديل أو رقمه، "
                + "وبالكلمات نفسها إن تكرر الخطأ نفسه في سؤال آخر، ونص فارغ للبديل الصحيح. "
                + "أعد JSON فقط بهذا الشكل: "
                + #"{"questions":[{"type":"mcq","text":"...","options":["...","...","...","..."],"answer":0,"skill":"...","why":["","...","...","..."]},"#
                + #"{"type":"tf","text":"...","answer":true,"skill":"..."}]} حيث answer في الاختيار رقم البديل الصحيح من 0 إلى 3، "#
                + "وعناصر why بترتيب البدائل."
        }
        return "You are an experienced school teacher writing a classroom test only from the given textbook pages, in "
            + "clear correct English. Rules: every question is answerable from the text alone; ask about the subject itself, never about the book: nothing on the table of contents, the names, topics, order or number of units, chapters and lessons, the cover, the authors or the list of objectives, and ignore those parts of the text; no two questions test the same "
            + "point; stems are short and clear (max 150 characters); multiple choice has four different, plausible, short "
            + "options with exactly one correct, never 'all/none of the above'; true/false statements are fully true or "
            + "fully false according to the text, no double negatives; every question has a skill: a short name (two to five "
            + "words) of the skill it measures, with 3 to 6 skills for the whole test, repeated word for word; multiple choice also "
            + "has why: for each wrong option the misunderstanding that leads a student to choose it, ten words at most, never naming "
            + "an option's letter or number, in the same words when another question has the same mistake, and an empty text for the "
            + "correct option. Return JSON only, shaped: "
            + #"{"questions":[{"type":"mcq","text":"...","options":["...","...","...","..."],"answer":0,"skill":"...","why":["","...","...","..."]},"#
            + #"{"type":"tf","text":"...","answer":true,"skill":"..."}]} where a multiple-choice answer is the index 0-3 of the correct "#
            + "option and why follows the order of the options."
    }

    /// What one call asks for out of what is still missing: at most `perCall`, multiple choice first.
    static func batch(_ missing: [Question.Kind: Int]) -> [Question.Kind: Int] {
        let mcq = min(max(missing[.mcq] ?? 0, 0), perCall)
        return [.mcq: mcq, .tf: min(max(missing[.tf] ?? 0, 0), perCall - mcq)]
    }

    /// The most calls a test of this many questions may take.
    static func calls(_ total: Int) -> Int { (total + perCall - 1) / perCall + extraCalls }

    /// `need`: how many of each kind to write now; `avoid`: the stems already written (at most 60 are listed);
    /// `skills` and `mistakes`: the names already used, to be used again as they are.
    static func userPrompt(_ request: PaperRequest, text: String, need: [Question.Kind: Int], avoid: [String],
                           skills: [String] = [], mistakes: [String] = []) -> String {
        let ar = request.language == "ar"
        var asks: [String] = []
        let mcq = need[.mcq] ?? 0, tf = need[.tf] ?? 0
        if mcq != 0 { asks.append("\(mcq) " + (ar ? "سؤال اختيار من متعدد" : "multiple-choice questions")) }
        if tf != 0 { asks.append("\(tf) " + (ar ? "عبارة صح أو خطأ" : "true/false statements")) }
        let subject = request.subject.isEmpty ? "-" : request.subject
        let grade = request.grade.isEmpty ? "-" : request.grade
        var head = ar
            ? "المادة: \(subject). الصف: \(grade). اكتب " + asks.joined(separator: " و") + "، موزعة على النص كله."
            : "Subject: \(subject). Grade: \(grade). Write " + asks.joined(separator: " and ") + ", spread over the whole text."
        if !request.notes.isEmpty {
            head += (ar ? "\nملاحظة المعلم: " : "\nTeacher's note: ") + request.notes
        }
        if !avoid.isEmpty {
            head += (ar ? "\nلا تكرر هذه الأسئلة الموجودة:\n" : "\nDo not repeat these existing questions:\n")
                + avoid.prefix(60).map { "- \($0)" }.joined(separator: "\n")
        }
        if !skills.isEmpty {
            head += (ar ? "\nالمهارات المستعملة في هذا الاختبار، فاستعمل أسماءها حرفيًا ولا تتجاوز 6 مهارات للاختبار كله: "
                        : "\nSkills already used in this test; use these names word for word, and at most 6 skills in the whole test: ")
                + skills.joined(separator: ar ? "؛ " : "; ")
        }
        if !mistakes.isEmpty {
            head += (ar ? "\nأخطاء كُتبت من قبل، فإن تكرر أحدها فاكتبه بكلماته نفسها:\n"
                        : "\nMistakes already described; when one comes again, use the same words:\n")
                + mistakes.prefix(60).map { "- \($0)" }.joined(separator: "\n")
        }
        return head + (ar ? "\n\nنص الصفحات:\n" : "\n\nThe pages:\n") + text
    }

    // MARK: a text longer than a provider takes

    /// What comes before the pages' text in the prompts, and what tells the model that it reads excerpts.
    private static let cutAr = "(هذه مقتطفات من النص كله لطوله، فلا تعدّ غياب معلومة عنها خطأ)\n"
    private static let cutEn = "(These are excerpts of a longer text; do not count a missing detail as a mistake.)\n"
    private static let textMarks = [("\n\nنص الصفحات:\n", cutAr), ("\n\nThe pages:\n", cutEn), ("\n\nالنص:\n", cutAr), ("\n\nThe text:\n", cutEn)]
    static let smallestText = 2500
    private static let excerpt = 1500

    private static func textStart(_ messages: [[String: String]]) -> (at: String.Index, cut: String)? {
        guard let user = messages.last?["content"] else { return nil }
        for (mark, cut) in textMarks { if let r = user.range(of: mark) { return (r.upperBound, cut) } }
        return nil
    }

    /// The length of the pages' text in a prompt; 0 when it carries none.
    static func textLength(_ messages: [[String: String]]) -> Int {
        guard let user = messages.last?["content"], let start = textStart(messages) else { return 0 }
        return user[start.at...].unicodeScalars.count
    }

    /// The prompt with excerpts from the whole text, at most `limit` characters, for a provider that takes no more.
    static func shorten<G: RandomNumberGenerator>(_ messages: [[String: String]], to limit: Int, using rng: inout G) -> [[String: String]] {
        guard var last = messages.last, let user = last["content"], let start = textStart(messages),
              textLength(messages) > limit else { return messages }
        last["content"] = user[..<start.at] + start.cut
            + excerpts(String(user[start.at...]), limit: limit, using: &rng)
        return messages.dropLast() + [last]
    }

    /// Pieces taken evenly from the whole text, each at a random place of its share, so another call sees others.
    static func excerpts<G: RandomNumberGenerator>(_ text: String, limit: Int, using rng: inout G) -> String {
        let all = Array(text.unicodeScalars)
        if all.count <= limit { return text }
        let n = max(limit / excerpt, 1)
        let size = limit / n, share = all.count / n
        return (0..<n).map { i -> String in
            let at = i * share + Int.random(in: 0...(share - size), using: &rng)
            return String(String.UnicodeScalarView(all[at..<(at + size)]))
        }.joined(separator: "\n…\n")
    }

    /// The second provider's review: it lists the faulty questions by number (1-based).
    static func reviewMessages(_ request: PaperRequest, text: String, items: [Question]) -> [[String: String]] {
        let ar = request.language == "ar"
        let system = ar
            ? "أنت مراجع أسئلة دقيق. افحص كل سؤال على النص: هل الإجابة المعلّمة صحيحة يقينًا من النص؟ هل يوجد بديل آخر صحيح أيضًا؟ "
                + #"هل اللغة سليمة والسؤال واضح؟ هل يسأل عن المادة العلمية نفسها لا عن فهرس الكتاب أو أسماء وحداته ودروسه؟ أعد JSON فقط: {"bad":[{"n":رقم,"why":"السبب"}]} ولا تذكر السليم."#
            : "You are a strict question reviewer. Check each question against the text: is the marked answer certainly "
                + "correct from the text? Is another option also correct? Is the language correct and the stem clear? Does it ask about the subject itself, not about the table of contents or the names of units and lessons? Return JSON "
                + #"only: {"bad":[{"n":number,"why":"reason"}]} listing only the faulty ones."#
        let user = (ar ? "الأسئلة:\n" : "Questions:\n") + shownJSON(items)
            + (ar ? "\n\nالنص:\n" : "\n\nThe text:\n") + text
        return [["role": "system", "content": system], ["role": "user", "content": user]]
    }

    /// The questions as Python's json.dumps(..., ensure_ascii=False) writes them, keys in the reference's order
    /// (n, type, text, options, answer; true/false has no options and a true/false answer).
    static func shownJSON(_ items: [Question]) -> String {
        let parts = items.enumerated().map { pair -> String in
            let i = pair.offset, q = pair.element
            var s = "{\"n\": \(i + 1), \"type\": \(jsonString(q.kind.rawValue)), \"text\": \(jsonString(q.text))"
            if q.kind == .mcq {
                s += ", \"options\": [" + q.options.map(jsonString).joined(separator: ", ") + "]"
                s += ", \"answer\": \(q.answer)"
            } else {
                s += ", \"answer\": " + (q.answer == 0 ? "true" : "false")
            }
            return s + "}"
        }
        return "[" + parts.joined(separator: ", ") + "]"
    }

    static func jsonString(_ s: String) -> String {
        var out = "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            case "\u{08}": out += "\\b"
            case "\u{0C}": out += "\\f"
            default:
                if u.value < 0x20 {
                    out += String(format: "\\u%04x", u.value)
                } else {
                    out.unicodeScalars.append(u)
                }
            }
        }
        return out + "\""
    }

    // MARK: parsing and checks

    /// The provider's reply as a JSON object: ``` fences removed; else the outermost {...}; else empty.
    static func parseJSON(_ reply: String) -> [String: Any] {
        var t = reply.trimmingCharacters(in: .whitespacesAndNewlines)
        t = Pattern.replace(#"^```(?:json)?\s*|\s*```$"#, in: t, with: "")
        if let obj = try? JSONSerialization.jsonObject(with: Data(t.utf8)) {
            return obj as? [String: Any] ?? [:]
        }
        if let m = Pattern.firstMatch(#"\{.*\}"#, in: t, options: [.dotMatchesLineSeparators]),
           let obj = try? JSONSerialization.jsonObject(with: Data(m.utf8)) as? [String: Any] {
            return obj
        }
        return [:]
    }

    /// The questions of a writing reply. A reply cut short (a model's output limit) still gives its complete ones.
    static func questionList(_ reply: String) -> [Any] {
        if let list = parseJSON(reply)["questions"] as? [Any] { return list }
        guard let start = reply.range(of: "[") else { return [] }
        var out: [Any] = []
        var depth = 0, inText = false, escaped = false
        var from = reply.startIndex
        var i = start.upperBound
        while i < reply.endIndex {
            let c = reply[i]
            if inText {
                if escaped { escaped = false } else if c == "\\" { escaped = true } else if c == "\"" { inText = false }
            } else if c == "\"" {
                inText = true
            } else if c == "{" {
                if depth == 0 { from = i }
                depth += 1
            } else if c == "}" && depth > 0 {
                depth -= 1
                if depth == 0, let one = try? JSONSerialization.jsonObject(with: Data(reply[from...i].utf8)) { out.append(one) }
            }
            i = reply.index(after: i)
        }
        return out
    }

    /// The skill's name, or "" when it is missing or too long to be one.
    static func cleanSkill(_ v: Any?) -> String {
        guard let s = v as? String else { return "" }
        let name = squash(s)
        return name.count <= SkillRules.maxSkill && !SkillRules.key(name).isEmpty ? name : ""
    }

    /// The reasons in the options' order with "" for the right one: from four texts, or three for the wrong options in
    /// order. Anything else gives none; a question is never rejected for them.
    static func cleanReasons(_ v: Any?, answer: Int) -> [String] {
        guard let list = v as? [Any], list.count == 3 || list.count == 4 else { return [] }
        var out = list.map { one -> String in
            let t = squash(one as? String ?? "")
            return SkillRules.key(t).isEmpty ? "" : String(t.prefix(SkillRules.maxReason))
        }
        if out.count == 3 { out.insert("", at: answer) }
        out[answer] = ""
        return out.contains { !$0.isEmpty } ? out : []
    }

    /// Lower-cased, every run of non-word characters made one space (for "is this the same question?").
    static func norm(_ s: String) -> String {
        Pattern.replace(#"[^\p{L}\p{N}_]+"#, in: s.lowercased(), with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// One question from the provider's JSON, or nil when it fails the local checks (reference clean_item):
    /// mcq: four different non-empty options of at most 90 characters, none "all/none of the above", answer
    /// 0-3 (or "0"-"3", "A"-"D"); tf: answer true/false (or "true", "صح", "صحيح", "t", "1" / "false", "خطأ",
    /// "خاطئ", "f", "0"); the stem 5-220 characters.
    static func clean(_ raw: Any) -> Question? {
        guard let d = raw as? [String: Any] else { return nil }
        let kindText = pyString(d["type"]).lowercased()
        let text = squash(pyString(d["text"]))
        let length = text.unicodeScalars.count
        guard let kind = Question.Kind(rawValue: kindText), length >= 5, length <= 220, !asksOutline(text) else { return nil }

        if kind == .tf {
            var value: Bool?
            if let s = d["answer"] as? String {
                let word = s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if ["true", "صح", "صحيح", "t", "1"].contains(word) {
                    value = true
                } else if ["false", "خطأ", "خاطئ", "f", "0"].contains(word) {
                    value = false
                }
            } else {
                value = jsonBool(d["answer"])
            }
            guard let value else { return nil }
            return Question(kind: .tf, text: text, options: [], answer: value ? 0 : 1, skill: cleanSkill(d["skill"]))
        }

        guard let list = d["options"] as? [Any] else { return nil }
        let options = list.map { squash(pyString($0)) }
        guard options.count == 4,
              !options.contains(where: { $0.isEmpty || $0.unicodeScalars.count > 90 }),
              Set(options.map(norm)).count == 4,
              !options.contains(where: { Pattern.firstMatch(banned, in: $0, options: [.caseInsensitive]) != nil })
        else { return nil }

        var answer: Int?
        if let s = d["answer"] as? String {
            let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if let n = decimalValue(t) {
                answer = n
            } else if t.count == 1, let i = ["A", "B", "C", "D"].firstIndex(of: t.uppercased()) {
                answer = i
            }
        } else {
            answer = jsonInt(d["answer"])
        }
        guard let answer, answer >= 0, answer <= 3 else { return nil }
        return Question(kind: .mcq, text: text, options: options, answer: answer, skill: cleanSkill(d["skill"]),
                        reasons: cleanReasons(d["why"], answer: answer))
    }

    /// Shuffles the options of each MCQ so the correct letters are spread evenly (each letter as often as the
    /// others, within one) and never three equal letters in a row; the right option stays the right one, and each
    /// option keeps its reason.
    /// A seed makes it repeatable (the self-test); nil uses the system generator.
    static func balance(_ questions: inout [Question], seed: UInt64?) {
        if let seed {
            var rng = SplitMix64(seed: seed)
            balance(&questions, using: &rng)
        } else {
            var rng = SystemRandomNumberGenerator()
            balance(&questions, using: &rng)
        }
    }

    static func balance<G: RandomNumberGenerator>(_ questions: inout [Question], using rng: inout G) {
        let mcq = questions.indices.filter { questions[$0].kind == .mcq }
        var pool = (0..<mcq.count).map { $0 % 4 }
        for _ in 0..<200 {
            pool.shuffle(using: &rng)
            if !hasTripleRun(pool) { break }
        }
        for (index, target) in zip(mcq, pool) {
            var q = questions[index]
            guard q.options.count == 4, q.answer >= 0, q.answer <= 3 else { continue }
            var order = (0..<4).filter { $0 != q.answer }
            order.shuffle(using: &rng)
            order.insert(q.answer, at: target)
            q.options = order.map { q.options[$0] }
            if !q.reasons.isEmpty { q.reasons = order.map { $0 < q.reasons.count ? q.reasons[$0] : "" } }
            q.answer = target
            questions[index] = q
        }
    }

    static func hasTripleRun(_ letters: [Int]) -> Bool {
        guard letters.count >= 3 else { return false }
        for i in 2..<letters.count where letters[i] == letters[i - 1] && letters[i - 1] == letters[i - 2] {
            return true
        }
        return false
    }

    // MARK: JSON values as Python sees them

    /// Python's str(v or ""): nil, null, false, 0 and "" give "".
    static func pyString(_ v: Any?) -> String {
        guard let v, !(v is NSNull) else { return "" }
        if let s = v as? String { return s }
        if let n = v as? NSNumber {
            if isBoolNumber(n) { return n.boolValue ? "True" : "" }
            if n.doubleValue == 0 { return "" }
            return CFNumberIsFloatType(n as CFNumber) ? "\(n.doubleValue)" : n.stringValue
        }
        return String(describing: v)
    }

    /// A JSON true/false (never a number).
    static func jsonBool(_ v: Any?) -> Bool? {
        guard let v, let n = v as? NSNumber, isBoolNumber(n) else { return nil }
        return n.boolValue
    }

    /// A JSON whole number (never true/false or a fraction).
    static func jsonInt(_ v: Any?) -> Int? {
        guard let v, let n = v as? NSNumber, !isBoolNumber(n), !CFNumberIsFloatType(n as CFNumber) else { return nil }
        return n.intValue
    }

    static func isBoolNumber(_ n: NSNumber) -> Bool {
        CFGetTypeID(n) == CFBooleanGetTypeID()
    }

    /// Python's s.isdigit() then int(s), for decimal digits of any script ("3", "٣").
    static func decimalValue(_ s: String) -> Int? {
        guard !s.isEmpty, s.unicodeScalars.count <= 18 else { return nil }
        var n = 0
        for u in s.unicodeScalars {
            guard u.properties.numericType == .decimal, let v = u.properties.numericValue else { return nil }
            n = n * 10 + Int(v)
        }
        return n
    }

    /// A review's question number: an index from a whole number or a string of digits.
    static func reviewNumber(_ v: Any?) -> Int? {
        if let s = v as? String { return decimalValue(s) }
        guard let n = jsonInt(v), n >= 0 else { return nil }
        return n
    }

    /// Every whitespace run made one space, trimmed.
    static func squash(_ s: String) -> String {
        Pattern.replace(#"\s+"#, in: s, with: " ").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// A small, repeatable generator (SplitMix64) for the seeded balance.
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) { state = seed }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

/// NSRegularExpression in two calls.
enum Pattern {
    static func replace(_ pattern: String, in s: String, with template: String,
                        options: NSRegularExpression.Options = []) -> String {
        guard let re = try? NSRegularExpression(pattern: pattern, options: options) else { return s }
        let range = NSRange(s.startIndex..<s.endIndex, in: s)
        return re.stringByReplacingMatches(in: s, options: [], range: range,
                                           withTemplate: NSRegularExpression.escapedTemplate(for: template))
    }

    static func firstMatch(_ pattern: String, in s: String, options: NSRegularExpression.Options = []) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: options) else { return nil }
        let range = NSRange(s.startIndex..<s.endIndex, in: s)
        guard let m = re.firstMatch(in: s, options: [], range: range), let r = Range(m.range, in: s) else { return nil }
        return String(s[r])
    }
}
