package com.multitts.next.engine

internal object RoleValidator {
    const val MAX_NAME = 80
    const val MAX_ALIASES = 30
    const val NAME_ERROR = "角色名须为 1 到 80 字且不能含控制字符"
    const val ALIAS_ERROR = "别名最多 30 项，每项最多 80 字且不能含控制字符"

    fun nameOrNull(raw: String): String? {
        if (raw.any(Char::isISOControl)) return null
        val name = raw.trim()
        return name.takeIf { it.codePointCount(0, it.length) in 1..MAX_NAME }
    }

    fun aliasesOrNull(name: String, raw: List<String>): List<String>? {
        val aliases = linkedSetOf<String>()
        for (value in raw) {
            if (value.isBlank() && value.none(Char::isISOControl)) continue
            val alias = nameOrNull(value) ?: return null
            if (alias != name) aliases.add(alias)
            if (aliases.size > MAX_ALIASES) return null
        }
        return aliases.toList()
    }
}
