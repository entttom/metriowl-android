package com.metriowl.settings

import com.metriowl.core.*
import org.junit.Assert.*
import org.junit.Test

class NotificationSettingsTest {
    @Test fun overnightQuietPeriodAndInputValidation() {
        val patch = quietPatch("22:00", "07:00", "Europe/Vienna")!!
        assertEquals("22:00", patch.str("quietStart"))
        assertEquals("07:00", patch.str("quietEnd"))
        assertEquals("Europe/Vienna", patch.str("timezone"))
        for (bad in listOf("24:00", "-1:15", "10:60", "7:1", "25", ""))
            assertNull(quietPatch(bad, "06:00", "Europe/Vienna"))
        assertNull(quietPatch("07:00", "18:61", "Europe/Vienna"))
    }

    @Test fun onlyTheRequestedMatrixCellChanges() {
        val original = json("type" to "new_review", "channel" to "push", "enabled" to true, "class" to "info")
        val patch = cellPatch(original, false)
        val changed = patch.list("matrix").single()
        assertEquals("push", changed.str("channel"))
        assertEquals("new_review", changed.str("type"))
        assertFalse(changed.optBoolean("enabled", true))
        assertFalse(changed.has("class"))
        assertEquals(1, patch.length())
        assertTrue(original.optBoolean("enabled"))
    }

    @Test fun changingOneMutePreservesOtherIds() {
        val initial = setOf("a", "z")
        assertEquals(setOf("a","b","z"), mutePatch(initial, "b", true).strings("mutedAppIds"))
        assertEquals(setOf("a"), mutePatch(initial, "z", false).strings("mutedAppIds"))
    }
}
