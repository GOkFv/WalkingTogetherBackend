package com.walkingtogether.core.security

import at.favre.lib.crypto.bcrypt.BCrypt

object PasswordHasher {

    fun hash(password: String): String {
        return BCrypt.withDefaults().hashToString(12, password.toCharArray())
    }

    fun verify(password: String, hash: String): Boolean {
        val result = BCrypt.verifyer().verify(password.toCharArray(), hash)
        return result.verified
    }
}