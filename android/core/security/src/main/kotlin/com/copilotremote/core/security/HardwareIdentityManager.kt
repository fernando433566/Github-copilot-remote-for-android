package com.copilotremote.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

data class DeviceIdentity(
    val deviceId: String,
    val fingerprintSha256: String,
    val publicKeySpkiB64: String,
    val securityLevel: String,
)

/**
 * Manages a non-exportable ECDSA P-256 hardware-backed identity key inside Android Keystore.
 *
 * Uses StrongBox when available on API 28+, otherwise falls back to TEE.
 * Signature format is ASN.1 DER (`SHA256withECDSA`), matching `copilot-security` in Rust.
 */
class HardwareIdentityManager(
    private val keyAlias: String = "copilot_remote_device_p256_v1",
) {
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply {
        load(null)
    }

    fun getOrCreateIdentity(): DeviceIdentity {
        val kp = loadKeyPair() ?: generateKeyPair()
        val spkiDer = kp.public.encoded
        val spkiB64 = Base64.encodeToString(spkiDer, Base64.NO_WRAP)
        val fp = sha256Hex(spkiDer)
        val deviceId = fp.take(24)
        val level = inspectSecurityLevel(kp.private)
        return DeviceIdentity(
            deviceId = deviceId,
            fingerprintSha256 = fp,
            publicKeySpkiB64 = spkiB64,
            securityLevel = level,
        )
    }

    fun signPayload(payload: String): String {
        val kp = loadKeyPair() ?: generateKeyPair()
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(kp.private)
        sig.update(payload.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    fun resetIdentity(): DeviceIdentity {
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
        return getOrCreateIdentity()
    }

    private fun loadKeyPair(): KeyPair? {
        if (!keyStore.containsAlias(keyAlias)) return null
        val entry = keyStore.getEntry(keyAlias, null) as? KeyStore.PrivateKeyEntry ?: return null
        return KeyPair(entry.certificate.publicKey, entry.privateKey)
    }

    private fun generateKeyPair(): KeyPair {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return createKey(useStrongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // Fall back gracefully to TEE Keystore
            } catch (_: Exception) {
                // Some OEMs throw ProviderException instead of StrongBoxUnavailableException
            }
        }
        return createKey(useStrongBox = false)
    }

    private fun createKey(useStrongBox: Boolean): KeyPair {
        val kpg = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            "AndroidKeyStore",
        )
        val builder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        kpg.initialize(builder.build())
        return kpg.generateKeyPair()
    }

    private fun inspectSecurityLevel(privateKey: PrivateKey): String {
        return try {
            val factory = KeyFactory.getInstance(privateKey.algorithm, "AndroidKeyStore")
            val info = factory.getKeySpec(privateKey, KeyInfo::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox HSM"
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE Hardware"
                    else -> "Android Keystore"
                }
            } else {
                @Suppress("DEPRECATION")
                if (info.isInsideSecureHardware) "TEE Hardware" else "Android Keystore"
            }
        } catch (_: Exception) {
            "Android Keystore"
        }
    }

    companion object {
        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }
    }
}
