/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java8.nio.file.Path

/**
 * MoDuFiles: a file system whose files can be written at an arbitrary offset over an independent
 * connection, which the parallel upload builds on.
 *
 * Only offered where the protocol carries the offset in the write request itself (SFTP). FTP is
 * deliberately left out: `REST` before `STOR` is not consistently implemented, and a server that
 * ignores it truncates or overwrites from the beginning instead of seeking, which could destroy an
 * existing file. lftp does not implement parallel uploads for the same reason.
 */
interface RangeWritable {
    /**
     * @return a stream writing the range `[offset, offset + length)` of [file]; the caller must
     * write exactly [length] bytes to it
     */
    @Throws(IOException::class)
    fun openRangeOutputStream(file: Path, offset: Long, length: Long): OutputStream

    /**
     * @return a stream reading the range `[offset, offset + length)` of [file], used to check that
     * the pieces really landed where they were put
     */
    @Throws(IOException::class)
    fun openRangeInputStream(file: Path, offset: Long, length: Long): InputStream
}
