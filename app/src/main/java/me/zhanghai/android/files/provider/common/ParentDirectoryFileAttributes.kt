/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.net.Uri
import android.os.Parcelable
import java8.nio.file.attribute.FileTime
import kotlinx.parcelize.Parcelize

/**
 * Attributes used by the synthetic ".." parent-directory entry (MoDuFiles): a parcelable, always
 * readable directory with no meaningful size or timestamps.
 */
@Parcelize
class ParentDirectoryFileAttributes : AbstractBasicFileAttributes() {
    override val lastModifiedTime: FileTime
        get() = FileTime.fromMillis(0L)

    override val lastAccessTime: FileTime
        get() = FileTime.fromMillis(0L)

    override val creationTime: FileTime
        get() = FileTime.fromMillis(0L)

    override val type: BasicFileType
        get() = BasicFileType.DIRECTORY

    override val size: Long
        get() = 0L

    override val fileKey: Parcelable
        get() = Uri.parse("modufiles:parent")
}
