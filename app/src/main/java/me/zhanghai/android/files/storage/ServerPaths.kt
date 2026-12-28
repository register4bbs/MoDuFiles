/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat


/**
 * MoDuFiles helpers for remote server storages (FTP/SFTP/SMB/WebDAV).
 *
 * Everything here deliberately avoids [Storage.path]: resolving a storage path asks the provider
 * for a file system instance, and an idle file system that has been closed gets replaced by a new
 * instance, which made path comparisons (and therefore the breadcrumb bar) unstable. These helpers
 * only read the stored authority and relative path.
 */

/**
 * Normalizes a user-entered start directory: collapses repeated slashes and removes leading and
 * trailing ones, so that "/tmp/a/", "/tmp/a", "tmp/a/" and "//tmp//a//" all behave identically.
 * Returns an empty string for the file-system root.
 */
fun normalizeServerRelativePath(raw: String?): String {
    val stack = mutableListOf<String>()
    for (token in raw.orEmpty().trim().replace('\\', '/').split('/')) {
        when {
            token.isEmpty() || token == "." -> Unit
            token == ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            else -> stack += token
        }
    }
    return stack.joinToString("/")
}

/** The normalized start directory of a server storage, in "/a/b" form ("" when at the root). */
fun Storage.serverPathPart(): String? {
    val relative = when (this) {
        is FtpServer -> normalizeServerRelativePath(relativePath)
        is SftpServer -> normalizeServerRelativePath(relativePath)
        is SmbServer -> normalizeServerRelativePath(relativePath)
        is WebDavServer -> normalizeServerRelativePath(relativePath)
        else -> return null
    }
    return if (relative.isEmpty()) "/" else "/$relative"
}

/** The host of a server storage, without touching its file system. */
fun Storage.serverHost(): String? = when (this) {
    is FtpServer -> authority.host
    is SftpServer -> authority.host
    is SmbServer -> authority.host
    is WebDavServer -> authority.host
    else -> null
}

/**
 * The name shown for a server in the breadcrumb bar and the drawer: the custom name if set,
 * otherwise the server identity (user @ host, port when non-default) — never the start directory,
 * so a server added with the path "/tmp/a" reads as the server only.
 */
fun Storage.serverIdentity(): String? = when (this) {
    is FtpServer -> customName ?: authority.toString()
    is SftpServer -> customName ?: authority.toString()
    is SmbServer -> customName ?: authority.toString()
    is WebDavServer -> customName ?: authority.toString()
    else -> null
}

/** Whether [path] belongs to the file system of a server storage (remote host in its URI). */
fun pathHost(path: java8.nio.file.Path): String? = try {
    path.toUri().host
} catch (e: Exception) {
    e.printStackTrace()
    null
}

/**
 * Finds the server storage whose normalized start directory is exactly [path] (MoDuFiles). Runs
 * without resolving [Storage.path], so it never creates or replaces a file system instance.
 */
fun findServerWithRootPath(path: java8.nio.file.Path): Storage? {
    val host = pathHost(path) ?: return null
    val pathPart = path.toString().trimEnd('/').ifEmpty { "/" }
    return serverStorages().firstOrNull { storage ->
        storage.serverHost() == host && storage.serverPathPart() == pathPart
    }
}

/**
 * Finds the server storage that [path] belongs to: its own root, a directory inside it, or one of
 * the ancestors of a start directory (so that the leading "/" segment of a server opened at
 * "/tmp/a" is still labelled with the server).
 */
fun findServerContainingPath(path: java8.nio.file.Path): Storage? {
    val host = pathHost(path) ?: return null
    val pathPart = path.toString().trimEnd('/').ifEmpty { "/" }
    return serverStorages().firstOrNull { storage ->
        if (storage.serverHost() != host) {
            return@firstOrNull false
        }
        val root = storage.serverPathPart() ?: return@firstOrNull false
        pathPart == root || pathPart.startsWith("$root/") ||
            root == "/" || (pathPart != "/" && root.startsWith("$pathPart/"))
    }
}

private fun serverStorages(): List<Storage> =
    Settings.STORAGES.valueCompat.filter {
        it.serverPathPart() != null
    }
