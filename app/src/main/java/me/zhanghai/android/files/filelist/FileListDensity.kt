/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/**
 * Row metrics for the file list (MoDuFiles). The compact presets follow the denser list used in
 * MoDuFTP: smaller name/description text and shorter rows, so more entries fit on screen.
 */
enum class FileListDensity(
    /** Row height of a two-line list item, in dp. */
    val rowHeightDp: Int,
    /** File name text size, in sp. */
    val nameTextSizeSp: Float,
    /** Size/date description text size, in sp. */
    val descriptionTextSizeSp: Float,
    /** Icon size, in dp. */
    val iconSizeDp: Int,
    /** Icon touch target width, in dp. */
    val iconTouchTargetDp: Int
) {
    COMFORTABLE(72, 16f, 14f, 24, 48),
    COMPACT(60, 14f, 12f, 22, 44),
    EXTRA_COMPACT(52, 13f, 11f, 20, 40)
}
