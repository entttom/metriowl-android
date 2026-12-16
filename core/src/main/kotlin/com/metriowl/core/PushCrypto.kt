package com.metriowl.core

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.*
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object PushCrypto {
    private val curve = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }

    private fun coordinate(value: BigInteger) = (ByteArray(32) + value.toByteArray()).takeLast(32).toByteArray()

    fun point(publicKey: ECPublicKey): ByteArray = byteArrayOf(4) +
        coordinate(publicKey.w.affineX) + coordinate(publicKey.w.affineY)

    private fun mac(key: ByteArray, input: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(input)
    }

    // RFC 8291: a single final aes128gcm record. Never display unauthenticated bytes.
    fun decrypt(encoded: String, receiver: ByteArray, privateKey: PrivateKey, auth: ByteArray): String? =
        runCatching {
            require(encoded.length < 8192 && auth.size == 16 && receiver.size == 65)
            val buffer = ByteBuffer.wrap(encoded.unbase())
            val salt = ByteArray(16).also { buffer.get(it) }
            val rs = buffer.int
            require(buffer.get().toInt() == 65)
            val sender = ByteArray(65).also { buffer.get(it) }
            require(sender[0].toInt() == 4 && buffer.remaining() in 17..rs)
            val point = ECPoint(BigInteger(1, sender.copyOfRange(1, 33)), BigInteger(1, sender.copyOfRange(33, 65)))
            val pub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve))
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(privateKey)
                doPhase(pub, true)
                generateSecret()
            }
            val ikm = mac(mac(auth, shared), "WebPush: info\u0000".toByteArray() + receiver + sender + byteArrayOf(1))
            val prk = mac(salt, ikm)
            val key = mac(prk, "Content-Encoding: aes128gcm\u0000\u0001".toByteArray()).copyOf(16)
            val nonce = mac(prk, "Content-Encoding: nonce\u0000\u0001".toByteArray()).copyOf(12)
            val raw = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                doFinal(ByteArray(buffer.remaining()).also { buffer.get(it) })
            }
            val end = raw.indexOfLast { it.toInt() != 0 }
            require(end in 1..2800 && raw[end].toInt() == 2)
            raw.copyOf(end).toString(Charsets.UTF_8)
        }.getOrNull()
}
