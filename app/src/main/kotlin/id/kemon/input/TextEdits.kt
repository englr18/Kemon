package id.kemon.input

import org.json.JSONObject

/**
 * One committed IME edit, ready to replay on the PC: [deleteBefore]
 * grapheme clusters are deleted first (one Backspace press per cluster —
 * an emoji with a ZWJ sequence, or a letter with combining marks, is one
 * cluster), then [text] is inserted verbatim as Unicode.
 *
 * The generated `toString` would print the typed text, so it is redacted:
 * typed text must never reach a log (SPEC section 12).
 */
data class TextEdit(val text: String, val deleteBefore: Int) {
    val isEmpty: Boolean get() = deleteBefore == 0 && text.isEmpty()

    override fun toString(): String =
        "TextEdit(text=<redacted>, deleteBefore=$deleteBefore)"
}

/**
 * The `input` payload for a committed text edit on the control channel:
 * `{"kind":"text","text":"café 😀","deleteBefore":0}`. The text is sent as
 * Unicode characters, never as host keycodes, so the PC keyboard layout
 * does not change the result (SPEC section 5).
 */
internal fun textPayload(text: String, deleteBefore: Int): String =
    JSONObject()
        .put("kind", "text")
        .put("text", text)
        .put("deleteBefore", deleteBefore)
        .toString()

/**
 * FR-07: the difference between what the keyboard field already sent
 * ([alreadySent]) and its new committed value ([now]), expressed as the
 * edit that turns the former into the latter *at the end of the PC text*:
 * only the common prefix is kept, the old suffix is deleted (Backspaces)
 * and the new suffix inserted. A prefix/suffix diff would be smaller, but
 * the PC cursor sits at the end of the sent text — a mid-field insertion
 * replayed as a bare insertion would land in the wrong place, so the
 * suffix is re-sent. That model assumes the PC cursor stays at the end of
 * the sent text in the same field; moving focus on the PC is a known 1.0
 * limitation of the mirror model (the Phone cannot see the PC cursor).
 *
 * The field's text is transient UI state only — never persisted or logged.
 */
object TextEdits {
    /** Mirror bound: past this many chars the oldest clusters are dropped. */
    const val MAX_MIRROR_CHARS: Int = 8_192

    /** Clusters kept when the mirror is trimmed to [MAX_MIRROR_CHARS]. */
    const val KEPT_CLUSTERS_AFTER_TRIM: Int = 4_096

    fun diff(alreadySent: String, now: String): TextEdit {
        if (alreadySent == now) return TextEdit("", 0)

        val oldClusters = clusters(alreadySent)
        val newClusters = clusters(now)

        var prefix = 0
        val maxPrefix = minOf(oldClusters.size, newClusters.size)
        while (prefix < maxPrefix && oldClusters[prefix] == newClusters[prefix]) prefix++

        val deleted = oldClusters.size - prefix
        val inserted = newClusters.subList(prefix, newClusters.size).joinToString("")
        return TextEdit(text = inserted, deleteBefore = deleted)
    }

    /**
     * Bound the in-memory mirror: when [text] grows past [MAX_MIRROR_CHARS],
     * drop its oldest grapheme clusters (already sent to the PC, so dropping
     * them from the Phone-side mirror changes nothing there) and return the
     * remainder with the number of chars dropped, for selection adjustment.
     * Whole clusters only — a surrogate pair is never split.
     */
    fun trimMirror(text: String): Pair<String, Int> {
        if (text.length <= MAX_MIRROR_CHARS) return text to 0
        val all = clusters(text)
        if (all.size <= KEPT_CLUSTERS_AFTER_TRIM) return text to 0
        val kept = all.subList(all.size - KEPT_CLUSTERS_AFTER_TRIM, all.size).joinToString("")
        return kept to (text.length - kept.length)
    }

    /**
     * FR-08 mirror sync: the grapheme-cluster boundary before [offset]
     * (or [offset] itself at the start) — the local half of a Backspace
     * press, which deletes one cluster before the mirror's end.
     */
    fun previousGraphemeBoundary(text: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, text.length)
        if (clamped == 0) return 0
        var boundary = 0
        for (end in clusterEnds(text)) {
            if (end >= clamped) break
            boundary = end
        }
        return boundary // 0 when clamped is inside the first cluster
    }

    private fun clusters(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val ends = clusterEnds(text) // leading 0, then each cluster end
        val result = ArrayList<String>(ends.size - 1)
        for (k in 1 until ends.size) {
            result += text.substring(ends[k - 1], ends[k])
        }
        return result
    }

    /**
     * UTF-16 end offsets of the grapheme clusters in [text], in order
     * (always ending at `text.length`).
     *
     * Deliberately NOT `java.text.BreakIterator`: its ZWJ-emoji handling
     * differs between Android's ICU implementation and host JDKs, which made
     * the same tests pass on one machine and fail on CI (issue #32). This
     * segmentation is deterministic and platform-independent. It implements
     * the subset of UAX #29 extended grapheme clusters that typed text
     * exercises: surrogate pairs (one code point, never split), combining
     * marks (general category M), variation selectors, emoji skin-tone
     * modifiers, ZWJ sequences (GB11, relaxed: no pictographic-before-ZWJ
     * requirement), regional-indicator pairs (GB12/13), and CRLF. It is not
     * a full UAX #29 implementation: Indic conjuncts (GB9c), prepend and
     * Hangul Jamo rules are out of scope.
     *
     * GB9 joins to the preceding code point, not to a cluster start: a
     * text-initial combining mark therefore forms its own cluster (there is
     * no base yet), and a mark after any base attaches to that base's
     * cluster. `x` + combining acute is one cluster, deleted by one
     * Backspace.
     */
    private fun clusterEnds(text: String): List<Int> {
        val ends = ArrayList<Int>()
        var i = 0
        var riRun = 0 // consecutive regional indicators ending at i (for GB12/13)
        var prevZwj = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val widthHigh = Character.isHighSurrogate(text[i])
            val isRi = cp in 0x1F1E6..0x1F1FF
            val joinsPrevious = i > 0 && (
                // GB9: Extend, ZWJ, variation selectors, skin-tone modifiers.
                Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
                    Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt() ||
                    Character.getType(cp) == Character.ENCLOSING_MARK.toInt() ||
                    cp == 0x200D ||
                    cp in 0xFE00..0xFE0F ||
                    cp in 0xE0100..0xE01EF ||
                    cp in 0x1F3FB..0x1F3FF ||
                    // GB9b: do not break after a prepend character. Prepend is
                    // rare in typed text; treated as a base here (documented
                    // non-goal above) rather than a join.
                    //
                    // GB11 (relaxed): do not break after ZWJ before a
                    // pictographic-range code point. Strict GB11 also
                    // requires the base before the ZWJ to be extended
                    // pictographic; typed emoji joiners always satisfy it,
                    // and the relaxed form stays deterministic.
                    (prevZwj && isExtendedPictographic(cp)) ||
                    // GB12/13: regional indicators pair up.
                    (isRi && riRun % 2 == 1) ||
                    // GB3: do not break CR x LF.
                    (cp == 0x000A && i > 0 && text[i - 1] == '\r')
                )
            if (!joinsPrevious) {
                ends += i
                riRun = 0
            }
            riRun = if (isRi) riRun + 1 else 0
            prevZwj = cp == 0x200D
            i += if (widthHigh) 2 else 1
        }
        ends += text.length
        return ends
    }

    /**
     * Extended pictographic (UAX #29 property `Extended_Pictographic`),
     * approximated by the ranges emoji actually use: the BMP symbols and
     * dingbats block, and the supplementary planes' pictograph blocks.
     * Skin-tone modifiers and regional indicators live in these ranges but
     * are handled by their own GB rules first; the approximation only ever
     * matters immediately after a ZWJ (GB11).
     */
    private fun isExtendedPictographic(cp: Int): Boolean =
        cp in 0x2000..0x2BFF || cp in 0x1F000..0x1FAFF
}
