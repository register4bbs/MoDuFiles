/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.io.InputStream
import java8.nio.file.Path

/**
 * MoDuFiles: a file system whose files can be read from an arbitrary offset over an independent
 * connection, which is what the pget-style parallel download builds on (FTP sends `REST` before
 * `RETR` on another control connection, SFTP opens an extra channel on the same SSH connection).
 *
 * Implementations may stop at [length], but must not send more than that; callers never read past
 * it, so a server answering the whole file instead of the range is caught by the verification step
 * in [ParallelRangeDownload] instead of corrupting the target.
 */
interface RangeReadable {
    @Throws(IOException::class)
    fun openRangeInputStream(file: Path, offset: Long, length: Long): InputStream
}
