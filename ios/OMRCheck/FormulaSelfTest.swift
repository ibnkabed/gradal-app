import Foundation

/// The same cases as android's FormulaTest.kt.
private let formulaCases: [(String, String)] = [
    ("التفاعل N₂ + 3H₂ → 2NH₃ هو", "التفاعل ⟦N₂ + 3H₂ → 2NH₃⟧ هو"),
    ("النقطة A(3, 5) تقع", "النقطة ⟦A(3, 5)⟧ تقع"),
    ("النقطة (−1, 5) تقع", "النقطة ⟦(−1, 5)⟧ تقع"),
    ("المتجه ⟨5، 3⟩ هو", "المتجه ⟦⟨5، 3⟩⟧ هو"),
    ("نهاية lim x→∞ (8x² + x)/(4x³) تساوي", "نهاية ⟦lim x→∞ (8x² + x)/(4x³)⟧ تساوي"),
    ("المصفوفة |2 −3; 0 1| هي", "المصفوفة ⟦|2 −3; 0 1|⟧ هي"),
    ("ما قيمة 12 − 5 × 2 ؟", "ما قيمة ⟦12 − 5 × 2⟧ ؟"),
    ("ما شحنة أيون الأمونيوم NH₄⁺؟", "ما شحنة أيون الأمونيوم ⟦NH₄⁺⟧؟"),
    ("الأيونان Ca²⁺ و SO₄²⁻ في المحلول", "الأيونان ⟦Ca²⁺⟧ و ⟦SO₄²⁻⟧ في المحلول"),
    ("احسب 1¼ من العدد", "احسب ⟦1¼⟧ من العدد"),
    ("احسب 1½ + 2¼", "احسب ⟦1½ + 2¼⟧"),
    ("من 10–30 سنة", "من 10–30 سنة"),
    ("5(2م + 2) = 10 + 2م", "5(2م + 2) = 10 + 2م"),
    ("إذا كانت س³ = 343", "إذا كانت س³ = 343"),
    ("العنصر و₈Y → ₉X هو", "العنصر و⟦₈Y → ₉X⟧ هو"),
    ("(m∠A = 40° و m∠B = 50°)", "(⟦m∠A = 40°⟧ و ⟦m∠B = 50°⟧)"),
    ("ما عاصمة المملكة عام 1932 ميلادي؟", "ما عاصمة المملكة عام 1932 ميلادي؟"),
    ("إذا كانت س⁻³ + 5 = 6", "إذا كانت س⟦⁻³⟧ + 5 = 6"),
    ("القيمة الثانية: ١٠⁻⁶", "القيمة الثانية: ١٠⟦⁻⁶⟧"),
    ("عند درجة 50°C تمامًا", "عند درجة ⟦50°C⟧ تمامًا"),
    ("إذا كان 2س + 6 = 12، أوجد س", "إذا كان 2س + 6 = 12، أوجد س"),
    ("القيمة 10 × 10 × س = 5", "القيمة 10 × 10 × س = 5"),
    ("س × −3 = 6", "س × ⟦−3⟧ = 6"),
    ("س = 12 − 5", "س = ⟦12 − 5⟧"),
    ("8(2√3 + ط)", "8(⟦2√3⟧ + ط)"),
    ("س²/س³ + سⁿ⁻¹/سⁿ", "س²/س³ + سⁿ⟦⁻¹⟧/سⁿ"),
]

func formulaSelfTest() -> [String] {
    var failures: [String] = []
    func marked(_ s: String) -> String { s.replacingOccurrences(of: "\u{2066}", with: "⟦").replacingOccurrences(of: "\u{2069}", with: "⟧") }
    for (text, want) in formulaCases where marked(Formula.isolate(text)) != want { failures.append("formula: \(marked(Formula.isolate(text)))") }
    let text = "وفق N₂ + 3H₂ ⇌ 2NH₃ عند\n−5\nس"
    let cut = (text as NSString).range(of: "⇌").location, end = (text as NSString).range(of: "\n").location
    let rows = Formula.rows(text, [0..<(cut - 1), cut..<end, (end + 1)..<(end + 3), (end + 4)..<(end + 5)]).map(marked)
    if rows != ["\u{200F}وفق ⟦N₂ + 3H₂⟧", "\u{200F}⟦⇌ 2NH₃⟧ عند", "⟦−5⟧", "\u{200F}س"] { failures.append("formula rows: \(rows)") }
    if Formula.shown("صنع الغذاء") != "صنع الغذاء" || marked(Formula.shown("يزيد NH₄⁺")) != "\u{200F}يزيد ⟦NH₄⁺⟧" { failures.append("formula: words alone") }
    if !Formula.alone("(−1, 5)") || Formula.alone("س = 5") || Formula.alone("") { failures.append("formula alone") }
    return failures
}
