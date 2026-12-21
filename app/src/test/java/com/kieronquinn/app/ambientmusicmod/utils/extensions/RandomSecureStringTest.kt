package com.kieronquinn.app.ambientmusicmod.utils.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RandomSecureStringTest {

    @Test
    fun outputIsNotEmpty() {
        assertTrue(randomSecureString(16).isNotEmpty())
    }

    @Test
    fun outputUsesUrlSafeBase64CharactersOnly() {
        val urlSafe = Regex("^[A-Za-z0-9_-]+$")
        repeat(16) {
            assertTrue(randomSecureString(32).matches(urlSafe))
        }
    }

    @Test
    fun outputLengthMatchesBase64OfRequestedByteCount() {
        // randomSecureString(n) base64-encodes n random bytes without padding:
        // unpadded length == ceil(4n / 3)
        for (n in intArrayOf(1, 3, 8, 16, 32, 64)) {
            val expected = (4 * n + 2) / 3
            assertEquals("length for n=$n", expected, randomSecureString(n).length)
        }
    }

    @Test
    fun decodedOutputHasExactlyTheRequestedNumberOfBytes() {
        for (n in intArrayOf(1, 16, 32)) {
            val decoded = Base64.getUrlDecoder().decode(randomSecureString(n))
            assertEquals(n, decoded.size)
        }
    }

    @Test
    fun consecutiveCallsProduceDifferentValues() {
        val first = randomSecureString(16)
        val second = randomSecureString(16)
        assertNotEquals(first, second)
    }

    @Test
    fun zeroLengthProducesEmptyString() {
        assertEquals("", randomSecureString(0))
    }
}
