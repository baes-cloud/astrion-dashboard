package com.custom.astrion.input

import com.custom.astrion.config.HotkeyConfig
import com.custom.astrion.config.TvProfile
import com.custom.astrion.config.TvRoutingOptions
import com.custom.astrion.ha.EntityState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TvFocusTest {

    private val club = TvProfile(
        id = "club",
        label = "Club TV",
        remoteEntity = "remote.the_club_tvv",
        mediaEntity = "media_player.the_club_tvv",
        adbEntity = "media_player.club_android_tv_10_0_0_248_club_tv",
        playEntity = "media_player.plex_plex_for_android_tv_tv",
        artEntities = listOf("media_player.the_club_tv"),
        volumeMode = "media_player",
        volumeEntity = "media_player.club",
        cornerButton = true,
    )

    private val bedroom = TvProfile(
        id = "bedroom",
        label = "Bedroom TV",
        remoteEntity = "remote.master_bedroom_tv",
        mediaEntity = "media_player.master_bedroom_tv_3",
        adbEntity = null,
        playEntity = null,
        artEntities = listOf("media_player.master_bedroom_tv"),
        volumeMode = "remote",
        volumeEntity = "remote.master_bedroom_tv",
        cornerButton = false,
    )

    private val routing = TvRoutingOptions(
        roomEntity = "sensor.astrion_141_tv_target",
        bedroomState = "bedroom",
        club = club,
        bedroom = bedroom,
    )

    @Before
    fun setUp() {
        TvFocus.clearOverride()
        TvFocus.setOptions(routing)
    }

    @After
    fun tearDown() {
        TvFocus.clearOverride()
        TvFocus.setOptions(TvRoutingOptions(null, "bedroom", null, null))
    }

    private fun state(value: String) =
        EntityState("sensor.astrion_141_tv_target", value, kotlinx.serialization.json.JsonObject(emptyMap()))

    @Test
    fun defaultsToClubForNonBedroomOrUnknown() {
        assertEquals("club", TvFocus.activeProfile { null }?.id)
        assertEquals("club", TvFocus.activeProfile { state("club") }?.id)
        assertEquals("club", TvFocus.activeProfile { state("kitchen") }?.id)
        assertEquals("club", TvFocus.activeProfile { state("unknown") }?.id)
        assertEquals("club", TvFocus.activeProfile { state("unavailable") }?.id)
    }

    @Test
    fun selectsBedroomOnlyWhenRoomMatches() {
        assertEquals("bedroom", TvFocus.activeProfile { state("bedroom") }?.id)
        assertEquals("bedroom", TvFocus.activeProfile { state("Bedroom") }?.id)
    }

    @Test
    fun manualOverrideTakesPrecedenceAndClears() {
        TvFocus.select("bedroom")
        assertEquals("bedroom", TvFocus.activeProfile { state("club") }?.id)

        TvFocus.select("club")
        assertEquals("club", TvFocus.activeProfile { state("bedroom") }?.id)

        TvFocus.clearOverride()
        assertEquals("bedroom", TvFocus.activeProfile { state("bedroom") }?.id)
    }

    @Test
    fun bedroomCanBePinnedFromTheBedroomAndStaysWhenCarriedOut() {
        TvFocus.select("bedroom")
        assertEquals("bedroom", TvFocus.manualOverride.value)
        assertEquals("bedroom", TvFocus.activeProfile { state("bedroom") }?.id)
        assertEquals("bedroom", TvFocus.activeProfile { state("club") }?.id)

        TvFocus.select(null)
        assertEquals("club", TvFocus.activeProfile { state("club") }?.id)
    }

    @Test
    fun extractsAppPackageFromAdbMonkeyHotkey() {
        val hk = HotkeyConfig(
            key = "CUSTOM_2",
            service = "androidtv.adb_command",
            entityId = "media_player.club_android_tv_10_0_0_248_club_tv",
            data = mapOf(
                "command" to "input keyevent KEYCODE_WAKEUP; monkey -p com.plexapp.android -c android.intent.category.LEANBACK_LAUNCHER 1; sleep 1",
            ),
        )
        assertEquals("com.plexapp.android", TvFocus.resolveAppActivity(hk))

        val explicit = HotkeyConfig(
            key = "CUSTOM_3",
            service = "androidtv.adb_command",
            data = mapOf("activity" to "au.net.abc.iview"),
        )
        assertEquals("au.net.abc.iview", TvFocus.resolveAppActivity(explicit))

        val nonApp = HotkeyConfig(
            key = "HOME",
            service = "androidtv.adb_command",
            data = mapOf("command" to "input keyevent KEYCODE_WAKEUP; cmd hdmi_control onetouchplay"),
        )
        assertNull(TvFocus.resolveAppActivity(nonApp))
    }

    private fun withScripts(vararg scripts: String) =
        TvFocus.setOptions(routing.copy(targetScripts = scripts.toList()))

    @Test
    fun targetScriptsGetTheActiveTvAsVariables() {
        withScripts("script.tv_open_app")
        val data = mapOf("variables" to mapOf("package" to "au.net.abc.iview", "picker" to "ProfileSwitchActivity"))

        val bed = TvFocus.scriptTargetData("script.turn_on", "script.tv_open_app", data) { state("bedroom") }!!
        @Suppress("UNCHECKED_CAST")
        val vars = bed["variables"] as Map<String, Any?>
        assertEquals("bedroom", vars["tv"])
        assertEquals("remote.master_bedroom_tv", vars["tv_remote"])
        assertEquals("media_player.master_bedroom_tv_3", vars["tv_media"])
        // No adb on this bedroom profile: left out so the script's default applies.
        assertTrue("tv_adb" !in vars)
        assertEquals("au.net.abc.iview", vars["package"])

        val clubVars = TvFocus.scriptTargetData("script.turn_on", "script.tv_open_app", data) { state("club") }!!
        @Suppress("UNCHECKED_CAST")
        assertEquals("media_player.club_android_tv_10_0_0_248_club_tv", (clubVars["variables"] as Map<String, Any?>)["tv_adb"])
    }

    @Test
    fun configVariablesWinOverTheRoom() {
        withScripts("script.tv_open_app")
        val data = mapOf("variables" to mapOf("tv" to "club", "package" to "x"))
        val out = TvFocus.scriptTargetData("script.turn_on", "script.tv_open_app", data) { state("bedroom") }!!
        @Suppress("UNCHECKED_CAST")
        assertEquals("club", (out["variables"] as Map<String, Any?>)["tv"])
    }

    @Test
    fun directScriptCallsTakeTopLevelVariables() {
        withScripts("script.tv_bbc_news")
        val out = TvFocus.scriptTargetData("script.tv_bbc_news", null, emptyMap()) { state("bedroom") }!!
        assertEquals("bedroom", out["tv"])
    }

    @Test
    fun otherCallsAndUnlistedScriptsAreLeftAlone() {
        assertNull(TvFocus.scriptTargetData("script.turn_on", "script.tv_open_app", emptyMap()) { state("bedroom") })
        withScripts("script.tv_open_app")
        assertNull(TvFocus.scriptTargetData("script.turn_on", "script.long_lights", emptyMap()) { state("bedroom") })
        assertNull(TvFocus.scriptTargetData("light.toggle", "script.tv_open_app", emptyMap()) { state("bedroom") })
        // Routing off (no room entity): nothing added.
        TvFocus.setOptions(routing.copy(roomEntity = null, targetScripts = listOf("script.tv_open_app")))
        assertNull(TvFocus.scriptTargetData("script.turn_on", "script.tv_open_app", emptyMap()) { state("bedroom") })
    }

    @Test
    fun buttonTilesCallingTargetScriptsAreRewrittenInBothRooms() {
        withScripts("script.tv_open_app")
        val data = mapOf("variables" to mapOf("package" to "com.plexapp.android"))
        val call = TvFocus.rewriteButtonCall("script.turn_on", "script.tv_open_app", data, "Plex") { state("club") }
        assertEquals("script.tv_open_app", call?.entityId)
        val vars = call!!.data["variables"] as kotlinx.serialization.json.JsonObject
        assertEquals("club", (vars["tv"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("com.plexapp.android", (vars["package"] as kotlinx.serialization.json.JsonPrimitive).content)
    }
}
