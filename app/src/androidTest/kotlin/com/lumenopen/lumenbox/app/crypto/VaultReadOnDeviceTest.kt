package com.lumenopen.lumenbox.app.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.storage.VaultReadException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class VaultReadOnDeviceTest {
    @Test
    fun damagedCredentialIsNotAbsenceAndTheOriginalStillOpens() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = AndroidKeyStoreVault(context)
        val namespace = "vault-test-" + UUID.randomUUID()
        val key = "refreshToken"
        val value = byteArrayOf(1, 2, 3)
        try {
            assertNull(vault.readChecked(namespace, key))
            vault.write(namespace, key, value)
            val directory = MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val file = File(context.noBackupFilesDir, "lumenbox_vault/$directory").listFiles()!!.single()
            val original = file.readBytes()
            for (bad in listOf(original.copyOf(4), original.clone().also { it[0] = it[0].inc() })) {
                file.writeBytes(bad)
                assertThrows(VaultReadException::class.java) { vault.readChecked(namespace, key) }
                assertArrayEquals(bad, file.readBytes())
            }
            file.writeBytes(original)
            assertArrayEquals(value, vault.readChecked(namespace, key))
        } finally {
            vault.deleteNamespace(namespace)
        }
    }
}
