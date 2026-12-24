package com.passiondrive.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCommandParserTest {

    @Test
    fun parse_systemNavigationAndPanelCommands() {
        val home = LocalCommandParser.parse("go home")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, home?.toolName)
        assertEquals("home", home?.args?.get("key"))

        val back = LocalCommandParser.parse("go back")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, back?.toolName)
        assertEquals("back", back?.args?.get("key"))

        val recents = LocalCommandParser.parse("recents")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, recents?.toolName)
        assertEquals("recents", recents?.args?.get("key"))

        val notifications = LocalCommandParser.parse("notifications")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, notifications?.toolName)
        assertEquals("notifications", notifications?.args?.get("key"))

        // "open notifications" must map to system panel key, not open_app
        val openNotifications = LocalCommandParser.parse("open notifications")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, openNotifications?.toolName)
        assertEquals("notifications", openNotifications?.args?.get("key"))

        val quickSettings = LocalCommandParser.parse("quick settings")
        assertEquals(PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY, quickSettings?.toolName)
        assertEquals("quick_settings", quickSettings?.args?.get("key"))
    }

    @Test
    fun parse_openAppCommands() {
        val settings = LocalCommandParser.parse("open settings")
        assertEquals(PassionToolRegistry.TOOL_OPEN_APP, settings?.toolName)
        assertEquals("settings", settings?.args?.get("app_name"))

        val chrome = LocalCommandParser.parse("launch Google Chrome")
        assertEquals(PassionToolRegistry.TOOL_OPEN_APP, chrome?.toolName)
        assertEquals("Google Chrome", chrome?.args?.get("app_name"))
    }

    @Test
    fun parse_scrollDirections() {
        for (dir in listOf("down", "up", "left", "right")) {
            val parsed = LocalCommandParser.parse("scroll ${dir.uppercase()}")
            assertEquals(PassionToolRegistry.TOOL_SCROLL, parsed?.toolName)
            assertEquals(dir, parsed?.args?.get("direction"))
        }
    }

    @Test
    fun parse_gestureCommandsAndCoordinateClamping() {
        val tap = LocalCommandParser.parse("tap 500 500")
        assertEquals(PassionToolRegistry.TOOL_TAP, tap?.toolName)
        assertEquals("500", tap?.args?.get("x"))
        assertEquals("500", tap?.args?.get("y"))

        val tapClamped = LocalCommandParser.parse("click 1500, 2000")
        assertEquals(PassionToolRegistry.TOOL_TAP, tapClamped?.toolName)
        assertEquals("1000", tapClamped?.args?.get("x"))
        assertEquals("1000", tapClamped?.args?.get("y"))

        val tapCenter = LocalCommandParser.parse("tap center")
        assertEquals(PassionToolRegistry.TOOL_TAP, tapCenter?.toolName)
        assertEquals("500", tapCenter?.args?.get("x"))
        assertEquals("500", tapCenter?.args?.get("y"))

        val doubleTap = LocalCommandParser.parse("double tap 300 400")
        assertEquals(PassionToolRegistry.TOOL_DOUBLE_TAP, doubleTap?.toolName)
        assertEquals("300", doubleTap?.args?.get("x"))
        assertEquals("400", doubleTap?.args?.get("y"))

        val longPress = LocalCommandParser.parse("long press 200 200")
        assertEquals(PassionToolRegistry.TOOL_LONG_PRESS, longPress?.toolName)
        assertEquals("200", longPress?.args?.get("x"))
        assertEquals("200", longPress?.args?.get("y"))
        assertEquals("600", longPress?.args?.get("duration_ms"))

        val longPressCustom = LocalCommandParser.parse("hold 200 200 1200")
        assertEquals("1200", longPressCustom?.args?.get("duration_ms"))

        val swipe = LocalCommandParser.parse("swipe 100 800 100 200")
        assertEquals(PassionToolRegistry.TOOL_SWIPE, swipe?.toolName)
        assertEquals("100", swipe?.args?.get("start_x"))
        assertEquals("800", swipe?.args?.get("start_y"))
        assertEquals("100", swipe?.args?.get("end_x"))
        assertEquals("200", swipe?.args?.get("end_y"))
    }

    @Test
    fun parse_typeTextPreservesCaseAndSpacing() {
        val parsed = LocalCommandParser.parse("type Hello   World!")
        assertEquals(PassionToolRegistry.TOOL_TYPE_TEXT, parsed?.toolName)
        assertEquals("Hello   World!", parsed?.args?.get("text"))
        assertEquals("false", parsed?.args?.get("submit"))

        val call = parsed!!.toFunctionCall("c1")
        assertEquals("Hello   World!", call.stringArg("text"))
        assertEquals(false, call.booleanArg("submit"))
    }

    @Test
    fun parse_visualAnnotationCommands() {
        val circle = LocalCommandParser.parse("circle 500 500 Tap here")
        assertEquals(PassionToolRegistry.TOOL_ANNOTATE_SCREEN, circle?.toolName)
        assertEquals("circle", circle?.args?.get("shape"))
        assertEquals("500", circle?.args?.get("x"))
        assertEquals("500", circle?.args?.get("y"))
        assertEquals("Tap here", circle?.args?.get("label"))

        val highlightCenter = LocalCommandParser.parse("highlight center")
        assertEquals(PassionToolRegistry.TOOL_ANNOTATE_SCREEN, highlightCenter?.toolName)
        assertEquals("circle", highlightCenter?.args?.get("shape"))
        assertEquals("500", highlightCenter?.args?.get("x"))
        assertEquals("500", highlightCenter?.args?.get("y"))

        val box = LocalCommandParser.parse("box 250 350 Menu")
        assertEquals(PassionToolRegistry.TOOL_ANNOTATE_SCREEN, box?.toolName)
        assertEquals("box", box?.args?.get("shape"))
        assertEquals("250", box?.args?.get("x"))
        assertEquals("350", box?.args?.get("y"))
        assertEquals("Menu", box?.args?.get("label"))

        val arrow = LocalCommandParser.parse("arrow 600 600 Look here")
        assertEquals(PassionToolRegistry.TOOL_ANNOTATE_SCREEN, arrow?.toolName)
        assertEquals("arrow", arrow?.args?.get("shape"))
        assertEquals("460", arrow?.args?.get("x"))
        assertEquals("460", arrow?.args?.get("y"))
        assertEquals("600", arrow?.args?.get("end_x"))
        assertEquals("600", arrow?.args?.get("end_y"))
        assertEquals("Look here", arrow?.args?.get("label"))

        val label = LocalCommandParser.parse("label 120 240 Important")
        assertEquals(PassionToolRegistry.TOOL_ANNOTATE_SCREEN, label?.toolName)
        assertEquals("label", label?.args?.get("shape"))
        assertEquals("Important", label?.args?.get("label"))

        val clear = LocalCommandParser.parse("clear")
        assertEquals(PassionToolRegistry.TOOL_CLEAR_ANNOTATIONS, clear?.toolName)
    }

    @Test
    fun parse_inspectWaitAndUnrecognizedCommands() {
        val inspect = LocalCommandParser.parse("inspect")
        assertEquals(PassionToolRegistry.TOOL_GET_SCREEN_ELEMENTS, inspect?.toolName)

        val wait = LocalCommandParser.parse("wait 500")
        assertEquals(PassionToolRegistry.TOOL_WAIT, wait?.toolName)
        assertEquals("500", wait?.args?.get("duration_ms"))

        val waitClamped = LocalCommandParser.parse("wait 99999ms")
        assertEquals("5000", waitClamped?.args?.get("duration_ms"))

        // Typed conversion via toFunctionCall
        val waitCall = wait!!.toFunctionCall("w1")
        assertEquals(500, waitCall.intArg("duration_ms"))

        // Unrecognized & blank inputs return null
        assertNull(LocalCommandParser.parse(""))
        assertNull(LocalCommandParser.parse("   "))
        assertNull(LocalCommandParser.parse("do a backflip on mars"))
        assertTrue(LocalCommandParser.helpText().isNotBlank())
        assertNotNull(LocalCommandParser.parse("tap 10 20"))
    }
}
