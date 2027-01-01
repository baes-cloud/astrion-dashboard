package com.custom.astrion.voice

import java.text.Normalizer

/**
 * Turns dictated text into one shell command that types it on a Google TV,
 * run there by HA's `androidtv.adb_command`.
 *
 * The command looks at what's in front first:
 *  - Plex's TV search has its own letter grid and ignores `input text`, so
 *    the letters are tapped (they never move). The old search is cleared first.
 *  - Anywhere else in Plex there's nothing to type into: reports [Outcome.PLEX].
 *  - Other apps get `input text`, but only while the TV's keyboard is up. With
 *    no text box, the letters would act as shortcut keys.
 *
 * It ends by echoing a token and the outcome, which HA puts in the entity's
 * `adb_response` attribute.
 */
object TvTyping {
    enum class Outcome { TYPED, PLEX, NO_TEXT_BOX }

    /** HA cuts an adb command off at about 9 s; each letter is its own tap. */
    private const val MAX_CHARS = 80

    private const val PLEX_KEYS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890"
    private val PLEX_X = intArrayOf(62, 134, 206, 277, 348, 418)
    private const val PLEX_TOP = 168
    private const val PLEX_ROW = 72
    private const val PLEX_SPACE = "98 600"
    private const val PLEX_CLEAR = "383 600"

    /**
     * Speech is untrusted input to a shell on the TV, so this is an allow-list:
     * nothing that survives it means anything inside double quotes.
     */
    fun clean(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace('’', '\'').replace('‘', '\'')
            .replace('–', '-').replace('—', '-')
            .replace(Regex("""\s+"""), " ")
            .filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " '&,.:?-@" }
            // Speech-to-text ends a title like a sentence.
            .trim().trimEnd('.', ',', '?', ':').trim()
            .take(MAX_CHARS).trim()

    /** The tap points for [cleaned] on Plex's grid; anything it has no key for is left out. */
    internal fun plexTaps(cleaned: String): List<String> =
        cleaned.replace("&", " and ").replace('-', ' ').uppercase()
            .filter { it == ' ' || it in PLEX_KEYS }
            .replace(Regex(" +"), " ").trim()
            .take(MAX_CHARS)
            .map { c ->
                if (c == ' ') return@map PLEX_SPACE
                val i = PLEX_KEYS.indexOf(c)
                "${PLEX_X[i % PLEX_X.size]} ${PLEX_TOP + PLEX_ROW * (i / PLEX_X.size)}"
            }

    /** Null when nothing in [text] can be typed. [token] must be plain letters and digits. */
    fun command(text: String, token: String): String? {
        val cleaned = clean(text)
        val taps = plexTaps(cleaned)
        if (taps.isEmpty()) return null
        val points = (listOf(PLEX_CLEAR) + taps).joinToString(" ") { "\"$it\"" }
        val typed = cleaned.replace(" ", "%s")
        return "case \"\$(dumpsys window | grep mCurrentFocus)\" in " +
            "*com.plexapp.android/*SearchTvActivity*) for p in $points; do input tap \$p; done; echo $token:TYPED;; " +
            "*com.plexapp.android/*) echo $token:PLEX;; " +
            "*) if dumpsys input_method | grep -q mInputShown=true; " +
            "then input text \"$typed\"; echo $token:TYPED; else echo $token:NO_TEXT_BOX; fi;; esac"
    }

    /** What the TV said for [token], or null if [response] isn't the answer to it. */
    fun outcome(response: String?, token: String): Outcome? =
        Outcome.entries.firstOrNull { response?.contains("$token:${it.name}") == true }
}
