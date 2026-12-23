package com.multitts.next.engine

import com.multitts.next.model.Speaker
import java.io.File

internal fun containedFile(root: File, path: String): File? {
    val normalized = path.replace('\\', '/')
    if (normalized.isBlank() || normalized.startsWith('/') || ':' in normalized ||
        normalized.split('/').any { it == ".." || it == "." || it.isEmpty() }) return null
    val parent = root.canonicalFile
    val target = File(parent, normalized).canonicalFile
    return target.takeIf { it.path.startsWith(parent.path + File.separator) }
}

internal fun avatarCandidates(root: File, speaker: Speaker): List<File> {
    val name = speaker.avatar.ifBlank { "${speaker.code}.png" }
    return listOf("avatar/$name", name).mapNotNull { containedFile(root, it) }
}
