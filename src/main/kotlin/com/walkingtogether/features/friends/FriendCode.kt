package com.walkingtogether.features.friends

import java.security.SecureRandom

/** Short human-friendly friend code, e.g. `WT-7K3P9Q2A`. */
object FriendCode {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun generate(): String = buildString {
        append("WT-")
        repeat(8) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /** Users may type lowercase / spaces around the code. */
    fun normalize(raw: String): String = raw.trim().uppercase()
}
