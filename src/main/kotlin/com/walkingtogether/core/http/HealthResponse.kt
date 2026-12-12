package com.walkingtogether.core.http

import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(
    val status: String,
    val database: String,
    val timestamp: String,
)
