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
     * modifiers, tag characters (subdivision flags), ZWNJ, ZWJ sequences
     * (GB11), regional-indicator pairs (GB12/13), and CRLF. RI pairing
     * requires adjacency: an Extend between two regional indicators starts
     * a new pair (GB12/13). It is not a full UAX #29 implementation: Indic
     * conjuncts (GB9c), prepend and Hangul Jamo rules are out of scope.
     * Combining marks are detected via Character.getType, whose Unicode
     * tables vary by platform version for newly assigned code points;
     * stable for the marks typed text exercises.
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
        var clusterHasPicto = false // GB11: this cluster contains a pictographic base so far
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val isRi = cp in 0x1F1E6..0x1F1FF
            // GB9b (prepend) is a documented non-goal: prepend characters are
            // treated as bases, per the KDoc above.
            val joinsPrevious = i > 0 && (
                // GB9: Extend (marks, variation selectors, skin tones, tags)
                // and ZWJ/ZWNJ.
                isExtend(cp) ||
                    cp == 0x200D || cp == 0x200C ||
                    // GB11: Extended_Pictographic Extend* ZWJ x
                    // Extended_Pictographic. Requires a pictographic base
                    // in this cluster before the ZWJ (clusterHasPicto), so
                    // a stray ZWJ after plain text does not swallow the
                    // next emoji.
                    (prevZwj && clusterHasPicto && isExtendedPictographic(cp)) ||
                    // GB12/13: regional indicators pair up (adjacent only).
                    (isRi && riRun % 2 == 1) ||
                    // GB3: do not break CR x LF.
                    (cp == 0x000A && i > 0 && text[i - 1] == '\r')
                )
            if (!joinsPrevious) {
                ends += i
                clusterHasPicto = isExtendedPictographic(cp)
            } else if (isExtendedPictographic(cp) && !prevZwj) {
                // Pictographic arriving via Extend (e.g. a skin-tone
                // modifier scales the base) still counts as the cluster's
                // pictographic base for a later ZWJ; a pictographic after
                // ZWJ joins via GB11 itself.
                clusterHasPicto = true
            }
            riRun = if (isRi) riRun + 1 else 0
            prevZwj = cp == 0x200D
            // charCount, not isHighSurrogate: a lone high surrogate is one
            // UTF-16 unit and must not skip the following character.
            i += Character.charCount(cp)
        }
        ends += text.length
        return ends
    }

    /**
     * GB9 Extend: combining marks (general category M, via [Character.getType]),
     * variation selectors, emoji skin-tone modifiers, and tag characters
     * (U+E0020..E007F, subdivision flags). Some of these already report as
     * marks; the explicit ranges keep the rule intact where a platform's
     * Unicode tables report otherwise.
     */
    private fun isExtend(cp: Int): Boolean {
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() ||
            t == Character.COMBINING_SPACING_MARK.toInt() ||
            t == Character.ENCLOSING_MARK.toInt() ||
            cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF ||
            cp in 0x1F3FB..0x1F3FF ||
            cp in 0xE0020..0xE007F ||
            cp == 0xFF9E || cp == 0xFF9F // halfwidth katakana voiced marks (Lm)
    }

    /**
     * Extended pictographic (UAX #29 property `Extended_Pictographic`),
     * approximated by the blocks emoji actually use, plus the scattered BMP
     * singles. Regional indicators (U+1F1E6..U+1F1FF) are pictographic per
     * UAX #29 but are excluded here: they pair by GB12/13, and counting them
     * would let a stray ZWJ swallow a flag. Only consulted for GB11.
     */
    private fun isExtendedPictographic(cp: Int): Boolean =
        cp == 0x00A9 || cp == 0x00AE || cp == 0x203C || cp == 0x2049 ||
            cp == 0x2122 || cp == 0x2139 || cp == 0x2194 || cp == 0x2195 ||
            cp == 0x2196 || cp == 0x2197 || cp == 0x2198 || cp == 0x2199 ||
            cp == 0x21A9 || cp == 0x21AA || cp == 0x231A || cp == 0x231B ||
            cp == 0x2328 || cp == 0x23CF || cp == 0x23E9 || cp == 0x23EA ||
            cp == 0x23EB || cp == 0x23EC || cp == 0x23ED || cp == 0x23EE ||
            cp == 0x23F0 || cp == 0x23F1 || cp == 0x23F2 || cp == 0x23F3 ||
            cp == 0x23F8 || cp == 0x23F9 || cp == 0x23FA || cp == 0x23FB ||
            cp == 0x23FC || cp == 0x23FD || cp == 0x23FE || cp == 0x24C2 ||
            cp == 0x25AA || cp == 0x25AB || cp == 0x25B6 || cp == 0x25C0 ||
            cp == 0x25FB || cp == 0x25FC || cp == 0x25FD || cp == 0x25FE ||
            cp == 0x2600 || cp == 0x2601 || cp == 0x2602 || cp == 0x2603 ||
            cp == 0x2604 || cp == 0x260E || cp == 0x2610 || cp == 0x2611 ||
            cp == 0x2614 || cp == 0x2615 || cp == 0x2618 || cp == 0x261D ||
            cp == 0x2620 || cp == 0x2622 || cp == 0x2623 || cp == 0x2626 ||
            cp == 0x262A || cp == 0x262E || cp == 0x262F || cp == 0x2638 ||
            cp == 0x2639 || cp == 0x263A || cp == 0x263B || cp == 0x263C ||
            cp == 0x263D || cp == 0x263E || cp == 0x263F || cp == 0x2640 ||
            cp == 0x2642 || cp == 0x2648 || cp == 0x2649 || cp == 0x264A ||
            cp == 0x264B || cp == 0x264C || cp == 0x264D || cp == 0x264E ||
            cp == 0x264F || cp == 0x2650 || cp == 0x2651 || cp == 0x2652 ||
            cp == 0x2653 || cp == 0x265F || cp == 0x2660 || cp == 0x2663 ||
            cp == 0x2665 || cp == 0x2666 || cp == 0x2668 || cp == 0x267B ||
            cp == 0x267E || cp == 0x267F || cp == 0x2692 || cp == 0x2694 ||
            cp == 0x2695 || cp == 0x2696 || cp == 0x2697 || cp == 0x2699 ||
            cp == 0x269B || cp == 0x269C || cp == 0x26A0 || cp == 0x26A1 ||
            cp == 0x26A7 || cp == 0x26AA || cp == 0x26AB || cp == 0x26B0 ||
            cp == 0x26B1 || cp == 0x26BD || cp == 0x26BE || cp == 0x26C4 ||
            cp == 0x26C5 || cp == 0x26C8 || cp == 0x26CE || cp == 0x26CF ||
            cp == 0x26D1 || cp == 0x26D3 || cp == 0x26D4 || cp == 0x26E9 ||
            cp == 0x26EA || cp == 0x26F0 || cp == 0x26F1 || cp == 0x26F2 ||
            cp == 0x26F3 || cp == 0x26F4 || cp == 0x26F5 || cp == 0x26F7 ||
            cp == 0x26F8 || cp == 0x26F9 || cp == 0x26FA || cp == 0x26FD ||
            cp == 0x2702 || cp == 0x2708 || cp == 0x2709 || cp == 0x270C ||
            cp == 0x270D || cp == 0x270F || cp == 0x2712 || cp == 0x2714 ||
            cp == 0x2716 || cp == 0x271D || cp == 0x2721 || cp == 0x2728 ||
            cp == 0x2733 || cp == 0x2734 || cp == 0x2744 || cp == 0x2747 ||
            cp == 0x274C || cp == 0x274E || cp == 0x2753 || cp == 0x2754 ||
            cp == 0x2755 || cp == 0x2757 || cp == 0x2763 || cp == 0x2764 ||
            cp == 0x2795 || cp == 0x2796 || cp == 0x2797 || cp == 0x27A1 ||
            cp == 0x27B0 || cp == 0x27BF || cp == 0x2934 || cp == 0x2935 ||
            cp == 0x2B05 || cp == 0x2B06 || cp == 0x2B07 || cp == 0x2B1B ||
            cp == 0x2B1C || cp == 0x2B50 || cp == 0x2B55 || cp == 0x3030 ||
            cp == 0x303D || cp == 0x3297 || cp == 0x3299 ||
            cp in 0x1F000..0x1F02F || cp in 0x1F0A0..0x1F0FF ||
            cp in 0x1F100..0x1F1AC || cp in 0x1F1E6..0x1F1FF ||
            cp in 0x1F200..0x1F2FF || cp in 0x1F300..0x1F5FF ||
            cp in 0x1F600..0x1F64F || cp in 0x1F650..0x1F67F ||
            cp in 0x1F680..0x1F6FF || cp in 0x1F900..0x1F9FF ||
            cp in 0x1FA70..0x1FAFF
}
