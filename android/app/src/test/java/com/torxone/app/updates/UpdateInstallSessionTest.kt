package com.torxone.app.updates

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallSessionTest {
    private val artifact = ByteArray(131_073) { (it % 239).toByte() }
    private val expectedHash = UpdatePolicy.sha256(artifact)

    @Test
    fun `staging writes exactly the verified bytes`() {
        val output = ByteArrayOutputStream()
        assertTrue(stageVerifiedBytes(artifact.inputStream(), output, artifact.size.toLong(), expectedHash) {})
        assertArrayEquals(artifact, output.toByteArray())
    }

    @Test
    fun `staging rejects changed truncated and oversized input`() {
        val changed = artifact.copyOf().also { it[0] = 42 }
        for (bytes in listOf(changed, artifact.copyOf(artifact.size - 1), artifact + byteArrayOf(1))) {
            val output = ByteArrayOutputStream()
            assertFalse(stageVerifiedBytes(bytes.inputStream(), output, artifact.size.toLong(), expectedHash) {})
            assertTrue(output.size() <= artifact.size)
        }
    }
}
