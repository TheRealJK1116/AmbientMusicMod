package com.kieronquinn.app.ambientmusicmod.repositories

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the external access token check ([verifyExternalAccessToken]) used by
 * [ExternalAccessRepositoryImpl] before honouring exported-broadcast commands.
 */
class ExternalAccessTokenTest {

    @Test
    fun tokenNotRequiredAcceptsAnyRequest() {
        assertTrue(
            verifyExternalAccessToken(required = false, expected = "secret", provided = null)
        )
        assertTrue(
            verifyExternalAccessToken(
                required = false, expected = "secret", provided = "anything"
            )
        )
    }

    @Test
    fun missingTokenExtraIsRejectedWhenRequired() {
        assertFalse(
            verifyExternalAccessToken(required = true, expected = "secret", provided = null)
        )
    }

    @Test
    fun wrongTokenIsRejectedWhenRequired() {
        assertFalse(
            verifyExternalAccessToken(
                required = true, expected = "secret", provided = "wrong"
            )
        )
    }

    @Test
    fun matchingTokenIsAcceptedWhenRequired() {
        assertTrue(
            verifyExternalAccessToken(
                required = true, expected = "secret", provided = "secret"
            )
        )
    }

    @Test
    fun nullStoredTokenNeverMatchesAPresentedToken() {
        assertFalse(
            verifyExternalAccessToken(required = true, expected = null, provided = "secret")
        )
    }
}
