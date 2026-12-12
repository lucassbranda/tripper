package com.example.opendash.dash.map
import org.junit.Assert.*
import org.junit.Test
class MapThemeTest {
    @Test fun explicitModesIgnoreSystem() {
        assertFalse(MapTheme.LIGHT.isDark(true))
        assertFalse(MapTheme.LIGHT.isDark(false))
        assertTrue(MapTheme.DARK.isDark(false))
        assertTrue(MapTheme.DARK.isDark(true))
    }
    @Test fun autoFollowsAndroid() {
        assertTrue(MapTheme.AUTO.isDark(true))
        assertFalse(MapTheme.AUTO.isDark(false))
    }
    @Test fun persistentDefault() {
        assertEquals(MapTheme.DARK,MapTheme.fromPreference(null))
        assertEquals(MapTheme.DARK,MapTheme.fromPreference("invalid"))
        assertEquals(MapTheme.LIGHT,MapTheme.fromPreference("LIGHT"))
        assertEquals(MapTheme.AUTO,MapTheme.fromPreference("AUTO"))
    }
}
