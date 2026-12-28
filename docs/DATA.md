# Gradal: data and the answer sheet

Everything lives on the iPhone, in `Application Support/Gradal/`:

- `store.json`: classes, students, quizzes, scans, papers (questions written in Gradal), books, lessons, settings;
- `books/<id>.pdf`: the textbooks the teacher added (id = first 8 bytes of the file's SHA-256, hex), kept whole whatever
  their size (300 MB is tested on both phones): copied, read, backed up and restored piece by piece, never held in memory;
- `texts/<bookId>-p<page>.txt`: a page without text of its own as Gemini transcribed it, kept so it is read once;
- `store-damaged-<ms>.json`: a `store.json` that could not be read whole, kept as it was; the teacher is told once;
- `scans/<id>.jpg`: each scanned sheet, straightened (8 px/mm grayscale, from a full-resolution still);
- `prints/<quizId>/`: the printable PDFs, a cache rebuilt when the quiz, its classes or the settings change.

A backup is a zip of the folder without `prints/`. It is unpacked beside the data and checked, then the two are
swapped, so a broken backup changes nothing (Settings → «انسخ بياناتك احتياطًا»). AI keys stay in the
iPhone Keychain and are not in backups.

## Answer sheet

`shared/sheet-layouts.json` (built by `shared/build_layouts.py`, read its docstring) describes the fixed parts of
the paper: the header strip (school lines, the quiz's lines, an optional logo) — nobody reads it; four corner
markers + an orientation mark; a barcode column down the left edge carrying the **quiz code** (1000–9999,
CRC-6 protected; its 2-bit "version" field is always 0), so the phone knows the quiz from the sheet alone; the
student's **3-digit ID** (bubbles 0–9 per digit); and the questions (**5 to 60**), choices A–D (shown أ ب ج د on
Arabic quizzes), bubbles 3.6 mm.

**Question area.** Framed boxes, one per section, in as few balanced columns as fit; the row pitch stretches
so the sheet has no large empty space. An Arabic quiz reads right to left: the first column on the right, the
number at a box's right edge, choice أ (index 0) the rightmost bubble. `ios/Gradal/Sheet/SheetGeometry.swift`
(a port of `reference/sheet_layout.py`, checked against it in CI) computes the positions whenever a quiz is saved
and stores them in the quiz as `sheet` (`version` 4, `pitch`, `rtl`, `questionBubbles[question][choice] = [x, y]`
in millimetres on A4, `columns` with their boxes). The scanner reads the bubbles by choice index, so it is the same
for both directions. The reader (`ios/Gradal/OMR/SheetReader.swift`) is a line-by-line port of `reference/omr.py`.

## The question paper that grades itself

`shared/paper-layout.json` holds its frame: four markers, an orientation mark and a barcode of the same kind as the answer
sheet's, at places of their own (so neither paper is taken for the other), and the text column (x 22–188 mm) between them. The student fills the bubble beside an option on the question paper itself.
`ios/Gradal/Paper/GradedPaperPDF.swift` and `android/.../GradedPaper.kt` draw it, each in its phone's own font, so the
places differ between phones and are **stored in the quiz**: `paperSheets`, at most four, the current one last. A saved
quiz whose bubbles moved gets a new layout with a code of its own (never the quiz's code, which is the answer sheet's);
copies printed before are still read at their places while they ask the same questions in the same order. The barcode's
2-bit "version" field is the page (0–3), hence four pages at most; a longer test has no such paper.

The paper names no student to the camera: the teacher picks him, then his pages are read in any order. A page counts when
two frames agree; the paper is saved once every page of one layout is read. Its picture is the pages under each other in
one JPEG.

## Records

```jsonc
// Class. prefix 1–9: the first digit of its students' IDs, unique among the classes not archived.
{ "id": "...", "name": "أول متوسط 1", "prefix": 1, "archived": "2025-2026 — 2026-06-20" }
// Student. gradalId: class prefix + 2-digit serial, fixed for good. order: place in the imported list.
{ "id": "...", "classIds": ["..."], "name": "...", "gradalId": "101", "nationalId": "...", "order": 1, "active": true }
// Quiz. key: accepted letters per question ("B", "AC"; "" = not counted). language "ar" | "en".
{ "id": "...", "code": 4407, "name": "...", "date": "2026-10-25", "classIds": ["..."], "language": "ar",
  "questionCount": 20, "sheet": { ... }, "key": ["A", "C", ...], "points": [1, ...],
  "sections": [ { "name": "اختيار من متعدد", "from": 1, "to": 15 }, { "name": "صح أو خطأ", "from": 16, "to": 20 } ],
  "header": { "subject": "العلوم", "title": "...", "grade": "...", "extra": "المعلم: ..." }, "paperId": "...",
  "skills": [ { "name": "جمع الكسور", "from": 1, "to": 5 } ],   // a ready-key quiz only; optional
  "paperSheets": [ { "code": 5120, "version": 1, "pages": 2,    // the question paper's layouts; optional
    "questions": [ { "page": 1, "bubbles": [[x, y], ...] } ] } ] }   // page from 1; 4 bubbles, or 2 for true / false
// Scan. answers: "" blank, "BD" more than one (never earns). studentId resolved by gradalId, else null.
{ "id": "...", "quizId": "...", "studentId": "..." | null, "gradalId": "101", "answers": ["A", "", "BD"],
  "earned": 12, "possible": 17, "scannedAt": "...", "edited": false, "hasImage": true,
  "paperCode": 5120 }   // graded on the question paper with this code; absent = an answer sheet
// Paper. The questions written by the AI (or added by the teacher); a draft until approved (quizId set).
{ "id": "...", "createdAt": "...", "request": { "name", "subject", "grade", "language", "classIds", "bookId",
  "pageFrom", "pageTo", "mcq", "tf", "notes",
  "answerWay": "questions" | "sheet" | "both" /* optional: which papers come first */ }, "questions": [ { "kind": "mcq", "text": "...", "options": [4], "answer": 0,
    "skill": "جمع الكسور", "reasons": ["", "...", "...", "..."] },
  { "kind": "tf", "text": "...", "options": [], "answer": 0 } ], "providers": ["gemini"], "quizId": null,
  "note": "..." /* optional: the pages that could not be read */ }
// Lesson. «الحصة القادمة» for one group; names no student. classId "" = all the test's classes.
{ "quizId": "...", "classId": "", "groupKey": "s:<skill>" | "m:<mistake>", "createdAt": "...", "skill": "...", "mistake": "",
  "size": 7, "activity": "...", "exercises": [ { "text": "...", "answer": "..." } ], "quiz": [ five mcq questions ] }
```

**Skills.** `skill` and `reasons` (one text per option, "" for the right one) are optional everywhere: older data and
replies without them still open, and a question is never rejected for them. They are never printed. A skill's percent is
right answers / (its counted questions × scanned papers); a blank is not right and its number is shown apart; a student
with no paper is left out. Names are compared without diacritics, hamza forms or punctuation. The rules are
`ios/Gradal/Exam/SkillRules.swift` and `LessonRules.swift`, and `android/.../Skills.kt`. The writer asks for at most
twelve questions a call, so a reply stays under the output limit of free models.

**Class weakness and priorities.** Nothing is stored but `settings.classShare` (percent, optional, 40). A skill is the
class's weakness when at least three students, and that percent of the scanned papers, are below 60% in it; each student
counts once. «أولوية المتابعة» ranks a class's active students over its scanned tests by five capped signals (the same
skill weak in tests in a row, falling, low average, missed tests, unsteady); a student with fewer than two papers is listed
apart, not ranked. All limits and weights are in `InterventionConfig` (`ios/Gradal/Exam/InterventionRules.swift`, and
`android/.../Intervention.kt`).

**A book's pages.** Each chosen page is judged by itself: under `BookRules.minCharsPerPage` characters it has no text of
its own and goes to Gemini as an image, at most ten in a call. When those cannot be read the test is written from the
rest with a `note`, or refused if they are most of the pages. A provider that refuses a long text (HTTP 413) gets
excerpts taken evenly from all of it.

**Grading.** For question i: key[i] == "" → not counted; else possible += points[i]; earned += points[i] when the
answer is exactly one letter and it is in key[i]. The newest scan per student counts.

A true/false question is answered with bubble A (صح / True) or B (خطأ / False).

## Record sheet (Excel)

One worksheet per class of the quiz (right to left): `ID`, `اسم الطالب`, `#`, `1` … `N`, one column per section
(`=SUM()` over its questions), `المجموع` (`=C<r>`); one row per active student in list order, with the points
earned on each question; a student with no scan keeps an empty row.

## Grade reports

`ios/Gradal/Record/GradeReports.swift` and `android/.../Reports.kt`: the total, the sections or every question, for the
quiz's classes, as a PDF (A4, a class to a page; every question lies on its side) and as xlsx with plain numbers. A
student with no paper shows no mark, never a zero.

## Class lists

From the teacher's Excel export of a class in Noor (xlsx, or the HTML table Noor saves as .xls), a PDF report from
Noor (read by Gemini when linked, else by another linked provider from its text, else by Gradal's own text reader:
class lines «الفصل: …» start a class, lines of three to six Arabic words are names), a CSV, pasted names, or one
student added by hand (next free serial in his class, nobody else changes). Classes match by name (new class → next free prefix); students by national ID, else by normalised name
within the class (no spaces, أ/إ/آ→ا, ة→ه, ى→ي); a new student → the next free serial; everyone's order refreshed;
students missing from a re-import of their class become inactive. **A new school year** archives every current
class and its students (kept for the old results); prefixes and serials are free again.
