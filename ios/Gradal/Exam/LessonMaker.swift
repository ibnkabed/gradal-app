import Foundation

/// Asks the teacher's linked provider for one group's activity, exercises and follow-up quiz (LessonRules.swift).
enum LessonMaker {
    @MainActor
    static func make(_ group: NextGroup, quiz: Quiz, classId: String, ai: AIClient) async throws -> Lesson {
        let messages = LessonRules.messages(skill: group.skill, mistake: group.mistake, size: group.students.count,
                                            grade: quiz.header.grade, subject: quiz.header.subject, language: quiz.language)
        var draft = LessonDraft()
        for _ in 0..<3 where !draft.complete {
            draft = LessonRules.add(try await ai.chat(messages, jsonMode: true, temperature: 0.7).text, to: draft)
        }
        if !draft.complete { throw ExamError("لم يصل نشاط كامل. جرّب مرة أخرى أو مزوّدًا آخر.") }
        ExamMaker.balance(&draft.quiz, seed: nil)
        return Lesson(quizId: quiz.id, classId: classId, groupKey: group.id, createdAt: Stamp.now(), skill: group.skill,
                      mistake: group.mistake, size: group.students.count, activity: draft.activity,
                      exercises: draft.exercises, quiz: draft.quiz)
    }
}
