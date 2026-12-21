import Foundation

/// «المهارات التي تحتاج إلى تعزيز» and the groups of «الحصة القادمة»: fixed code on the scanned answers, no AI.
/// Foundation only, so it is also compiled into OMRCheck (`--exam-selftest`); its Kotlin twin is android Skills.kt.

/// What one question of a test says about skills: its skill ("" = none), its key, and why each option misleads
/// (four texts in the options' order, "" for the right one or when unknown; empty = no reasons at all).
struct SkillItem: Equatable {
    var skill: String
    var key: String
    var reasons: [String] = []
}

/// One counted paper: a student who handed nothing in has none, so he is left out rather than counted as zero.
struct SkillPaper: Equatable {
    let id: String
    let name: String
    let answers: [String]
}

struct StudentSkill: Identifiable, Hashable {
    let id: String
    let name: String
    let right: Int
    let questions: Int
    let blank: Int
    var percent: Int { SkillRules.percent(right, questions) }
}

/// One skill over the papers. A blank earns nothing, like in the grade, and is also counted apart.
struct SkillResult: Identifiable, Hashable {
    let skill: String
    let questions: Int
    let students: [StudentSkill]      // weakest first
    var id: String { SkillRules.key(skill) }
    var right: Int { students.reduce(0) { $0 + $1.right } }
    var blank: Int { students.reduce(0) { $0 + $1.blank } }
    var percent: Int { SkillRules.percent(right, questions * students.count) }
    /// Too few questions to judge the skill by.
    var early: Bool { questions < SkillRules.enoughQuestions }
    var below: [StudentSkill] { students.filter { $0.percent < SkillRules.passPercent } }
}

struct GroupStudent: Identifiable, Hashable {
    let id: String
    let name: String
}

/// Students to work with next lesson: weak in a skill, or repeating one mistake.
struct NextGroup: Identifiable, Hashable {
    let id: String                    // "s:<skill>" or "m:<mistake>"
    let skill: String
    let mistake: String               // "" for a skill's group
    let questions: Int                // the skill's questions, or the questions the mistake appeared in
    let students: [GroupStudent]
    var classWide = false             // a skill to teach again to the whole class (InterventionRules.classWide)
    var early: Bool { mistake.isEmpty && questions < SkillRules.enoughQuestions }
}

enum SkillRules {
    static let passPercent = 60
    static let enoughQuestions = 3
    static let maxSkill = 60
    static let maxReason = 140

    static func percent(_ right: Int, _ of: Int) -> Int {
        of > 0 ? Int((Double(right) / Double(of) * 100).rounded()) : 0
    }

    /// The same skill or mistake however it is spelled: no diacritics, أ/إ/آ as ا, ة as ه, ى as ي, no punctuation.
    static func key(_ s: String) -> String {
        let bare = Pattern.replace(#"[\p{M}\u0640]"#, in: s, with: "")
        let letters: [Character: Character] = ["أ": "ا", "إ": "ا", "آ": "ا", "ٱ": "ا", "ة": "ه", "ى": "ي"]
        return ExamMaker.norm(String(bare.map { letters[$0] ?? $0 }))
    }

    /// `text` in the spelling already used among `known`, else as it is.
    static func canonical(_ text: String, among known: [String]) -> String {
        let k = key(text)
        return known.first { key($0) == k } ?? text
    }

    /// Every different text once, in the order met; blanks left out.
    static func distinct(_ texts: [String]) -> [String] {
        var seen = Set<String>()
        return texts.filter { !key($0).isEmpty && seen.insert(key($0)).inserted }
    }

    /// The questions of a test: from its paper when it was written in Gradal, else from the teacher's ranges.
    static func items(_ quiz: Quiz, paper: Paper?) -> [SkillItem] {
        (0..<max(quiz.questionCount, 0)).map { i in
            let accepted = i < quiz.key.count ? quiz.key[i] : ""
            if let paper {
                guard i < paper.questions.count else { return SkillItem(skill: "", key: accepted) }
                return SkillItem(skill: paper.questions[i].skill, key: accepted, reasons: paper.questions[i].reasons)
            }
            return SkillItem(skill: quiz.skills.first { $0.from <= i + 1 && i + 1 <= $0.to }?.name ?? "", key: accepted)
        }
    }

    /// The ranges as they are saved (trimmed, unnamed ones dropped, cut to the test's length), in order.
    static func cleaned(_ ranges: [QuizSection], count: Int) -> [QuizSection] {
        ranges.map { QuizSection(name: String(ExamMaker.squash($0.name).prefix(maxSkill)), from: max(1, $0.from), to: min(count, $0.to)) }
            .filter { !$0.name.isEmpty && $0.from <= $0.to }
            .sorted { $0.from < $1.from }
    }

    /// What is wrong with the teacher's ranges, or nil.
    static func problem(_ ranges: [QuizSection], count: Int) -> String? {
        for r in ranges where !ExamMaker.squash(r.name).isEmpty && r.from > r.to {
            return "المهارة «\(r.name)»: السؤال الأول قبل الأخير"
        }
        let list = cleaned(ranges, count: count)
        for (a, b) in zip(list, list.dropFirst()) where b.from <= a.to {
            return "السؤال \(b.from) في مهارتين: «\(a.name)» و«\(b.name)»"
        }
        return nil
    }

    /// Each skill over the papers, weakest first. Questions with no skill or not counted are left out.
    static func results(_ items: [SkillItem], papers: [SkillPaper]) -> [SkillResult] {
        guard !papers.isEmpty else { return [] }
        let names = distinct(items.filter { !$0.key.isEmpty }.map(\.skill))
        let list = names.map { name -> SkillResult in
            let k = key(name)
            let asked = items.indices.filter { !items[$0].key.isEmpty && key(items[$0].skill) == k }
            let students = papers.map { p -> StudentSkill in
                let answers = asked.map { $0 < p.answers.count ? p.answers[$0] : "" }
                let right = zip(asked, answers).filter { Grading.isCorrect(answer: $0.1, key: items[$0.0].key) }.count
                return StudentSkill(id: p.id, name: p.name, right: right, questions: asked.count,
                                    blank: answers.filter { $0.isEmpty }.count)
            }
            return SkillResult(skill: name, questions: asked.count,
                               students: stable(students) { $0.percent < $1.percent })
        }
        return stable(list) { $0.percent < $1.percent }
    }

    /// The groups of the next lesson: one for each skill with students below 60%, weakest skill first, then one for
    /// each mistake that the same students made in two questions or more, largest group first.
    static func groups(_ items: [SkillItem], papers: [SkillPaper], share: Int = InterventionConfig.classShare) -> [NextGroup] {
        let bySkill = results(items, papers: papers).filter { !$0.below.isEmpty }.map { r in
            NextGroup(id: "s:" + key(r.skill), skill: r.skill, mistake: "", questions: r.questions,
                      students: r.below.map { GroupStudent(id: $0.id, name: $0.name) },
                      classWide: InterventionRules.classWide(r, share: share))
        }
        var made: [String: [String: Set<Int>]] = [:]      // mistake -> paper -> the questions it was made in
        for p in papers {
            for i in items.indices {
                guard let reason = reason(items[i], answer: i < p.answers.count ? p.answers[i] : "") else { continue }
                made[key(reason), default: [:]][p.id, default: []].insert(i)
            }
        }
        let byMistake = distinct(items.flatMap(\.reasons)).compactMap { text -> NextGroup? in
            let k = key(text)
            let repeated = (made[k] ?? [:]).filter { $0.value.count >= 2 }
            if repeated.isEmpty { return nil }
            let questions = repeated.values.reduce(into: Set<Int>()) { $0.formUnion($1) }
            let skills = questions.sorted().map { items[$0].skill }.filter { !$0.isEmpty }
            let skill = distinct(skills).max { a, b in
                skills.filter { key($0) == key(a) }.count < skills.filter { key($0) == key(b) }.count
            } ?? ""
            return NextGroup(id: "m:" + k, skill: skill, mistake: text, questions: questions.count,
                             students: papers.filter { repeated[$0.id] != nil }.map { GroupStudent(id: $0.id, name: $0.name) })
        }
        return bySkill + stable(byMistake) { $0.students.count > $1.students.count }
    }

    /// Why the student's one wrong letter misleads, when the paper says so.
    static func reason(_ item: SkillItem, answer: String) -> String? {
        guard !item.key.isEmpty, answer.count == 1, !item.key.contains(answer),
              let i = Grading.letters.firstIndex(of: answer), i < item.reasons.count, !key(item.reasons[i]).isEmpty
        else { return nil }
        return item.reasons[i]
    }

    /// A sort that keeps equal elements in their order (Swift's own does not promise it).
    static func stable<T>(_ list: [T], _ before: (T, T) -> Bool) -> [T] {
        list.enumerated().sorted { a, b in
            if before(a.element, b.element) { return true }
            if before(b.element, a.element) { return false }
            return a.offset < b.offset
        }.map(\.element)
    }
}
