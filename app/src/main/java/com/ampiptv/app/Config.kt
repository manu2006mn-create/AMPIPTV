package com.ampiptv.app

/**
 * Configurare centrală, într-un singur loc.
 *
 * Serverul de asociere este Worker-ul Cloudflare existent al lui Manu,
 * cu rutele /api/pairings și pagina mobilă /adauga deja deployate.
 */
object Config {
    const val SERVER_BASE_URL = "https://manu-iptv.manu2006mn-6e2.workers.dev"

    fun mobilePageUrl(code: String): String = "$SERVER_BASE_URL/adauga?cod=$code"

    const val ACTIVATION_POLL_MS = 8_000L
    const val PAIRING_POLL_MS = 3_000L
    const val PAIRING_TIMEOUT_MS = 10 * 60 * 1_000L
    const val HTTP_TIMEOUT_MS = 15_000
}
