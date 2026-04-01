package com.walkingtogether.core.database

import com.walkingtogether.features.auth.table.Users
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

object DatabaseFactory {

    fun init() {

        val config = HikariConfig().apply {
            jdbcUrl = "jdbc:postgresql://localhost:5432/walking_db"
            driverClassName = "org.postgresql.Driver"
            username = "walking"
            password = "walking123"
            maximumPoolSize = 3
        }

        val dataSource = HikariDataSource(config)

        Database.Companion.connect(dataSource)

        transaction {
            SchemaUtils.create(Users)
        }
    }
}