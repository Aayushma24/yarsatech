package com.example.deviceflasher

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

data class ProvisioningData(
    val serial: String,
    val token: String,
    val firmwareVersion: String,
    val firmware: ByteArray
) {
    fun wipe() {
        firmware.fill(0) // Securely zero out the firmware bytes
    }
}

object ProvisioningManager {
    // WARNING: In production, load this from Android Keystore, do not hardcode!
    private val SECRET_KEY = ByteArray(32) { 0x00 } 
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH = 128

    fun decryptAndParse(encryptedFileBytes: ByteArray): ProvisioningData {
        try {
            if (encryptedFileBytes.size < GCM_IV_LENGTH) throw SecurityException("File too small")
            
            val iv = encryptedFileBytes.copyOfRange(0, GCM_IV_LENGTH)
            val cipherText = encryptedFileBytes.copyOfRange(GCM_IV_LENGTH, encryptedFileBytes.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = SecretKeySpec(SECRET_KEY, "AES")
            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)

            val decryptedBytes = cipher.doFinal(cipherText)
            val json = JSONObject(String(decryptedBytes))

            val firmwareBase64 = json.getString("firmware")
            val firmwareBytes = Base64.decode(firmwareBase64, Base64.DEFAULT)

            return ProvisioningData(
                serial = json.getString("serial"),
                token = json.getString("token"),
                firmwareVersion = json.optString("version", "Unknown"),
                firmware = firmwareBytes
            )
        } catch (e: Exception) {
            throw SecurityException("File is corrupt, tampered, or wrong format.")
        }
    }
}