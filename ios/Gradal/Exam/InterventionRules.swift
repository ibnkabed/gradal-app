import Foundation

/// Whom to help and how: a skill re-taught to the whole class or followed up one by one, and which students need the
/// teacher first. Fixed code on the scanned papers, no AI. Foundation only, so it is also compiled into OMRCheck
/// (`--exam-selftest`); its Kotlin twin is android Intervention.kt, on the same numbers.

/// Every limit and weight, in one place. Each signal has a cap, so none decides the order alone; the caps add up to 100.
enum InterventionConfig {
    // a class weakness
    static let classShare = 40              // percent of the students, unless the teacher picks another
    static let classShares = [30, 40, 50, 60]
    static let classMinStudents = 3         // fewer weak students than this are never "the class"

    // the order of the students
    static let window = 5                   // the class's latest tests looked at (a weak skill is followed further back)
    static let minTests = 2                 // tests of the class, and papers of the student, needed to rank
    static let coverage = 50                // percent of the class scanned before a test can count as missed

    static let runMin = 2                   // the same skill weak in this many tests in a row
    static let runPoints = 10.0, runCap = 35.0          // for each test in a row
    static let fallMin = 10.0, fallPapers = 3
    static let fallPoints = 0.8, fallCap = 20.0         // for each percent the trend line falls
    static let lowPoints = 0.5, lowCap = 20.0           // for each percent the average is below the pass mark
    static let missedPoints = 5.0, missedCap = 15.0     // for each test missed
    static let swingMin = 10.0, swingPapers = 4
    static let swingPoints = 0.5, swingCap = 10.0       // for each percent away from his own trend line, on average
}

/// One test of a class, oldest first in a list: its questions, the class's papers and each paper's percent by student.
struct ClassTest {
    let items: [SkillItem]
    let papers: [SkillPaper]
    let percents: [String: Int]
}

struct PriorityStudent: Identifiable, Hashable {
    let id: String
    let name: String
    let score: Double
    let average: Int
    let reasons: [String]             // the strongest first
}

/// A student with too little data to rank, and why.
struct UnrankedStudent: Identifiable, Hashable {
    let id: String
    let name: String
    let why: String
}

struct PriorityReport {
    var ranked: [PriorityStudent] = []
    var steady: [GroupStudent] = []       // enough data and no signal
    var unranked: [UnrankedStudent] = []
    var tests = 0
    var enoughTests: Bool { tests >= InterventionConfig.minTests }
}

enum InterventionRules {
    /// A weakness of the class: enough different students below the pass mark. Each student counts once in the skill,
    /// however many of its questions he missed, so one student's repeated mistake is never the class's.
    static func classWide(_ r: SkillResult, share: Int = InterventionConfig.classShare) -> Bool {
        r.below.count >= InterventionConfig.classMinStudents && r.below.count * 100 >= share * r.students.count
    }

    static func report(_ roster: [GroupStudent], tests: [ClassTest]) -> PriorityReport {
        typealias C = InterventionConfig
        var out = PriorityReport(tests: tests.count)
        let complete = tests.map { !roster.isEmpty && $0.papers.count * 100 >= C.coverage * roster.count }
        let start = max(0, tests.count - C.window)
        for s in roster {
            let taken = tests.indices.filter { tests[$0].percents[s.id] != nil }
            if taken.count < C.minTests || !out.enoughTests {
                let missed = complete.filter { $0 }.count
                out.unranked.append(UnrankedStudent(id: s.id, name: s.name, why:
                    taken.isEmpty ? (missed > 0 ? "لا ورقة له في \(testsWord(missed))" : "لم تُمسح له ورقة بعد") : "\(papersWord(taken.count)) فقط"))
                continue
            }
            var signals: [(points: Double, reason: String)] = []

            if let run = longestRun(s.id, tests: tests) {
                signals.append((min(C.runCap, Double(run.count) * C.runPoints), "ضعيف في «\(run.skill)» في \(inARow(run.count))"))
            }

            let recent = taken.filter { $0 >= start }.compactMap { tests[$0].percents[s.id] }
            let line = trend(recent)
            if recent.count >= C.fallPapers, line.fall >= C.fallMin, let first = recent.first, let last = recent.last, last < first {
                signals.append((min(C.fallCap, line.fall * C.fallPoints), "درجاته تنخفض: من \(first)٪ إلى \(last)٪ في آخر \(papersWord(recent.count)) له"))
            }
            let average = recent.isEmpty ? 100 : Int((Double(recent.reduce(0, +)) / Double(recent.count)).rounded())
            if recent.count >= C.minTests, average < SkillRules.passPercent {
                signals.append((min(C.lowCap, Double(SkillRules.passPercent - average) * C.lowPoints), "متوسطه \(average)٪ في آخر \(papersWord(recent.count)) له"))
            }
            // tests held before his first paper are not his: he may have joined later
            let due = tests.indices.filter { $0 >= start && $0 > taken[0] && complete[$0] }
            let missed = due.filter { tests[$0].percents[s.id] == nil }.count
            if missed > 0 {
                signals.append((min(C.missedCap, Double(missed) * C.missedPoints), "لم يُسلّم \(testsWord(missed, object: true)) من آخر \(testsWord(tests.count - start))"))
            }
            if recent.count >= C.swingPapers, line.swing >= C.swingMin, let low = recent.min(), let high = recent.max() {
                signals.append((min(C.swingCap, line.swing * C.swingPoints), "درجاته متذبذبة: بين \(low)٪ و\(high)٪ في آخر \(papersWord(recent.count)) له"))
            }

            if signals.isEmpty { out.steady.append(s); continue }
            out.ranked.append(PriorityStudent(id: s.id, name: s.name, score: signals.reduce(0) { $0 + $1.points }, average: average,
                                              reasons: SkillRules.stable(signals) { $0.points > $1.points }.map(\.reason)))
        }
        out.ranked = SkillRules.stable(out.ranked) { $0.score != $1.score ? $0.score > $1.score : $0.average < $1.average }
        return out
    }

    /// The skill he has been weak in for the most tests in a row, up to the last test that asked it; nil when there is
    /// none, or when it all rests on too few questions.
    static func longestRun(_ id: String, tests: [ClassTest]) -> (skill: String, count: Int)? {
        var runs: [(key: String, skill: String, count: Int, questions: Int)] = []
        for test in tests {
            guard let paper = test.papers.first(where: { $0.id == id }) else { continue }
            for r in SkillRules.results(test.items, papers: [paper]) {
                let weak = !r.below.isEmpty
                if let i = runs.firstIndex(where: { $0.key == r.id }) {
                    runs[i] = (r.id, r.skill, weak ? runs[i].count + 1 : 0, weak ? runs[i].questions + r.questions : 0)
                } else {
                    runs.append((r.id, r.skill, weak ? 1 : 0, weak ? r.questions : 0))
                }
            }
        }
        let long = runs.filter { $0.count >= InterventionConfig.runMin && $0.questions >= SkillRules.enoughQuestions }
        return SkillRules.stable(long) { $0.count > $1.count }.first.map { ($0.skill, $0.count) }
    }

    /// The straight line through the percents: how far it falls from the first paper to the last, and how far the
    /// percents lie from it on average (so a steady fall is not also called unsteady).
    static func trend(_ percents: [Int]) -> (fall: Double, swing: Double) {
        guard percents.count >= 2 else { return (0, 0) }
        let n = Double(percents.count), middle = (n - 1) / 2
        let mean = Double(percents.reduce(0, +)) / n
        var up = 0.0, down = 0.0
        for (i, p) in percents.enumerated() {
            up += (Double(i) - middle) * (Double(p) - mean)
            down += (Double(i) - middle) * (Double(i) - middle)
        }
        let slope = up / down
        let away = percents.enumerated().reduce(0.0) { $0 + abs(Double($1.element) - mean - slope * (Double($1.offset) - middle)) }
        return (-slope * (n - 1), away / n)
    }

    // counted words after «في» or «من», or as an object («لم يُسلّم اختبارًا واحدًا»)
    static func testsWord(_ n: Int, object: Bool = false) -> String {
        n == 1 ? (object ? "اختبارًا واحدًا" : "اختبار واحد") : n == 2 ? "اختبارين" : n <= 10 ? "\(n) اختبارات" : "\(n) اختبارًا"
    }
    static func inARow(_ n: Int) -> String { n == 2 ? "اختبارين متتاليين" : n <= 10 ? "\(n) اختبارات متتالية" : "\(n) اختبارًا متتاليًا" }
    static func papersWord(_ n: Int) -> String { n == 1 ? "ورقة واحدة" : n == 2 ? "ورقتين" : "\(n) أوراق" }
}
