package com.walkingtogether.features.invites

import java.security.SecureRandom

/**
 * Short, URL-safe invite codes.
 *
 * The alphabet omits look-alike characters (`0/O`, `1/I`) so a code stays
 * unambiguous when read aloud or typed by hand. Randomness comes from
 * [SecureRandom]; uniqueness is enforced by `invites.code UNIQUE` and retried
 * by [InviteService].
 */
object InviteCodeGenerator {

    const val CODE_LENGTH = 8

    /** 32 unambiguous upper-case letters + digits. */
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val random = SecureRandom()

    /** Generates a code; the API uses the default length of [CODE_LENGTH]. */
    fun generate(length: Int = CODE_LENGTH): String {
        require(length in 6..10) { "Invite code length must be between 6 and 10" }
        return buildString(length) {
            repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        }
    }
}
