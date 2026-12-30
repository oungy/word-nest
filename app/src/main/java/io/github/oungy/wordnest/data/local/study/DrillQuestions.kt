package io.github.oungy.wordnest.data.local.study

import io.github.oungy.wordnest.data.wordpacks.decodeReference
import java.text.Normalizer
import kotlin.random.Random

/** Select whole entries, never individual translations from different senses. */
internal object DrillQuestions {
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val formatting = Regex("""\p{Cf}""")
    private val dashes = Regex("""\p{Pd}""")
    private val english = Regex("[a-z]+")
    private val stop = setOf("the", "and", "are", "its", "for", "that", "with", "from", "which", "has",
        "used", "when", "someone", "somebody", "something", "usually", "especially", "often")
    private val placeholders = setOf("unknown", "n/a", "none", "null", "tbd", "暂无", "未知", "暂无释义")

    private fun clean(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(formatting, "").replace(dashes, "-").replace('’', '\'')
        .replace(spaces, " ").trim()

    private fun String.useful() = any { it.isLetter() } && lowercase() !in placeholders

    private fun StudyWord.forms(): List<String> = clean(spelling).lowercase().split('/')
        .map { it.trim() }.filter { form -> form.any { it.isLetter() } }

    // Mask whole regular inflections, not arbitrary words sharing a prefix.
    // Irregular examples without a known form fall back to definition-only recall.
    private fun variants(base: String, part: String) = buildList {
        add(base)
        if (part !in listOf("v.", "n.") || base.length < 3 || !english.matches(base)) return@buildList
        val consonantY = base.endsWith('y') && base[base.lastIndex - 1] !in "aeiou"
        add(when {
            consonantY -> base.dropLast(1) + "ies"
            listOf("ch", "sh", "s", "x", "z", "o").any { base.endsWith(it) } -> base + "es"
            else -> base + "s"
        })
        if (part == "v.") {
            val stem = base.removeSuffix("e")
            add(if (consonantY) base.dropLast(1) + "ied" else stem + "ed")
            add(stem + "ing")
            if (base.last() in "bdglmnprt" && base[base.lastIndex - 1] in "aeiou") {
                add(base + base.last() + "ed")
                add(base + base.last() + "ing")
            }
        }
    }

    /** Omit unsafe cues rather than showing the unmodified translation or another sense. */
    fun safeCue(word: StudyWord, chinese: Boolean): String? {
        val forms = word.forms()
        val source = if (chinese) word.chineseDefinition else word.definition
        val cue = clean(source)
        return source.trim().takeIf { forms.isNotEmpty() && cue.useful() && forms.none { cue.contains(it, ignoreCase = true) } }
    }

    fun cloze(word: StudyWord): String? {
        val forms = word.forms()
        if (forms.isEmpty()) return null
        val example = clean(word.example)
        val terms = forms.flatMap { variants(it, word.partOfSpeech) }
            .sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val pattern = Regex("""(?<![\p{L}\p{N}])(?:$terms)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
        val masked = pattern.replace(example, "____")
        // A base form may also occur inside an inflection or compound. In that case
        // the definition alone is safer than a sentence containing the answer.
        return masked.takeIf { masked != example && masked.useful() &&
            forms.none { masked.contains(it, ignoreCase = true) } }
    }

    private data class Choice(
        val word: StudyWord,
        val forms: List<String>,
        val related: Set<String>,
        val terms: Set<String>,
        val characters: Set<Char>,
    ) {
        fun overlaps(other: Choice): Boolean =
            word.id == other.word.id || forms.any { it in other.related || it in other.terms } ||
                other.forms.any { it in related || it in terms } ||
                characters.any { it in other.characters } || terms.any { it in other.terms }
    }

    private fun choice(word: StudyWord): Choice? {
        val forms = word.forms()
        val en = clean(word.definition).lowercase()
        val zh = clean(word.chineseDefinition).lowercase()
        if (forms.isEmpty() || en.length > 160 || zh.length > 40 || !en.useful() || !zh.useful() ||
            !english.containsMatchIn(en) || zh.none { it in '\u3400'..'\u9fff' } ||
            forms.any { it in zh || it in en }) return null

        val reference = decodeReference(word.reference)
        val related = forms.toMutableSet()
        val terms = mutableSetOf<String>()
        val characters = mutableSetOf<Char>()
        fun include(definition: String, chinese: String) {
            english.findAll(definition).map { it.value }.filterTo(terms) { it.length > 2 && it !in stop }
            for (c in chinese) if (c in '\u3400'..'\u9fff' && c !in "的在和或了地") characters.add(c)
        }
        include(en, zh)
        if (terms.isEmpty() || characters.isEmpty()) return null
        reference?.synonyms?.mapTo(related) { clean(it).lowercase() }
        reference?.family?.mapTo(related) { clean(it.substringBefore('(')).lowercase() }
        // Exclude distractors that match even an alternative meaning of the prompt.
        reference?.senses?.forEach { include(it.en.lowercase(), it.zh) }
        return Choice(word, forms, related, terms, characters)
    }

    fun options(word: StudyWord, pool: List<StudyWord>, seed: Int): List<StudyWord> {
        val part = word.partOfSpeech.trim()
        if (pool.size < 3 || !part.useful()) return emptyList()
        val target = choice(word) ?: return emptyList()
        if (pool.any { it.id != word.id && it.forms().any { form -> form in target.forms } }) return emptyList()
        val random = Random(seed)
        val chosen = mutableListOf(target)
        for (candidate in pool.shuffled(random)) {
            if (candidate.partOfSpeech.trim() != part || candidate.id == word.id) continue
            val distractor = choice(candidate) ?: continue
            if (chosen.any { it.overlaps(distractor) }) continue
            chosen.add(distractor)
            if (chosen.size == 4) return chosen.map { it.word }.shuffled(random)
        }
        return emptyList()
    }
}
