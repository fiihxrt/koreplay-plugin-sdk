package com.github.tvbox.osc.mobile.ext.ssh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class HostPasswords(context: Context) {
    private val directory = (context.noBackupFilesDir ?: throw IOException("No private password directory"))
        .toPath().resolve(NAMESPACE)

    /** Presence only. A damaged record still exists until explicitly removed or overwritten. */
    fun has(profile: HostProfile): Boolean = withRecord(profile) { exists(it.file) }

    /** A missing record returns null. The caller owns the returned plaintext and should clear it after use. */
    fun get(profile: HostProfile): ByteArray? = withRecord(profile) { record ->
        if (!exists(record.file)) return@withRecord null
        FileInputStream(record.file.toFile()).use { stream ->
            val size = stream.channel.size()
            if (size !in HEADER_AND_TAG_BYTES.toLong()..(HEADER_AND_TAG_BYTES + MAX_PASSWORD_BYTES).toLong()) {
                throw IOException("Invalid SSH password record length")
            }
            val input = DataInputStream(stream)
            if (input.readUnsignedByte() != VERSION) throw IOException("Unknown SSH password record version")
            val iv = ByteArray(IV_BYTES).also(input::readFully)
            val encrypted = ByteArray(size.toInt() - 1 - IV_BYTES).also(input::readFully)
            val key = loadKeyStore().secretKey(record.alias) ?: throw UnrecoverableKeyException("SSH password key is missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, iv))
            cipher.updateAAD(record.binding)
            cipher.doFinal(encrypted)
        }
    }

    /** The input stays under caller ownership. Only the Keystore provider chooses the encryption IV. */
    fun set(profile: HostProfile, password: ByteArray) {
        require(password.size <= MAX_PASSWORD_BYTES) { "SSH password is too large" }
        withRecord(profile) { record ->
            // The staging file also lets remove clean up a key after an interrupted first save.
            FileOutputStream(record.pending.toFile()).use { output ->
                val key = loadKeyStore().secretKey(record.alias) ?: run {
                    if (exists(record.file)) throw UnrecoverableKeyException("SSH password key is missing")
                    generateKey(record.alias)
                }
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                if (iv == null || iv.size != IV_BYTES) throw GeneralSecurityException("Unexpected GCM IV length")
                cipher.updateAAD(record.binding)
                val encrypted = cipher.doFinal(password)
                if (encrypted.size != password.size + TAG_BYTES) throw GeneralSecurityException("Unexpected GCM tag length")
                output.write(VERSION)
                output.write(iv)
                output.write(encrypted)
                output.fd.sync()
            }
            Files.move(record.pending, record.file, ATOMIC_MOVE, REPLACE_EXISTING)
            syncDirectory()
        }
    }

    fun remove(profile: HostProfile) {
        withRecord(profile) { record ->
            if (!exists(record.file) && !exists(record.pending)) return@withRecord
            // Keep the files until key deletion succeeds so an interrupted removal can be retried.
            val store = loadKeyStore()
            store.deleteEntry(record.alias)
            Files.deleteIfExists(record.pending)
            Files.deleteIfExists(record.file)
            syncDirectory()
        }
    }

    private class Record(directory: Path, val binding: ByteArray) {
        private val name = Base64.getUrlEncoder().withoutPadding().encodeToString(binding)
        val alias = "$NAMESPACE.$name"
        val file: Path = directory.resolve(name)
        val pending: Path = directory.resolve("$name.tmp")
    }

    private fun binding(profile: HostProfile): ByteArray {
        require(profile.id.isNotBlank() && !profile.id.any(Char::isISOControl)) { "Invalid SSH profile ID" }
        require(profileError("SSH", profile.host, profile.port.toString(), profile.user) == null) { "Invalid SSH endpoint" }
        val host = sshHost(profile.host)
        val canonicalHost = if (':' in host) {
            // Parse the literal locally. Preserve interface scope and distinguish mapped IPv6 from IPv4.
            val address = host.substringBefore('%')
            val numeric = requireNotNull(Os.inet_pton(OsConstants.AF_INET6, address)) { "Invalid IPv6 address" }
            val octets = numeric.address
            // Some providers expose an IPv4-mapped address as four bytes. Always encode the full IPv6 value.
            val ipv6 = if (octets.size == 4) ByteArray(16).apply {
                this[10] = -1
                this[11] = -1
                octets.copyInto(this, destinationOffset = 12)
            } else octets
            "[${Base64.getUrlEncoder().withoutPadding().encodeToString(ipv6)}${host.substring(address.length)}]"
        } else host.removeSuffix(".")

        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(VERSION)
            // Length-prefixed UTF-16 code units preserve exact IDs and case-sensitive user names.
            for (field in listOf(profile.id, canonicalHost, profile.user.trim())) {
                out.writeInt(field.length)
                out.writeChars(field)
            }
            out.writeInt(profile.port)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
    }

    private fun <T> withRecord(profile: HostProfile, action: (Record) -> T): T {
        val record = Record(directory, binding(profile))
        // File locks coordinate processes. The interned monitor also covers plugin class loaders in one VM.
        return synchronized(processLock) {
            Files.createDirectories(directory)
            FileChannel.open(directory.resolve(".lock"), CREATE, WRITE).use { channel ->
                channel.lock().use {
                    try {
                        action(record)
                    } catch (failure: ProviderException) {
                        throw GeneralSecurityException("SSH password provider failure", failure)
                    }
                }
            }
        }
    }

    private fun exists(path: Path): Boolean {
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return false
        }
        if (!attributes.isRegularFile) throw IOException("Invalid SSH password file")
        return true
    }

    private fun syncDirectory() = FileChannel.open(directory, READ).use { it.force(true) }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun KeyStore.secretKey(alias: String): SecretKey? {
        val key = getKey(alias, null) ?: return null
        return key as? SecretKey ?: throw UnrecoverableKeyException("Invalid SSH password key type")
    }

    private fun generateKey(alias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private companion object {
        const val NAMESPACE = "com.github.tvbox.osc.mobile.ext.ssh.passwords.v1"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val HEADER_AND_TAG_BYTES = 1 + IV_BYTES + TAG_BYTES
        const val MAX_PASSWORD_BYTES = 1024 * 1024
        val processLock = NAMESPACE.intern()
    }
}
