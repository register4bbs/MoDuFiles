/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java.security.MessageDigest
import java.security.PublicKey
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import net.schmizz.sshj.transport.verification.HostKeyVerifier

/**
 * Trust-on-first-use host key verification (modeled after MoDuFTP's TOFU): the fingerprint is
 * remembered on the first connection, connections are allowed while it matches, and a changed
 * fingerprint blocks the connection and clears the remembered entry so that the next attempt
 * re-establishes trust (a man-in-the-middle cannot silently take over an existing server
 * identity).
 */
class TofuHostKeyVerifier(
    private val host: String,
    private val port: Int
) : HostKeyVerifier {

    override fun verify(hostname: String?, port: Int, publicKey: PublicKey?): Boolean {
        if (publicKey == null) {
            return false
        }
        val fingerprint = fingerprintOf(publicKey)
        val key = "$host:$port"
        val fingerprints = Settings.SFTP_HOST_KEY_FINGERPRINTS.valueCompat
        val stored = fingerprints[key]
        return when {
            stored == null -> {
                Settings.SFTP_HOST_KEY_FINGERPRINTS.putValue(fingerprints + (key to fingerprint))
                true
            }
            stored == fingerprint -> true
            else -> {
                // Clear the remembered fingerprint so that the next attempt re-establishes
                // trust after the user has verified the new host key.
                Settings.SFTP_HOST_KEY_FINGERPRINTS.putValue(fingerprints - key)
                false
            }
        }
    }

    override fun findExistingAlgorithms(hostname: String?, port: Int): List<String> =
        emptyList()

    private fun fingerprintOf(publicKey: PublicKey): String =
        MessageDigest.getInstance("SHA-256").digest(publicKey.encoded)
            .joinToString("") { "%02x".format(it) }
}
