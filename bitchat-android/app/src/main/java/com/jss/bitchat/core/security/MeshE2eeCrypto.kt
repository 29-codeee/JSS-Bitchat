package com.jss.bitchat.core.security

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class E2eeKeyPair(
    val privateKeyBase64: String,
    val publicKeyBase64: String
)

data class EncryptedBox(
    val senderPublicKeyBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String
)

interface LocalKeyPairStore {
    suspend fun getOrCreateKeyPair(): E2eeKeyPair
}

/**
 * End-to-End Encryption (ECDH P-256 + SHA-256 KDF + AES-256-GCM) for multi-hop
 * private BLE mesh traffic.
 *
 * Middle relay nodes only forward the opaque ciphertext and cannot read or
 * modify private messages or file chunks between sender and destination.
 */
object MeshE2eeCrypto {
    private const val EC_ALGORITHM = "EC"
    private const val EC_CURVE = "secp256r1"
    private const val KEY_AGREEMENT_ALGORITHM = "ECDH"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val secureRandom = SecureRandom()

    fun generateKeyPair(): E2eeKeyPair {
        val generator = KeyPairGenerator.getInstance(EC_ALGORITHM)
        generator.initialize(ECGenParameterSpec(EC_CURVE), secureRandom)
        val kp = generator.generateKeyPair()
        val encoder = Base64.getEncoder()
        return E2eeKeyPair(
            privateKeyBase64 = encoder.encodeToString(kp.private.encoded),
            publicKeyBase64 = encoder.encodeToString(kp.public.encoded)
        )
    }

    fun encrypt(
        myKeyPair: E2eeKeyPair,
        recipientPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String,
        plaintext: ByteArray
    ): EncryptedBox {
        val aesKey = deriveSharedAesKey(
            myPrivateKeyBase64 = myKeyPair.privateKeyBase64,
            otherPublicKeyBase64 = recipientPublicKeyBase64,
            peerAHex = senderPeerHex,
            peerBHex = recipientPeerHex
        )

        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(senderPeerHex, recipientPeerHex))
        val ciphertext = cipher.doFinal(plaintext)

        val encoder = Base64.getEncoder()
        return EncryptedBox(
            senderPublicKeyBase64 = myKeyPair.publicKeyBase64,
            ivBase64 = encoder.encodeToString(iv),
            ciphertextBase64 = encoder.encodeToString(ciphertext)
        )
    }

    fun decrypt(
        myPrivateKeyBase64: String,
        senderPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String,
        ivBase64: String,
        ciphertextBase64: String
    ): ByteArray {
        val aesKey = deriveSharedAesKey(
            myPrivateKeyBase64 = myPrivateKeyBase64,
            otherPublicKeyBase64 = senderPublicKeyBase64,
            peerAHex = senderPeerHex,
            peerBHex = recipientPeerHex
        )

        val decoder = Base64.getDecoder()
        val iv = decoder.decode(ivBase64)
        val ciphertext = decoder.decode(ciphertextBase64)

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(senderPeerHex, recipientPeerHex))
        return cipher.doFinal(ciphertext)
    }

    /**
     * Binary AES-256-GCM encryption (no Base64/JSON overhead) for low-latency
     * real-time BLE voice frames. Returns Pair(iv[12], ciphertextWithTag).
     */
    fun encryptRaw(
        myPrivateKeyBase64: String,
        recipientPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String,
        plaintext: ByteArray,
        extraAad: ByteArray = ByteArray(0)
    ): Pair<ByteArray, ByteArray> {
        val aesKey = deriveSharedAesKey(
            myPrivateKeyBase64 = myPrivateKeyBase64,
            otherPublicKeyBase64 = recipientPublicKeyBase64,
            peerAHex = senderPeerHex,
            peerBHex = recipientPeerHex
        )
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(senderPeerHex, recipientPeerHex))
        if (extraAad.isNotEmpty()) cipher.updateAAD(extraAad)
        return iv to cipher.doFinal(plaintext)
    }

    /**
     * Binary AES-256-GCM decryption for real-time BLE voice frames.
     */
    fun decryptRaw(
        myPrivateKeyBase64: String,
        senderPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String,
        iv: ByteArray,
        ciphertext: ByteArray,
        extraAad: ByteArray = ByteArray(0)
    ): ByteArray {
        val aesKey = deriveSharedAesKey(
            myPrivateKeyBase64 = myPrivateKeyBase64,
            otherPublicKeyBase64 = senderPublicKeyBase64,
            peerAHex = senderPeerHex,
            peerBHex = recipientPeerHex
        )
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildAad(senderPeerHex, recipientPeerHex))
        if (extraAad.isNotEmpty()) cipher.updateAAD(extraAad)
        return cipher.doFinal(ciphertext)
    }

    private fun deriveSharedAesKey(
        myPrivateKeyBase64: String,
        otherPublicKeyBase64: String,
        peerAHex: String,
        peerBHex: String
    ): SecretKeySpec {
        val decoder = Base64.getDecoder()
        val keyFactory = KeyFactory.getInstance(EC_ALGORITHM)
        val myPrivateKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(decoder.decode(myPrivateKeyBase64)))
        val otherPublicKey = keyFactory.generatePublic(X509EncodedKeySpec(decoder.decode(otherPublicKeyBase64)))

        val agreement = KeyAgreement.getInstance(KEY_AGREEMENT_ALGORITHM)
        agreement.init(myPrivateKey)
        agreement.doPhase(otherPublicKey, true)
        val rawSharedSecret = agreement.generateSecret()

        // Domain-separated SHA-256 KDF bound to both canonical PeerIds (order-independent)
        val sortedPeers = listOf(peerAHex.lowercase(), peerBHex.lowercase()).sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("jss-bitchat-e2ee-v1:".toByteArray(Charsets.UTF_8))
        digest.update(sortedPeers[0].toByteArray(Charsets.UTF_8))
        digest.update(":".toByteArray(Charsets.UTF_8))
        digest.update(sortedPeers[1].toByteArray(Charsets.UTF_8))
        digest.update(rawSharedSecret)
        val keyBytes = digest.digest()
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun buildAad(senderPeerHex: String, recipientPeerHex: String): ByteArray {
        return "${senderPeerHex.lowercase()}->${recipientPeerHex.lowercase()}".toByteArray(Charsets.UTF_8)
    }
}
