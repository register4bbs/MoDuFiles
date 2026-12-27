/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

/**
 * "Rename by app info" naming logic (derived from MoDuBox's ApkSmartName, but following
 * MoDoFiles' release APK naming convention): `应用名-v版本名-release.apk`, e.g.
 * `地图-v3.17.891-release.apk`.
 */
object ApkSmartRename {

    const val MAX_TOTAL_LEN = 180
    private const val SUFFIX = ".apk"

    private val illegal = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** Replaces illegal characters and control characters with underscores and trims spaces. */
    fun sanitize(raw: String): String {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                append(if (ch in illegal || ch.code < 0x20 || ch.code == 0x7F) '_' else ch)
            }
        }
        return cleaned.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Builds the new file name (including `.apk`) in the MoDoFiles release format
     * `label-vversion-release.apk`. Returns null when [label] or [versionName] is blank after
     * sanitizing. Conflicts get ` (2)`, ` (3)`… appended; the total length is capped and the
     * `.apk` suffix is always preserved.
     */
    fun build(label: String?, versionName: String?, exists: (String) -> Boolean): String? {
        val app = label?.let(::sanitize).orEmpty()
        val version = versionName?.let(::sanitize).orEmpty()
        // If sanitizing left nothing but underscores, the original fields were junk: treat as
        // missing, like MoDuBox does.
        if (app.isEmpty() || version.isEmpty() || app.all { it == '_' }) return null
        val base = "$app-v$version-release"
        var candidate = "${truncateTo(base, MAX_TOTAL_LEN - SUFFIX.length)}$SUFFIX"
        var index = 2
        while (exists(candidate)) {
            val tag = " ($index)"
            candidate =
                "${truncateTo(base, MAX_TOTAL_LEN - SUFFIX.length - tag.length)}$tag$SUFFIX"
            ++index
        }
        return candidate
    }

    private fun truncateTo(raw: String, maxLength: Int): String =
        if (raw.length <= maxLength) raw else raw.substring(0, maxLength).trimEnd()
}
