package com.torxone.app.media

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class MediaFileOwnershipTest {
    @Test fun incomingPathIsPredictableBeforeFileCreationAndNameIsSanitized() {
        val directory = Files.createTempDirectory("media-ownership").toFile()
        try {
            val storage = MediaStorage(customBaseDir = directory)
            val id = UUID.randomUUID().toString()
            val destination = storage.incomingFile(id, "../../private.txt")
            assertFalse(destination.exists())
            assertEquals(storage.incomingDir.canonicalFile, requireNotNull(destination.parentFile).canonicalFile)
            assertEquals(destination, storage.saveIncomingFile(id, "../../private.txt", byteArrayOf(1)))
            assertTrue(storage.deleteOwnedFileConfirmed(destination.path))
        } finally { directory.deleteRecursively() }
    }

    @Test fun siblingDirectoryWithSamePrefixCannotBeDeletedOrTracked() {
        val parent = Files.createTempDirectory("media-boundary").toFile()
        try {
            val storage = MediaStorage(customBaseDir = File(parent, "owned"))
            val outside = File(parent, "owned-other/keep.txt").apply { requireNotNull(parentFile).mkdirs(); writeText("keep") }
            assertTrue(runCatching { storage.ownedFile(outside.path) }.isFailure)
            assertFalse(storage.deleteOwnedFileConfirmed(outside.path))
            assertTrue(outside.exists())
        } finally { parent.deleteRecursively() }
    }

    @Test fun retryReusesStagedFileAfterProviderAccessIsLost() = runBlocking {
        val directory = Files.createTempDirectory("media-draft-retry").toFile()
        try {
            val messageId = UUID.randomUUID().toString()
            val bytes = ByteArray(96 * 1024) { it.toByte() }
            val beforeRestart = MediaStorage(customBaseDir = directory)
            val staged = beforeRestart.stageAttachment(messageId) { bytes.inputStream() }
            val afterRestart = MediaStorage(customBaseDir = directory)
            val reused = afterRestart.stageAttachment(messageId) { error("Provider grant expired") }
            assertEquals(staged, reused)
            assertArrayEquals(bytes, reused.readBytes())
            afterRestart.discardDraft(messageId)
            assertFalse(staged.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun streamedGcmRemainsCompatibleWithExistingMedia() {
        val key = MediaCrypto.generateMediaKey()
        val bytes = ByteArray(160 * 1024 + 7) { it.toByte() }
        val encrypted = java.io.ByteArrayOutputStream()
        val digest = MediaCrypto.encryptStream(key, bytes.inputStream(), encrypted)
        val cipher = encrypted.toByteArray()
        assertEquals(digest, MediaCrypto.sha256Hex(cipher))
        assertArrayEquals(bytes, MediaCrypto.decrypt(key, cipher))

        val decrypted = java.io.ByteArrayOutputStream()
        MediaCrypto.decryptStream(key, MediaCrypto.encrypt(key, bytes).inputStream(), decrypted)
        assertArrayEquals(bytes, decrypted.toByteArray())
        cipher[cipher.lastIndex] = (cipher.last().toInt() xor 1).toByte()
        assertThrows(org.bouncycastle.crypto.InvalidCipherTextException::class.java) {
            MediaCrypto.decryptStream(key, cipher.inputStream(), java.io.ByteArrayOutputStream())
        }
    }

    @Test fun absentOwnedFileIsAnIdempotentSuccessfulCleanup() {
        val directory = Files.createTempDirectory("media-absent").toFile()
        try {
            val storage = MediaStorage(customBaseDir = directory)
            val file = storage.getTempEncryptedFile(UUID.randomUUID().toString())
            assertTrue(storage.deleteOwnedFileConfirmed(file.path))
            assertTrue(storage.deleteOwnedFileConfirmed(file.path))
        } finally { directory.deleteRecursively() }
    }
}
