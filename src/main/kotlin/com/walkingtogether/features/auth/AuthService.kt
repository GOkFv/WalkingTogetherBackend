package com.walkingtogether.features.auth

import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.models.AuthResponse
import com.walkingtogether.features.auth.models.LoginRequest
import com.walkingtogether.features.auth.models.RegisterRequest
import com.walkingtogether.features.auth.models.UserResponse

class AuthService(
    private val repository: AuthRepository,
    private val hasher: PasswordHasher,
    private val jwtService: JwtService
) {

    fun register(request: RegisterRequest): AuthResponse {

        val existingUser = repository.findByEmail(request.email)
        if (existingUser != null) {
            throw IllegalArgumentException("User already exists")
        }

        val hashedPassword = hasher.hash(request.password)

        val username = request.email.substringBefore("@") // временно

        val userId = repository.createUser(
            email = request.email,
            passwordHash = hashedPassword,
            username = username
        )

        val token = jwtService.generateToken(userId)

        return AuthResponse(token)
    }

    fun login(request: LoginRequest): AuthResponse {

        val user = repository.findByEmail(request.email)
            ?: throw IllegalArgumentException("Invalid credentials")

        val isValid = hasher.verify(
            request.password,
            user.passwordHash
        )

        if (!isValid) {
            throw IllegalArgumentException("Invalid credentials")
        }

        val token = jwtService.generateToken(user.id)

        return AuthResponse(token)
    }

    fun getMe(userId: Int): UserResponse {
        val user = repository.findById(userId)
            ?: throw IllegalArgumentException("User not found")

        return UserResponse(
            id = user.id,
            email = user.email,
            username = user.username
        )
    }
}