import Foundation

/// «الحصة القادمة»: what is asked of the teacher's own provider for one group, and what is kept of its reply.
/// Only the skill, the mistake, the group's size, the grade and the subject are sent: `messages` takes nothing else.
/// Foundation only, so it is also compiled into OMRCheck; its Kotlin twin is android Skills.kt.

/// The parts of a reply that passed the checks so far; a second reply fills what the first missed.
struct LessonDraft: Equatable {
    var activity = ""
    var exercises: [LessonExercise] = []
    var quiz: [Question] = []

    var complete: Bool {
        !activity.isEmpty && exercises.count == LessonRules.exercises && quiz.count == LessonRules.quizQuestions
    }
}

enum LessonRules {
    static let minutes = 10
    static let exercises = 2
    static let quizQuestions = 5

    static func messages(skill: String, mistake: String, size: Int, grade: String, subject: String,
                         language: String) -> [[String: String]] {
        let shape = #"{"activity":"...","exercises":[{"text":"...","answer":"..."},{"text":"...","answer":"..."}],"#
            + #""quiz":[{"type":"mcq","text":"...","options":["...","...","...","..."],"answer":0}]}"#
        if language == "ar" {
            let system = "أنت معلم سعودي خبير تجهّز جزءًا قصيرًا من الحصة القادمة لمجموعة طلاب تحتاج إلى تعزيز مهارة واحدة، "
                + "بالعربية الفصحى السليمة وبما يناسب الصف والمادة. اكتب: "
                + "نشاطًا واحدًا مدته \(minutes) دقائق بخطوات قصيرة مرقّمة كل خطوة في سطر، بأدوات الصف المعتادة، ويعالج الخطأ إن ذُكر؛ "
                + "وتمرينين متدرجين مع إجابة كل منهما؛ "
                + "واختبار متابعة من \(quizQuestions) أسئلة اختيار من متعدد مختلفة، لكل سؤال أربعة بدائل مختلفة وقصيرة واحد منها فقط صحيح، "
                + "ولا «جميع ما سبق» ولا «لا شيء مما سبق». تحقّق من صحة كل إجابة قبل كتابتها. "
                + "أعد JSON فقط بهذا الشكل: " + shape + " حيث answer في quiz رقم البديل الصحيح من 0 إلى 3."
            var user = "المادة: \(subject.isEmpty ? "-" : subject). الصف: \(grade.isEmpty ? "-" : grade). عدد طلاب المجموعة: \(size).\n"
            user += "المهارة: \(skill.isEmpty ? "-" : skill)"
            if !mistake.isEmpty { user += "\nالخطأ المتكرر: \(mistake)" }
            return [["role": "system", "content": system], ["role": "user", "content": user]]
        }
        let system = "You are an experienced school teacher preparing a short part of the next lesson for a group of students who need "
            + "to strengthen one skill, in clear correct English that suits the grade and the subject. Write: "
            + "one \(minutes)-minute activity in short numbered steps, one step per line, with ordinary classroom tools, treating the mistake if one is given; "
            + "two graded exercises, each with its answer; "
            + "and a follow-up quiz of \(quizQuestions) different multiple-choice questions, each with four different, short options and exactly one "
            + "correct, never 'all/none of the above'. Check every answer before you write it. "
            + "Return JSON only, shaped: " + shape + " where answer in quiz is the index 0-3 of the correct option."
        var user = "Subject: \(subject.isEmpty ? "-" : subject). Grade: \(grade.isEmpty ? "-" : grade). Students in the group: \(size).\n"
        user += "Skill: \(skill.isEmpty ? "-" : skill)"
        if !mistake.isEmpty { user += "\nRepeated mistake: \(mistake)" }
        return [["role": "system", "content": system], ["role": "user", "content": user]]
    }

    /// The draft with what this reply adds: the activity and exercises when still missing, quiz questions up to five.
    static func add(_ reply: String, to draft: LessonDraft) -> LessonDraft {
        var out = draft
        let d = ExamMaker.parseJSON(reply)
        if out.activity.isEmpty {
            out.activity = plain(lines(d["activity"]))
        }
        if out.exercises.count < exercises {
            let read = (d["exercises"] as? [Any] ?? []).compactMap { raw -> LessonExercise? in
                guard let e = raw as? [String: Any] else { return nil }
                let text = plain(ExamMaker.pyString(e["text"]))
                return text.isEmpty ? nil : LessonExercise(text: text, answer: plain(answerText(e["answer"])))
            }
            if read.count >= out.exercises.count { out.exercises = Array(read.prefix(exercises)) }
        }
        var seen = Set(out.quiz.map { ExamMaker.norm($0.text) })
        for raw in d["quiz"] as? [Any] ?? [] where out.quiz.count < quizQuestions {
            guard var item = raw as? [String: Any] else { continue }
            item["type"] = "mcq"
            guard var q = ExamMaker.clean(item), seen.insert(ExamMaker.norm(q.text)).inserted else { continue }
            q.reasons = []
            out.quiz.append(q)
        }
        return out
    }

    /// An activity written as a list of steps is the same activity, a step to a line.
    private static func lines(_ v: Any?) -> String {
        if let list = v as? [Any] { return list.map { ExamMaker.pyString($0) }.joined(separator: "\n") }
        return ExamMaker.pyString(v)
    }

    /// An answer that is a number stays one: the answer 0 is an answer, not a missing one.
    private static func answerText(_ v: Any?) -> String {
        if let n = v as? NSNumber, !ExamMaker.isBoolNumber(n) { return n.stringValue }
        return ExamMaker.pyString(v)
    }

    static func plain(_ s: String) -> String {
        var t = Pattern.replace(#"(\*\*|__|`)"#, in: s, with: "")
        t = Pattern.replace(#"[ \t]+"#, in: t, with: " ")
        t = Pattern.replace(#"\n{3,}"#, in: t, with: "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
        return String(t.prefix(2000))
    }

    /// The title, on the students' paper too: so it names the skill, never the mistake.
    static func title(_ lesson: Lesson, language: String) -> String {
        let name = language == "ar" ? "ورقة متابعة" : "Follow-up"
        return lesson.skill.isEmpty ? name : name + ": " + lesson.skill
    }

    /// The text to share. The students' copy has the exercises and the quiz without answers; the teacher's adds the
    /// activity and the answers. Neither names a student.
    static func text(_ lesson: Lesson, language: String, teacher: Bool) -> String {
        let ar = language == "ar"
        let letters = ar ? Grading.arabicLetters : Grading.letters
        var out = [title(lesson, language: language)]
        if teacher {
            if !lesson.mistake.isEmpty { out.append((ar ? "الخطأ المتكرر: " : "Repeated mistake: ") + lesson.mistake) }
            out.append((ar ? "نشاط \(minutes) دقائق\n" : "\(minutes)-minute activity\n") + lesson.activity)
        }
        out.append((ar ? "التمارين\n" : "Exercises\n") + lesson.exercises.enumerated().map { i, e in
            "\(i + 1). \(e.text)" + (teacher && !e.answer.isEmpty ? "\n" + (ar ? "الإجابة: " : "Answer: ") + e.answer : "")
        }.joined(separator: "\n"))
        out.append((ar ? "اختبار المتابعة\n" : "Follow-up quiz\n") + lesson.quiz.enumerated().map { i, q in
            "\(i + 1). \(q.text)\n" + q.options.enumerated().map { k, o in
                "\(letters[min(k, 3)])) \(o)" + (teacher && k == q.answer ? " ✔" : "")
            }.joined(separator: "\n")
        }.joined(separator: "\n"))
        return out.joined(separator: "\n\n")
    }
}
