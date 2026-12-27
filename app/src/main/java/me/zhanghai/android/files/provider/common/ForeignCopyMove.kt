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
                // MuDoFiles: resume support for foreign transfers (e.g. FTP/SFTP downloads). A
                // partial transfer is kept in a "<target>.mudopart" file; if it is present and
                // shorter than the source, the transfer continues from there instead of starting
                // over (modeled after MoDuFTP's resume handling).
                val sourceSize = sourceAttributes.size()
                val partPath = getResumePartPath(target)
                var resumeOffset = 0L
                var usingPart = false
                if (partPath != null && sourceSize > 0) {
                    try {
                        val partSize = partPath.size(LinkOption.NOFOLLOW_LINKS)
                        if (partSize > 0 && partSize < sourceSize) {
                            resumeOffset = partSize
                            usingPart = true
                        } else {
                            // Stale or complete part file; it cannot be resumed.
                            partPath.deleteIfExists()
                        }
                    } catch (e: IOException) {
                        e.printStackTrace()
                    } catch (e: UnsupportedOperationException) {
                        e.printStackTrace()
                    }
                }
                val openOptions = if (copyOptions.noFollowLinks) {
                    arrayOf(LinkOption.NOFOLLOW_LINKS)
                } else {
                    emptyArray()
                }
                source.newInputStream(*openOptions).use { inputStream ->
                    if (usingPart) {
                        // Position the source stream at the offset the part file ends at, and
                        // count the already transferred bytes into the progress.
                        skipFully(inputStream, resumeOffset)
                        copyOptions.progressListener?.invoke(resumeOffset)
                    }
                    val outputStream = if (usingPart) {
                        partPath.newOutputStream(
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                            StandardOpenOption.APPEND
                        )
                    } else {
                        target.newOutputStream(
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                        )
                    }
                    var successful = false
                    try {
                        inputStream.copyTo(
                            outputStream, copyOptions.progressIntervalMillis,
                            copyOptions.progressListener
                        )
                        successful = true
                    } finally {
                        try {
                            outputStream.close()
                        } finally {
                            if (!successful) {
                                if (usingPart) {
                                    // Keep the part file so that a future attempt can resume
                                    // from here. The target itself hasn't been touched.
                                } else {
                                    try {
                                        target.deleteIfExists()
                                    } catch (e: IOException) {
                                        e.printStackTrace()
                                    } catch (e: UnsupportedOperationException) {
                                        e.printStackTrace()
                                    }
                                }
                            } else if (usingPart) {
                                // Move the finished part file into place.
                                try {
                                    partPath.moveTo(target, LinkOption.NOFOLLOW_LINKS)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                    // Fallback: stream the part file into the target.
                                    var moved = false
                                    try {
                                        partPath.newInputStream().use { partInputStream ->
                                            target.newOutputStream(
                                                StandardOpenOption.CREATE_NEW,
                                                StandardOpenOption.WRITE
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
                                    } else {
                                        try {
                                            partPath.deleteIfExists()
                                        } catch (ignored: IOException) {}
                                        throw e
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
}
