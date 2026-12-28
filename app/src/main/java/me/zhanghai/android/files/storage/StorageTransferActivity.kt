/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.content.Intent
import android.net.Uri
import android.os.AsyncTask
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import kotlin.random.Random
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication
    as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
    as WebDavNoneAuthentication
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication
    as WebDavPasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication
    as SftpPublicKeyAuthentication
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Imports/exports remote server storages (FTP/SFTP/SMB/WebDAV) as a JSON file, modeled after
 * MoDuFTP's ConfigTransfer: passwords are not exported by default and are only written in plain
 * text when explicitly opted in; private keys are never exported.
 */
class StorageTransferActivity : AppActivity() {

    private var includePasswords = false

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            exportTo(uri)
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importFrom(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_EXPORT -> showExportDialog()
            else -> importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
    }

    private fun showExportDialog() {
        val servers = Settings.STORAGES.valueCompat.filter { it.isServer }
        if (servers.isEmpty()) {
            showToast(R.string.storage_transfer_export_none)
            finish()
            return
        }
        val checkbox = CheckBox(this).apply {
            setText(R.string.storage_transfer_export_include_passwords)
        }
        val container = FrameLayout(this).apply {
            val padding = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            setPadding(padding, padding / 2, padding, 0)
            addView(checkbox)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_transfer_export_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                includePasswords = checkbox.isChecked
                exportLauncher.launch(EXPORT_FILE_NAME)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun exportTo(uri: Uri) {
        AsyncTask.execute {
            try {
                val json = buildExportJson()
                contentResolver.openOutputStream(uri)?.use { outputStream ->
                    outputStream.write(json.toByteArray(Charsets.UTF_8))
                } ?: throw IOException("Cannot open output stream")
                runOnUiThread {
                    showToast(getString(R.string.storage_transfer_export_done_format, json.length))
                    finish()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    showToast(getString(R.string.storage_transfer_failed_format, e.toString()))
                    finish()
                }
            }
        }
    }

    private fun buildExportJson(): String {
        val servers = JSONArray()
        Settings.STORAGES.valueCompat.filter { it.isServer }.forEach { storage ->
            when (storage) {
                is FtpServer -> servers.put(
                    JSONObject()
                        .put("type", "ftp")
                        .put("id", storage.id)
                        .putOpt("customName", storage.customName)
                        .put("protocol", storage.authority.protocol.name)
                        .put("host", storage.authority.host)
                        .put("port", storage.authority.port)
                        .put("username", storage.authority.username)
                        .put("mode", storage.authority.mode.name)
                        .put("encoding", storage.authority.encoding)
                        .put("relativePath", storage.relativePath)
                        .putOpt(
                            "password",
                            if (includePasswords) {
                                storage.password.takeIf { it.isNotEmpty() }
                            } else {
                                null
                            }
                        )
                )
                is SftpServer -> {
                    val authentication = storage.authentication
                    servers.put(
                        JSONObject()
                            .put("type", "sftp")
                            .put("id", storage.id)
                            .putOpt("customName", storage.customName)
                            .put("host", storage.authority.host)
                            .put("port", storage.authority.port)
                            .put("username", storage.authority.username)
                            .put("relativePath", storage.relativePath)
                            .put(
                                "authType",
                                if (authentication is SftpPublicKeyAuthentication) {
                                    "key"
                                } else {
                                    "password"
                                }
                            )
                            .putOpt(
                                "password",
                                if (includePasswords &&
                                    authentication is SftpPasswordAuthentication
                                ) {
                                    authentication.password.takeIf { it.isNotEmpty() }
                                } else {
                                    null
                                }
                            )
                    )
                    // Private keys are never exported (modeled after MoDuFTP).
                }
                is SmbServer -> servers.put(
                    JSONObject()
                        .put("type", "smb")
                        .put("id", storage.id)
                        .putOpt("customName", storage.customName)
                        .put("host", storage.authority.host)
                        .put("port", storage.authority.port)
                        .put("username", storage.authority.username)
                        .putOpt("domain", storage.authority.domain)
                        .put("relativePath", storage.relativePath)
                        .putOpt(
                            "password",
                            if (includePasswords) {
                                storage.password.takeIf { it.isNotEmpty() }
                            } else {
                                null
                            }
                        )
                )
                is WebDavServer -> servers.put(
                    JSONObject()
                        .put("type", "webdav")
                        .put("id", storage.id)
                        .putOpt("customName", storage.customName)
                        .put("protocol", storage.authority.protocol.name)
                        .put("host", storage.authority.host)
                        .put("port", storage.authority.port)
                        .put("username", storage.authority.username)
                        .put("relativePath", storage.relativePath)
                        .putOpt(
                            "password",
                            if (includePasswords &&
                                storage.authentication is WebDavPasswordAuthentication
                            ) {
                                (storage.authentication
                                    as WebDavPasswordAuthentication).password
                                    .takeIf { it.isNotEmpty() }
                            } else {
                                null
                            }
                        )
                )
                else -> {}
            }
        }
        return JSONObject()
            .put("app", "MoDuFiles")
            .put("format", FORMAT_VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("servers", servers)
            .toString(2)
    }

    private fun importFrom(uri: Uri) {
        AsyncTask.execute {
            try {
                val text = contentResolver.openInputStream(uri)?.use { inputStream ->
                    inputStream.readBytes().toString(Charsets.UTF_8)
                } ?: throw IOException("Cannot open input stream")
                val servers = parseServers(text)
                var replaced = 0
                val storages = Settings.STORAGES.valueCompat.toMutableList()
                servers.forEach { server ->
                    val index = storages.indexOfFirst { it.id == server.id }
                    if (index != -1) {
                        storages[index] = server
                        ++replaced
                    } else {
                        storages += server
                    }
                }
                Settings.STORAGES.putValue(storages)
                runOnUiThread {
                    showToast(
                        getString(
                            R.string.storage_transfer_import_done_format, servers.size, replaced
                        )
                    )
                    finish()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    showToast(getString(R.string.storage_transfer_failed_format, e.toString()))
                    finish()
                }
            }
        }
    }

    private fun parseServers(text: String): List<Storage> {
        val root = JSONObject(text)
        val servers = root.optJSONArray("servers")
            ?: throw IOException(getString(R.string.storage_transfer_invalid_file))
        val format = root.optInt("format", FORMAT_VERSION)
        if (format > FORMAT_VERSION) {
            throw IOException(getString(R.string.storage_transfer_version_too_new, format))
        }
        val result = mutableListOf<Storage>()
        for (i in 0 until servers.length()) {
            val o = servers.optJSONObject(i) ?: continue
            val customName = if (o.has("customName") && !o.isNull("customName")) {
                o.getString("customName")
            } else {
                null
            }
            val id = o.optLong("id", Random.nextLong())
            val relativePath = normalizeServerRelativePath(o.optString("relativePath"))
            when (val type = o.optString("type")) {
                "ftp" -> result += FtpServer(
                    id, customName,
                    FtpAuthority(
                        FtpProtocol.valueOf(o.getString("protocol")),
                        o.getString("host"),
                        o.getInt("port"),
                        o.optString("username"),
                        if (o.has("mode")) FtpMode.valueOf(o.getString("mode"))
                        else FtpAuthority.DEFAULT_MODE,
                        o.optString("encoding", "UTF-8")
                    ),
                    o.optString("password"),
                    relativePath
                )
                "sftp" -> result += SftpServer(
                    id, customName,
                    SftpAuthority(
                        o.getString("host"), o.getInt("port"), o.optString("username")
                    ),
                    SftpPasswordAuthentication(o.optString("password")),
                    relativePath
                )
                "smb" -> result += SmbServer(
                    id, customName,
                    SmbAuthority(
                        o.getString("host"),
                        o.getInt("port"),
                        o.optString("username"),
                        if (o.has("domain") && !o.isNull("domain")) o.getString("domain") else null
                    ),
                    o.optString("password"),
                    relativePath
                )
                "webdav" -> result += WebDavServer(
                    id, customName,
                    WebDavAuthority(
                        WebDavProtocol.valueOf(o.getString("protocol")),
                        o.getString("host"),
                        o.getInt("port"),
                        o.optString("username")
                    ),
                    if (o.optString("password").isNotEmpty()) {
                        WebDavPasswordAuthentication(o.getString("password"))
                    } else {
                        WebDavNoneAuthentication
                    },
                    relativePath
                )
                else -> throw IOException(getString(R.string.storage_transfer_unknown_type, type))
            }
        }
        if (result.isEmpty()) {
            throw IOException(getString(R.string.storage_transfer_no_servers))
        }
        return result
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val MODE_EXPORT = "export"
        private const val FORMAT_VERSION = 1
        private const val EXPORT_FILE_NAME = "modufiles_servers.json"

        private val Storage.isServer: Boolean
            get() = this is FtpServer || this is SftpServer || this is SmbServer ||
                this is WebDavServer

        fun createExportIntent(): Intent =
            StorageTransferActivity::class.createIntent().putExtra(EXTRA_MODE, MODE_EXPORT)

        fun createImportIntent(): Intent = StorageTransferActivity::class.createIntent()
    }
}
