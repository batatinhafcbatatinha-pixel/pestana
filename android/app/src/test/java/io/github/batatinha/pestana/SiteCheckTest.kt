package io.github.batatinha.pestana

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteCheckTest {
    @Test
    fun recognisesTheChecksAPersonCanPass() {
        // Songsterr's API behind its gate, and the gate's page.
        assertTrue(SiteChallenge.isChallenge(429, """{"error":"challenge_required","challenge_url":"/__gate/challenge?return=/"}"""))
        assertTrue(SiteChallenge.isChallenge(429, "<html><head><title>Quick check</title></head><script>grecaptcha.render('box')</script>"))
        // Cloudflare's.
        assertTrue(SiteChallenge.isChallenge(403, "<title>Just a moment...</title><script src=\"https://challenges.cloudflare.com/x\"></script>"))
    }

    @Test
    fun aRefusalOrAMissingPageIsNotACheck() {
        assertFalse(SiteChallenge.isChallenge(429, ""))
        assertFalse(SiteChallenge.isChallenge(403, "<title>Access Denied</title>"))
        assertFalse(SiteChallenge.isChallenge(404, "challenge_required"))
        // A page that merely mentions reCAPTCHA in its footer, served normally.
        assertFalse(SiteChallenge.isChallenge(200, "protected by g-recaptcha"))
    }
}
