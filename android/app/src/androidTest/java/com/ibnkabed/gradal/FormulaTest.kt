package com.ibnkabed.gradal

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The same cases as the iPhone's FormulaSelfTest.swift. */
@RunWith(AndroidJUnit4::class)
class FormulaTest {
    private fun marked(s: String) = s.replace('\u2066', '⟦').replace('\u2069', '⟧')

    @Test fun cases() = listOf(
            "التفاعل N₂ + 3H₂ → 2NH₃ هو" to "التفاعل ⟦N₂ + 3H₂ → 2NH₃⟧ هو",
            "النقطة A(3, 5) تقع" to "النقطة ⟦A(3, 5)⟧ تقع",
            "النقطة (−1, 5) تقع" to "النقطة ⟦(−1, 5)⟧ تقع",
            "المتجه ⟨5، 3⟩ هو" to "المتجه ⟦⟨5، 3⟩⟧ هو",
            "نهاية lim x→∞ (8x² + x)/(4x³) تساوي" to "نهاية ⟦lim x→∞ (8x² + x)/(4x³)⟧ تساوي",
            "المصفوفة |2 −3; 0 1| هي" to "المصفوفة ⟦|2 −3; 0 1|⟧ هي",
            "ما قيمة 12 − 5 × 2 ؟" to "ما قيمة ⟦12 − 5 × 2⟧ ؟",
            "ما شحنة أيون الأمونيوم NH₄⁺؟" to "ما شحنة أيون الأمونيوم ⟦NH₄⁺⟧؟",
            "الأيونان Ca²⁺ و SO₄²⁻ في المحلول" to "الأيونان ⟦Ca²⁺⟧ و ⟦SO₄²⁻⟧ في المحلول",
            "احسب 1¼ من العدد" to "احسب ⟦1¼⟧ من العدد",
            "احسب 1½ + 2¼" to "احسب ⟦1½ + 2¼⟧",
            "من 10–30 سنة" to "من 10–30 سنة",
            "5(2م + 2) = 10 + 2م" to "5(2م + 2) = 10 + 2م",
            "إذا كانت س³ = 343" to "إذا كانت س³ = 343",
            "العنصر و₈Y → ₉X هو" to "العنصر و⟦₈Y → ₉X⟧ هو",
            "(m∠A = 40° و m∠B = 50°)" to "(⟦m∠A = 40°⟧ و ⟦m∠B = 50°⟧)",
            "ما عاصمة المملكة عام 1932 ميلادي؟" to "ما عاصمة المملكة عام 1932 ميلادي؟",
            "إذا كانت س⁻³ + 5 = 6" to "إذا كانت س⟦⁻³⟧ + 5 = 6",
            "القيمة الثانية: ١٠⁻⁶" to "القيمة الثانية: ١٠⟦⁻⁶⟧",
            "عند درجة 50°C تمامًا" to "عند درجة ⟦50°C⟧ تمامًا",
            "إذا كان 2س + 6 = 12، أوجد س" to "إذا كان 2س + 6 = 12، أوجد س",
            "القيمة 10 × 10 × س = 5" to "القيمة 10 × 10 × س = 5",
            "س × −3 = 6" to "س × ⟦−3⟧ = 6",
            "س = 12 − 5" to "س = ⟦12 − 5⟧",
            "8(2√3 + ط)" to "8(⟦2√3⟧ + ط)",
            "س²/س³ + سⁿ⁻¹/سⁿ" to "س²/س³ + سⁿ⟦⁻¹⟧/سⁿ").forEach { (text, want) -> assertEquals(want, marked(Formula.isolate(text))) }

    @Test fun wordsAloneStayAsTheyAre() {
        assertEquals("صنع الغذاء", Formula.shown("صنع الغذاء"))
        assertEquals("\u200Fيزيد ⟦NH₄⁺⟧", marked(Formula.shown("يزيد NH₄⁺")))
    }

    @Test fun brokenLines() {
        val text = "وفق N₂ + 3H₂ ⇌ 2NH₃ عند\n−5\nس"
        val cut = text.indexOf('⇌'); val end = text.indexOf('\n')
        assertEquals(listOf("\u200Fوفق ⟦N₂ + 3H₂⟧", "\u200F⟦⇌ 2NH₃⟧ عند", "⟦−5⟧", "\u200Fس"),
            Formula.rows(text, listOf(0 to cut - 1, cut to end, end + 1 to end + 3, end + 4 to end + 5)).map(::marked))
        assertTrue(Formula.alone("(−1, 5)") && !Formula.alone("س = 5") && !Formula.alone(""))
    }
}
