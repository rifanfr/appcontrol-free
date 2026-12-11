package com.rifan.appcontrol

import android.content.Context
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import javax.net.ssl.SSLContext
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

class AdbCrypto(context: Context) {
    private val keyFile = File(context.filesDir, "adbkey.pkcs8")
    private var cachedKeyPair: KeyPair? = null

    fun hasCustomOrGeneratedKey(): Boolean = keyFile.exists()

    @Synchronized
    fun getOrCreateKeyPair(): KeyPair {
        cachedKeyPair?.let { return it }
        val pair = if (keyFile.exists()) {
            loadKeyPair(keyFile.readBytes())
        } else {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val generated = kpg.generateKeyPair()
            keyFile.writeBytes(generated.private.encoded)
            generated
        }
        cachedKeyPair = pair
        return pair
    }

    @Synchronized
    fun importPemPrivateKey(pemText: String): Result<Unit> {
        return try {
            val isPkcs1 = pemText.contains("BEGIN RSA PRIVATE KEY")
            val cleaned = pemText
                .replace("-----BEGIN RSA PRIVATE KEY-----", "")
                .replace("-----END RSA PRIVATE KEY-----", "")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace("\\s".toRegex(), "")
            val rawBytes = Base64.decode(cleaned, Base64.DEFAULT)
            val pkcs8Bytes = if (isPkcs1) wrapPkcs1ToPkcs8(rawBytes) else rawBytes
            val pair = loadKeyPair(pkcs8Bytes)
            keyFile.writeBytes(pkcs8Bytes)
            cachedKeyPair = pair
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Format file adbkey tidak valid: ${e.message}"))
        }
    }

    private fun loadKeyPair(pkcs8Bytes: ByteArray): KeyPair {
        val kf = KeyFactory.getInstance("RSA")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes)) as RSAPrivateCrtKey
        val pub = kf.generatePublic(RSAPublicKeySpec(priv.modulus, priv.publicExponent))
        return KeyPair(pub, priv)
    }

    /**
     * Signs ADB 20-byte AUTH token using PKCS#1 v1.5 with SHA-1 DigestInfo prefix
     * (Android adbd expects raw token inside SHA-1 DigestInfo without re-hashing).
     */
    fun signAdbToken(token: ByteArray): ByteArray {
        val pair = getOrCreateKeyPair()
        val digestInfoPrefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
        val payload = ByteArray(digestInfoPrefix.size + token.size)
        System.arraycopy(digestInfoPrefix, 0, payload, 0, digestInfoPrefix.size)
        System.arraycopy(token, 0, payload, digestInfoPrefix.size, token.size)

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pair.private)
        return cipher.doFinal(payload)
    }

    /**
     * Encodes public key into Android's classic 524-byte RSAPublicKey binary struct + Base64 + identifier.
     */
    fun getAdbPublicKeyPayload(): ByteArray {
        val pub = getOrCreateKeyPair().public as RSAPublicKey
        val keySizeWords = 64
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.modInverse(r32)).toInt()
        val rr = BigInteger.ONE.shiftLeft(keySizeWords * 32 * 2).mod(n)

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(keySizeWords)
        buf.putInt(n0inv)
        putBigIntWordsLE(buf, n, keySizeWords)
        putBigIntWordsLE(buf, rr, keySizeWords)
        buf.putInt(pub.publicExponent.toInt())

        val b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP)
        return "$b64 appcontrol@android\u0000".toByteArray(Charsets.UTF_8)
    }

    private fun putBigIntWordsLE(buf: ByteBuffer, value: BigInteger, words: Int) {
        var cur = value
        val mask = BigInteger.valueOf(0xFFFFFFFFL)
        for (i in 0 until words) {
            buf.putInt(cur.and(mask).toInt())
            cur = cur.shiftRight(32)
        }
    }

    /**
     * Builds an SSLContext with a pure-Kotlin self-signed X.509 v3 cert for ADB STLS (TLSv1.3).
     */
    fun createAdbSslContext(): SSLContext {
        val pair = getOrCreateKeyPair()
        val cert = generateSelfSignedX509(pair)
        val keyManager = object : X509ExtendedKeyManager() {
            private val alias = "adb"
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(alias)
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String = alias
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
            override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(cert)
            override fun getPrivateKey(alias: String?): PrivateKey = pair.private
        }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = try {
            SSLContext.getInstance("TLSv1.3")
        } catch (_: Exception) {
            SSLContext.getInstance("TLS")
        }
        ctx.init(arrayOf(keyManager), arrayOf(trustAll), SecureRandom())
        return ctx
    }

    private fun generateSelfSignedX509(pair: KeyPair): X509Certificate {
        val version = derTlv(0xA0, derInt(byteArrayOf(0x02)))
        val serial = derInt(byteArrayOf(0x01))
        val oidSha256Rsa = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
        val algId = derSeq(derTlv(0x06, oidSha256Rsa), derTlv(0x05, ByteArray(0)))
        val cnAttr = derSeq(
            derTlv(0x06, byteArrayOf(0x55, 0x04, 0x03)),
            derTlv(0x0C, "AppControlFree".toByteArray(Charsets.UTF_8))
        )
        val name = derSeq(derTlv(0x31, cnAttr))
        val validity = derSeq(
            derTlv(0x17, "240101000000Z".toByteArray(Charsets.US_ASCII)),
            derTlv(0x17, "491231235959Z".toByteArray(Charsets.US_ASCII))
        )
        val spki = pair.public.encoded
        val tbs = derSeq(version, serial, algId, name, validity, name, spki)

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(pair.private)
        sig.update(tbs)
        val signatureBytes = sig.sign()

        val bitString = ByteArray(1 + signatureBytes.size)
        bitString[0] = 0x00
        System.arraycopy(signatureBytes, 0, bitString, 1, signatureBytes.size)
        val certDer = derSeq(tbs, algId, derTlv(0x03, bitString))

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun wrapPkcs1ToPkcs8(pkcs1: ByteArray): ByteArray {
        val oidRsa = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01)
        val algId = derSeq(derTlv(0x06, oidRsa), derTlv(0x05, ByteArray(0)))
        return derSeq(derInt(byteArrayOf(0x00)), algId, derTlv(0x04, pkcs1))
    }

    private fun derLen(len: Int): ByteArray {
        if (len < 128) return byteArrayOf(len.toByte())
        val out = ByteArrayOutputStream()
        var temp = len
        val stack = ArrayList<Byte>()
        while (temp > 0) {
            stack.add((temp and 0xFF).toByte())
            temp = temp ushr 8
        }
        out.write(0x80 or stack.size)
        for (i in stack.size - 1 downTo 0) {
            out.write(stack[i].toInt())
        }
        return out.toByteArray()
    }

    private fun derTlv(tag: Int, content: ByteArray): ByteArray {
        val lenBytes = derLen(content.size)
        val out = ByteArray(1 + lenBytes.size + content.size)
        out[0] = tag.toByte()
        System.arraycopy(lenBytes, 0, out, 1, lenBytes.size)
        System.arraycopy(content, 0, out, 1 + lenBytes.size, content.size)
        return out
    }

    private fun derInt(bytes: ByteArray): ByteArray {
        val padded = if ((bytes[0].toInt() and 0x80) != 0) byteArrayOf(0x00) + bytes else bytes
        return derTlv(0x02, padded)
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) out.write(item)
        return derTlv(0x30, out.toByteArray())
    }
}
