/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

internal object ForeignCopyMove {

    private const val RESUME_PART_SUFFIX = ".mudopart"

    private val RESUME_SKIP_BUFFER = ByteArray(64 * 1024)

    /**
     * Returns the part file path used to keep a partial transfer for resume, or null if the
     * target path doesn't support building one.
     */
    private fun getResumePartPath(target: Path): Path? = try {
        val targetPath = target.asByteStringListPath()
        val fileName = targetPath.fileNameByteString
        if (fileName != null) {
            targetPath.resolveSibling(
                (fileName.toString() + RESUME_PART_SUFFIX).toByteString()
            )
        } else {
            null
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }

    /** Renames the finished part file into place, falling back to streaming it into the target. */
    @Throws(IOException::class)
    private fun movePartIntoPlace(partPath: Path, target: Path) {
        try {
            partPath.moveTo(target, LinkOption.NOFOLLOW_LINKS)
        } catch (e: Exception) {
            e.printStackTrace()
            // Fallback: stream the part file into the target.
            var moved = false
            try {
                partPath.newInputStream().use { partInputStream ->
                    target.newOutputStream(
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                    ).use { targetOutputStream ->
                        partInputStream.copyTo(targetOutputStream)
                        moved = true
                    }
                }
            } catch (e2: IOException) {
                e.addSuppressed(e2)
            }
            if (moved) {
                try {
                    partPath.deleteIfExists()
                } catch (ignored: IOException) {}
            } else if (!isInterrupted(e)) {
                // MoDuFiles: keep the finished part file when the move failed for another reason
                // (for example a server without rename support, or a connection lost at the last
                // moment). A retry can then move it into place instead of transferring the whole
                // file again.
                e.printStackTrace()
            }
            if (!moved) {
                throw e
            }
        }
    }

    @Throws(IOException::class)
    private fun skipFully(inputStream: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = inputStream.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            // skip() may not be supported by the stream; fall back to reading.
            val read = inputStream.read(
                RESUME_SKIP_BUFFER,
                0,
                RESUME_SKIP_BUFFER.size.toLong().coerceAtMost(remaining).toInt()
            )
            if (read == -1) {
                throw IOException("Unexpected end of stream while resuming")
            }
            remaining -= read
        }
    }

    @Throws(IOException::class)
    fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        }
        val linkOptions = if (copyOptions.noFollowLinks) {
            arrayOf(LinkOption.NOFOLLOW_LINKS)
        } else {
            emptyArray()
        }
        val sourceAttributes = source.readAttributes(BasicFileAttributes::class.java, *linkOptions)
        if (!(sourceAttributes.isRegularFile || sourceAttributes.isDirectory
                || sourceAttributes.isSymbolicLink)) {
            throw IOException("Cannot copy special file to foreign provider")
        }
        if (!copyOptions.replaceExisting && target.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        when {
            sourceAttributes.isRegularFile -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                // MoDuFiles: resumable transfer support (modeled after MoDuFTP's resume
                // handling). When possible, the transfer always goes into a
                // "<target>.mudopart" file that is renamed into place when finished, so that a
                // failed/cancelled attempt - including a mid-transfer connection loss with
                // automatic retry - can continue from the breakpoint.
                val sourceSize = sourceAttributes.size()
                val partPath = getResumePartPath(target)
                var resumeOffset = 0L
                var usingPart: Path? = null
                var partAlreadyComplete = false
                if (partPath != null && sourceSize > 0) {
                    try {
                        if (partPath.exists(LinkOption.NOFOLLOW_LINKS)) {
                            val partSize = partPath.size(LinkOption.NOFOLLOW_LINKS)
                            when {
                                partSize == sourceSize -> {
                                    // Fully transferred but not yet renamed into place.
                                    movePartIntoPlace(partPath, target)
                                    partAlreadyComplete = true
                                }
                                partSize > 0 -> {
                                    resumeOffset = partSize
                                    usingPart = partPath
                                }
                                else -> {
                                    // Empty part file; it cannot be resumed.
                                    partPath.deleteIfExists()
                                    usingPart = partPath
                                }
                            }
                        } else {
                            usingPart = partPath
                        }
                    } catch (e: IOException) {
                        e.printStackTrace()
                        usingPart = null
                        resumeOffset = 0L
                    } catch (e: UnsupportedOperationException) {
                        e.printStackTrace()
                        usingPart = null
                        resumeOffset = 0L
                    }
                }
                if (!partAlreadyComplete) {
                    val openOptions = if (copyOptions.noFollowLinks) {
                        arrayOf(LinkOption.NOFOLLOW_LINKS)
                    } else {
                        emptyArray()
                    }
                    var activePartPath = usingPart
                    // MoDuFiles: a large local file going to a file system that accepts writes at
                    // an offset is filled over several connections and verified afterwards
                    // (the upload counterpart of the pget-style download below). Segmented writing
                    // cannot be resumed from a prefix, so any failure throws the part file away and
                    // the transfer continues sequentially.
                    var parallelUploadDone = false
                    if (activePartPath != null && resumeOffset == 0L &&
                        source.provider !is RangeWritable
                    ) {
                        parallelUploadDone = try {
                            ParallelRangeUpload.copy(
                                source, activePartPath, sourceSize,
                                copyOptions.progressIntervalMillis, copyOptions.progressListener
                            )
                        } catch (e: Throwable) {
                            e.printStackTrace()
                            try {
                                activePartPath.deleteIfExists()
                            } catch (e: IOException) {
                                e.printStackTrace()
                            } catch (e: UnsupportedOperationException) {
                                e.printStackTrace()
                            }
                            false
                        }
                        if (parallelUploadDone) {
                            movePartIntoPlace(activePartPath, target)
                        }
                    }
                    if (!parallelUploadDone) {
                    // MoDuFiles: when the source supports ranged reads and the file is large,
                    // fetch it over several connections at once (modeled after lftp's pget). The
                    // bytes still arrive strictly in order, so the part file below keeps holding a
                    // contiguous prefix and the resume/progress/pause logic is untouched.
                    val parallelInputStream = try {
                        ParallelRangeDownload.newInputStream(source, resumeOffset, sourceSize)
                    } catch (e: IOException) {
                        e.printStackTrace()
                        null
                    }
                    val sourceInputStream: InputStream =
                        parallelInputStream ?: source.newInputStream(*openOptions)
                    sourceInputStream.use { inputStream ->
                        // MoDuFiles: open the destination first, so that a destination which
                        // refuses the part-file protocol (no append and/or no rename, e.g. some
                        // WebDAV or SMB servers) can fall back to a plain overwrite before any
                        // input has been consumed.
                        var outputStream: OutputStream = if (activePartPath != null) {
                            try {
                                activePartPath.newOutputStream(
                                    StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                                    StandardOpenOption.APPEND
                                )
                            } catch (e: UnsupportedOperationException) {
                                e.printStackTrace()
                                activePartPath = null
                                target.newOutputStream(
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.TRUNCATE_EXISTING,
                                    StandardOpenOption.WRITE
                                )
                            } catch (e: IOException) {
                                e.printStackTrace()
                                activePartPath = null
                                target.newOutputStream(
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.TRUNCATE_EXISTING,
                                    StandardOpenOption.WRITE
                                )
                            }
                        } else {
                            target.newOutputStream(
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                            )
                        }
                        if (activePartPath != null) {
                            // Position the source stream at the offset the part file ends at, and
                            // count the already transferred bytes into the progress. A parallel
                            // stream already starts there.
                            if (parallelInputStream == null) {
                                skipFully(inputStream, resumeOffset)
                            }
                            copyOptions.progressListener?.invoke(resumeOffset)
                        } else {
                            // Either no part file was usable from the start or the fallback above
                            // abandoned the resume: start over from the beginning.
                            resumeOffset = 0L
                        }
                        var successful = false
                        var mismatched = false
                        try {
                            // MoDuFiles: overlapped copy, so that disk and network waits do not
                            // add up (see copyToOverlapped).
                            inputStream.copyToOverlapped(
                                outputStream, copyOptions.progressIntervalMillis,
                                copyOptions.progressListener
                            )
                            successful = true
                        } catch (e: IOException) {
                            // MoDuFiles: an untrusted transfer (a server that answered a ranged
                            // request with data from another offset) leaves bytes that must not be
                            // resumed from, so the part file has to go. Any failure of the parallel
                            // read path also disables that path for this provider, so that the
                            // automatic retry uses the sequential stream that is known to work.
                            e.printStackTrace()
                            if (e is UntrustedTransferException || parallelInputStream != null) {
                                mismatched = mismatched || e is UntrustedTransferException
                                ParallelRangeDownload.disable(source.provider)
                            }
                            throw e
                        } finally {
                            try {
                                outputStream.close()
                            } finally {
                                if (!successful) {
                                    if (mismatched && activePartPath != null) {
                                        try {
                                            activePartPath.deleteIfExists()
                                        } catch (e: IOException) {
                                            e.printStackTrace()
                                        }
                                    }
                                    if (activePartPath == null) {
                                        try {
                                            target.deleteIfExists()
                                        } catch (e: IOException) {
                                            e.printStackTrace()
                                        } catch (e: UnsupportedOperationException) {
                                            e.printStackTrace()
                                        }
                                    } else {
                                        // Keep the part file so that a future attempt can
                                        // resume from here. The target itself hasn't been
                                        // touched.
                                    }
                                } else if (activePartPath != null) {
                                    // Move the finished part file into place.
                                    movePartIntoPlace(activePartPath, target)
                                }
                            }
                        }
                    }
                    }
                }
            }
            sourceAttributes.isDirectory -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                target.createDirectory()
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            sourceAttributes.isSymbolicLink -> {
                val sourceTarget = source.readSymbolicLink()
                try {
                    // Might throw UnsupportedOperationException, so we cannot delete beforehand.
                    target.createSymbolicLink(sourceTarget)
                } catch (e: FileAlreadyExistsException) {
                    if (!copyOptions.replaceExisting) {
                        throw e
                    }
                    target.deleteIfExists()
                    target.createSymbolicLink(sourceTarget)
                }
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            else -> throw AssertionError()
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from
        // now on.
        val targetAttributeView = target.getFileAttributeView(BasicFileAttributeView::class.java)!!
        val lastModifiedTime = sourceAttributes.lastModifiedTime()
            .takeIf { it != FileTime::class.EPOCH }
        val lastAccessTime = if (copyOptions.copyAttributes) {
            sourceAttributes.lastAccessTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        val creationTime = if (copyOptions.copyAttributes) {
            sourceAttributes.creationTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        try {
            targetAttributeView.setTimes(lastModifiedTime, lastAccessTime, creationTime)
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: UnsupportedOperationException) {
            e.printStackTrace()
        }
    }

    @Throws(IOException::class)
    fun move(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw AtomicMoveNotSupportedException(
                source.toString(), target.toString(),
                "Cannot move file atomically to foreign provider"
            )
        }
        val optionsForCopy = if (copyOptions.copyAttributes && copyOptions.noFollowLinks) {
            options
        } else {
            CopyOptions(
                copyOptions.replaceExisting, true, false, true, copyOptions.progressIntervalMillis,
                copyOptions.progressListener
            ).toArray()
        }
        copy(source, target, *optionsForCopy)
        try {
            source.delete()
        } catch (e: IOException) {
            if (e !is NoSuchFileException) {
                try {
                    target.delete()
                } catch (e2: IOException) {
                    e.addSuppressed(e2)
                } catch (e2: UnsupportedOperationException) {
                    e.addSuppressed(e2)
                }
            }
            throw e
        } catch (e: UnsupportedOperationException) {
            try {
                target.delete()
            } catch (e2: IOException) {
                e.addSuppressed(e2)
            } catch (e2: UnsupportedOperationException) {
                e.addSuppressed(e2)
            }
            throw e
        }
    }

    /** MoDuFiles: whether a failure came from a cancellation. */
    private fun isInterrupted(e: Throwable): Boolean =
        e is InterruptedIOException || e is java.nio.channels.ClosedByInterruptException ||
            e.cause is InterruptedIOException || e.cause is java.nio.channels.ClosedByInterruptException
}
