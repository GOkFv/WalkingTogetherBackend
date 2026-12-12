package com.walkingtogether.core.database

import java.sql.SQLException

/**
 * SQL-state helpers for translating PostgreSQL constraint failures into API errors
 * instead of leaking a 500 to the client.
 */
private const val UNIQUE_VIOLATION = "23505"
private const val FOREIGN_KEY_VIOLATION = "23503"

fun Throwable.isUniqueViolation(): Boolean = hasSqlState(UNIQUE_VIOLATION)

fun Throwable.isForeignKeyViolation(): Boolean = hasSqlState(FOREIGN_KEY_VIOLATION)

private fun Throwable.hasSqlState(state: String): Boolean =
    generateSequence(this) { it.cause }
        .filterIsInstance<SQLException>()
        .any { it.sqlState == state }
