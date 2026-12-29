package com.ibnkabed.gradal

/** A formula with Latin digits or letters is read from the left also inside an Arabic sentence: without this a reaction
 * A → B shows as B → A, and the point (−1, 5) with its sides swapped. A point, vector, set or matrix is one piece with its
 * commas. The arrow ← stays outside: it is written between items read from the right. Only what is drawn passes through
 * here; the stored text never changes. The Swift and Kotlin versions hold the same patterns and the same cases. */
object Formula {
    private val piece = Regex("""(?:[(\[⟨\{](?=[^()\[\]⟨⟩\{\}]*[,،;]|[\[(])(?:[^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]|[(\[⟨\{][^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]*[)\]⟩\}])*[)\]⟩\}]|\|[^|\n\u0600-\u06ff←]*;[^|\n\u0600-\u06ff←]*\||[A-Za-z0-9½⅓⅔¼¾⅕-⅞√∛∜∫∑Σπσα∠~ℓ(\[|]|[²³¹⁰⁴-⁹₀-₉]+(?=[A-Za-z√])|[\-−+](?=[A-Za-z0-9(√]))(?:[(\[⟨\{](?=[^()\[\]⟨⟩\{\}]*[,،;]|[\[(])(?:[^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]|[(\[⟨\{][^()\[\]⟨⟩\{\}\n\u0600-\u060b\u060d-\u06ff←]*[)\]⟩\}])*[)\]⟩\}]|\|[^|\n\u0600-\u06ff←]*;[^|\n\u0600-\u06ff←]*\||[A-Za-z0-9√∛∜∫∑Σ∞πθλµμσαΩΔ∠∘≅∥→⇌~ℓ′`_)\]−+\-*×÷·=<>≤≥≠^°%/ ²³¹⁰⁴-⁹⁻⁺ⁿ₀-₉₋ₓᵢᵣᴬ½⅓⅔¼¾⅕-⅞\u200e]+|[(\[|]|(?<=[0-9])[.,:](?=[0-9]))*""")
    private val signs = Regex("""[\-−+*×÷=<>≤≥≠^√∛∜∫∑Σ∠∘≅∥→⇌′`_/|⁺⁻ⁿ½⅓⅔¼¾⅕-⅞⟨\{]|[(\[].*[,،;]""")
    private val lead = Regex("""^(?:[ =<>≤≥≠+×÷*·^/→⇌]|[\-−]\s)+""")
    private val trail = Regex("""[ =<>≤≥≠+\-−*×÷·^/→⇌]+$""")
    private val arabic = Regex("[\u0600-\u06ff]")
    private val number = Regex("[0-9]+\\.")       // a question's own number keeps the paper's direction
    private const val FRACTIONS = "½⅓⅔¼¾⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞"
    private const val START = '\u2066'
    private const val END = '\u2069'
    private const val RIGHT_TO_LEFT = '\u200F'

    /** The text as it is drawn, line by line: Arabic with its formulas kept whole, or a line with no Arabic read from the left. */
    fun shown(text: String): String = text.split("\n").joinToString("\n") {
        if (it.isBlank()) it else if (arabic.containsMatchIn(it) || number.matches(it)) RIGHT_TO_LEFT + isolate(it) else "$START$it$END"
    }

    fun isolate(text: String): String = piece.replace(text) { m ->
        val run = m.value
        val next = text.getOrNull(m.range.last + 1)
        // 10 + 2م stays as written: its last number belongs to the Arabic letter
        if (run.isNotEmpty() && run.none { it in 'A'..'Z' || it in 'a'..'z' } && run.last() in '0'..'9' && next != null && next in '\u0621'..'\u064a') run else wrap(run)
    }

    private fun wrap(run: String): String {
        val open = ArrayDeque<Int>()
        var cut = -1
        for (i in run.indices) {
            if (run[i] in "([") open.addLast(i) else if (run[i] in ")]") {
                if (open.isEmpty()) { cut = i; break }
                open.removeLast()
            }
        }
        val c = listOfNotNull(cut.takeIf { it >= 0 }, open.firstOrNull()).minOrNull()
        if (c != null) return wrap(run.substring(0, c)) + run[c] + wrap(run.substring(c + 1))       // a bracket whose partner is outside stays outside
        val f = run.replace(trail, "").replace(lead, "")
        if (f.none { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in FRACTIONS } || !signs.containsMatchIn(f)) return run
        val at = run.indexOf(f)
        return run.substring(0, at) + START + f + END + run.substring(at + f.length)
    }

    /** The lines [text] was broken into (start to end), each as it is drawn: a formula broken between two lines stays a formula
     * in both. The marks have no width and are added after the break, so nothing moves. */
    fun rows(text: String, lines: List<Pair<Int, Int>>): List<String> {
        val runs = ArrayList<Pair<Int, Int>>(); val right = HashSet<Int>()
        var i = 0; var opened = 0
        for (c in shown(text)) when {
            i < text.length && c == text[i] -> i++
            c == START -> opened = i
            c == END -> runs += opened to i
            c == RIGHT_TO_LEFT -> right += i
        }
        return lines.map { (from, to) ->
            val out = StringBuilder(if (text.lastIndexOf('\n', from - 1) + 1 in right) "$RIGHT_TO_LEFT" else "")
            var at = from
            for ((a, b) in runs) if (b > from && a < to) {
                val s = maxOf(a, from); val e = minOf(b, to)
                out.append(text, at, s).append(START).append(text, s, e).append(END)
                at = e
            }
            out.append(text, at, to).toString()
        }
    }

    /** A field holding a formula alone is written and read from the left. */
    fun alone(text: String) = text.any { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' } && !arabic.containsMatchIn(text)
}
