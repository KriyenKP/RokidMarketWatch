package com.rokid.marketwatch.exness

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Minimal pure-Kotlin Ed25519 signing (RFC 8032, "pure" Ed25519, no context).
 *
 * Exists because java.security Ed25519 / EdECPrivateKeySpec is not available on Android 12 (API 32).
 * Uses BigInteger arithmetic over extended twisted-Edwards coordinates. Not hardened against
 * timing side channels beyond doing the same group operations for every scalar bit.
 */
object Ed25519 {

    private val TWO: BigInteger = BigInteger.valueOf(2) // BigInteger.TWO needs a newer Android API
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

    /** Point in extended coordinates: x = X/Z, y = Y/Z, x*y = T/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private val BASE: Point = run {
        val y = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        val x = recoverX(y, sign = 0)
        Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    /** 32-byte public key for a 32-byte seed. */
    fun publicKey(seed: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val h = sha512(seed)
        return encode(scalarMult(clampedScalar(h), BASE))
    }

    /** 64-byte signature of message using a 32-byte seed (RFC 8032 Ed25519, pure, no context). */
    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val h = sha512(seed)
        val s = clampedScalar(h)
        val prefix = h.copyOfRange(32, 64)
        val publicKey = encode(scalarMult(s, BASE))

        val r = fromLittleEndian(sha512(prefix, message)).mod(L)
        val rEncoded = encode(scalarMult(r, BASE))
        val k = fromLittleEndian(sha512(rEncoded, publicKey, message)).mod(L)
        val sigS = r.add(k.multiply(s)).mod(L)

        return rEncoded + toLittleEndian32(sigS)
    }

    // --- Group arithmetic (RFC 8032 section 5.1.4, a = -1) ---

    private fun add(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = p.t.multiply(D2).multiply(q.t).mod(P)
        val d = p.z.shiftLeft(1).multiply(q.z).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun double(p: Point): Point {
        val a = p.x.multiply(p.x).mod(P)
        val b = p.y.multiply(p.y).mod(P)
        val c = p.z.multiply(p.z).shiftLeft(1).mod(P)
        val h = a.add(b)
        val xy = p.x.add(p.y)
        val e = h.subtract(xy.multiply(xy)).mod(P)
        val g = a.subtract(b)
        val f = c.add(g)
        return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    /** Double-and-add over a fixed 256 bits; the same add/double sequence runs for every scalar. */
    private fun scalarMult(k: BigInteger, p: Point): Point {
        var q = IDENTITY
        for (i in 255 downTo 0) {
            q = double(q)
            val sum = add(q, p)
            q = if (k.testBit(i)) sum else q
        }
        return q
    }

    private fun encode(p: Point): ByteArray {
        val zInv = p.z.modPow(P.subtract(TWO), P)
        val x = p.x.multiply(zInv).mod(P)
        val y = p.y.multiply(zInv).mod(P)
        val out = toLittleEndian32(y)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun recoverX(y: BigInteger, sign: Int): BigInteger {
        val y2 = y.multiply(y)
        val x2 = y2.subtract(BigInteger.ONE)
            .multiply(D.multiply(y2).add(BigInteger.ONE).modInverse(P)).mod(P)
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
        if (x.testBit(0) != (sign == 1)) x = P.subtract(x)
        return x
    }

    // --- Helpers ---

    private fun clampedScalar(h: ByteArray): BigInteger {
        val a = h.copyOfRange(0, 32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = ((a[31].toInt() and 127) or 64).toByte()
        return fromLittleEndian(a)
    }

    private fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    private fun fromLittleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun toLittleEndian32(n: BigInteger): ByteArray {
        val be = n.toByteArray() // big-endian, may carry a leading sign byte
        val out = ByteArray(32)
        for (i in 0 until minOf(32, be.size)) out[i] = be[be.size - 1 - i]
        return out
    }
}
