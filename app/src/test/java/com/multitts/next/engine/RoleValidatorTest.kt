package com.multitts.next.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoleValidatorTest {
    @Test
    fun checksCodePointsAndControlCharacters() {
        val name = "𠮷".repeat(RoleValidator.MAX_NAME)
        assertEquals(name, RoleValidator.nameOrNull(" $name "))
        assertNull(RoleValidator.nameOrNull(name + "字"))
        assertNull(RoleValidator.nameOrNull("甲\n"))
        assertNull(RoleValidator.nameOrNull("　"))
    }

    @Test
    fun removesDuplicateAliasesBeforeApplyingLimit() {
        val aliases = List(RoleValidator.MAX_ALIASES) { "别名$it" }
        assertEquals(aliases, RoleValidator.aliasesOrNull("主名", aliases + listOf(" 主名 ", " 别名0 ")))
        assertNull(RoleValidator.aliasesOrNull("主名", aliases + "额外"))
        assertNull(RoleValidator.aliasesOrNull("主名", listOf("有\t效")))
    }
}
