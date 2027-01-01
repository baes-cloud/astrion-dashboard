package com.custom.astrion.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvTypingTest {
    @Test
    fun tapsMatchTheGridMeasuredOnTheClubTv() {
        assertEquals(
            listOf("134 384", "134 240", "348 168", "98 600", "62 312", "62 168", "134 384", "418 312", "206 240", "418 384"),
            TvTyping.plexTaps("The Matrix"),
        )
        assertEquals(listOf("206 456", "418 528"), TvTyping.plexTaps("10"))
    }

    @Test
    fun cleanDropsSentenceEndingAndAccents() {
        assertEquals("The Matrix", TvTyping.clean(" The  Matrix. "))
        assertEquals("Amelie", TvTyping.clean("Amélie"))
        assertEquals("Ocean's Eleven", TvTyping.clean("Ocean’s Eleven"))
    }

    @Test
    fun nothingTheShellActsOnSurvives() {
        val nasty = "a\"; reboot; \$(reboot) `reboot` \\ | > < %s ! * \n b"
        assertFalse(TvTyping.clean(nasty).any { it in "\";\$()`\\|><%!*\n" })
        val cmd = TvTyping.command(nasty, "t1")!!
        assertTrue(cmd.contains("input text \"a%sreboot%sreboot%sreboot"))
    }

    @Test
    fun plexSpellsOutWhatItHasNoKeyFor() {
        assertEquals(TvTyping.plexTaps("Will and Grace"), TvTyping.plexTaps("Will & Grace"))
        assertEquals(TvTyping.plexTaps("Spider Man"), TvTyping.plexTaps("Spider-Man"))
        assertEquals(TvTyping.plexTaps("Oceans"), TvTyping.plexTaps("Ocean's"))
    }

    @Test
    fun nothingTypeableIsNoCommand() {
        assertNull(TvTyping.command("", "t1"))
        assertNull(TvTyping.command("... 日本", "t1"))
    }

    @Test
    fun longTextIsCapped() = assertTrue(TvTyping.plexTaps(TvTyping.clean("word & ".repeat(60))).size <= 80)

    @Test
    fun outcomeOnlyAnswersItsOwnToken() {
        assertEquals(TvTyping.Outcome.TYPED, TvTyping.outcome("t2:TYPED", "t2"))
        assertEquals(TvTyping.Outcome.NO_TEXT_BOX, TvTyping.outcome("t2:NO_TEXT_BOX", "t2"))
        assertNull(TvTyping.outcome("t1:TYPED", "t2"))
        assertNull(TvTyping.outcome(null, "t2"))
    }
}
