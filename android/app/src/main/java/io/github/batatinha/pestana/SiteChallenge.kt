package io.github.batatinha.pestana

/** What a site's "show you are human" page looks like (see [Source.Challenge]); plain Kotlin, tested on the JVM. */
object SiteChallenge {
    private val marks = listOf(
        "challenge_required", "<title>Quick check</title>", "<title>Just a moment...</title>",
        "cf-chl-", "challenges.cloudflare.com", "g-recaptcha", "grecaptcha.render", "hcaptcha.com/1/api.js",
    )

    /** A refusal whose page is a captcha the person can pass, not a plain "no". */
    fun isChallenge(code: Int, body: String) = (code == 403 || code == 429 || code == 503) && marks.any { it in body }
}
