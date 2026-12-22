package id.kemon.input

import java.text.BreakIterator

/**
 * One committed IME edit, ready to replay on the PC: [backspaces] deletes
 * (one per grapheme cluster — an emoji with a ZWJ sequence, or a letter with
 * combining marks, is one cluster and one PC Backspace press), then [text]
 * is inserted verbatim as Unicode.
 */
data class TextEdit(val backspaces: Int, val text: String) {
    val isEmpty: Boolean get() = backspaces == 0 && text.isEmpty()
}

/**
 * FR-07: the difference between what the keyboard field already sent
 * ([alreadySent]) and its new committed value ([now]), expressed as the
 * edit that turns the former into the latter on the PC. The common prefix
 * and suffix (compared by grapheme cluster, so a surrogate pair or ZWJ
 * sequence is never split) are already on the PC; only the middle differs.
 *
 * The field's text is transient UI state only — never persisted or logged.
 */
object TextEdits {
    fun diff(alreadySent: String, now: String): TextEdit {
        if (alreadySent == now) return TextEdit(0, "")

        val oldClusters = clusters(alreadySent)
        val newClusters = clusters(now)

        var prefix = 0
        val maxPrefix = minOf(oldClusters.size, newClusters.size)
        while (prefix < maxPrefix && oldClusters[prefix] == newClusters[prefix]) prefix++

        var suffix = 0
        val maxSuffix = minOf(oldClusters.size - prefix, newClusters.size - prefix)
        while (suffix < maxSuffix &&
            oldClusters[oldClusters.size - 1 - suffix] == newClusters[newClusters.size - 1 - suffix]
        ) {
            suffix++
        }

        val deleted = oldClusters.size - prefix - suffix
        val inserted = newClusters.subList(prefix, newClusters.size - suffix).joinToString("")
        return TextEdit(backspaces = deleted, text = inserted)
    }

    private fun clusters(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val result = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return result
    }
}
