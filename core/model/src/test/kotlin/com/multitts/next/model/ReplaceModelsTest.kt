package com.multitts.next.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplaceModelsTest {
    @Test
    fun reservedGroupNameAndIdAreStable() {
        assertEquals(ReplaceGroup.UNGROUPED_NAME, ReplaceGroup.normalizedName(" \u3000 "))
        assertEquals("数字", ReplaceGroup.normalizedName(" 数字 "))
        assertTrue(ReplaceGroup(ReplaceGroup.UNGROUPED_ID, ReplaceGroup.UNGROUPED_NAME).isUngrouped)
        assertFalse(ReplaceGroup("another", "数字").isUngrouped)
        assertEquals(ReplaceGroup.UNGROUPED_ID, ReplaceRule("r", "读法", "重", "众").groupId)
    }

    @Test
    fun bothModelNamesAreRequiredAndReplacementCanBeEmpty() {
        assertThrows(IllegalArgumentException::class.java) { ReplaceGroup("g", " ") }
        assertThrows(IllegalArgumentException::class.java) { ReplaceRule("r", " ", "x", "") }
        assertEquals("", ReplaceRule("r", "删除符号", "★", "").replacement)
    }
}
