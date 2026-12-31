package vn.voicepebble.bench.core

// Reasons not to replace words without asking. Not rules that correct anything, and no exceptions for single sentences.
// Both languages together, because people mix them. When in doubt a word is on the list: the cost is one more suggestion.
private val NEGATIONS = ("không chưa chẳng chả đừng chớ khỏi " +
    "not no never none nobody nothing nowhere neither nor without cannot").split(" ").toSet()
private val NUMBERS = ("một mốt hai ba bốn tư năm lăm nhăm sáu bảy bẩy tám chín mười mươi chục trăm nghìn ngàn vạn triệu tỷ tỉ rưỡi nửa lẻ linh " +
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen " +
    "twenty thirty forty fifty sixty seventy eighty ninety hundred thousand million billion dozen half quarter once twice " +
    "first second third fourth fifth sixth seventh eighth ninth tenth").split(" ").toSet()

/**
 * All reasons to keep the old text, whether or not a [Caution] asks for them. At the end of the live pass a number or a name
 * behind the last word seen is only speech that went on. A negation there turns the whole sentence around, so it counts,
 * unless [spoken]: while recording nobody has stopped and read the sentence yet.
 */
internal fun doubts(before: String, after: String, role: Role, spoken: Boolean = false): Set<Doubt> {
    val all = risks(before, after)
    if (role == Role.Second) return all
    val seen = risks(before, after, added = false)
    return all.filter { it in seen || it == Doubt.Negation && !spoken }.toSet() + listOfNotNull(Doubt.Lost.takeIf { beginning(before, after) != null })
}

private val Word.pieces get() = bare.replace('’', '\'').split('-', '–', '/')
private val String.negates get() = this in NEGATIONS || endsWith("n't")
internal val Word.negates get() = pieces.any { it.negates }

/** The first words of [before] if [after] has nothing new and only lacks them. */
internal fun beginning(before: String, after: String): String? {
    val old = words(before).map { it.key }
    val new = words(after).map { it.key }
    if (new.isEmpty() || new.size >= old.size || old.drop(old.size - new.size) != new) return null
    return words(before).take(old.size - new.size).joinToString(" ") { it.raw }
}

/**
 * What a change from [before] to [after] touches on either side: a negation, a digit or a number in words, or a word with
 * a capital that may be a name. The first word of a sentence has a capital anyway. It may still be a name, so it counts.
 * Without [added], words that only follow the last one of [before] are left out.
 */
fun risks(before: String, after: String, added: Boolean = true): Set<Doubt> {
    val result = sortedSetOf<Doubt>()
    for (part in difference(before, after)) if (part.kind != Kind.Format && (added || part.kind != Kind.Append)) for (word in words(part.before) + words(part.after)) {
        // Hyphens and dashes join words the lists know one by one.
        for (piece in word.pieces) {
            if (piece.negates) result += Doubt.Negation
            if (piece in NUMBERS || piece.any { it.isDigit() }) result += Doubt.Number
        }
        if (word.raw.any { it.isUpperCase() }) result += Doubt.Name
    }
    return result
}
