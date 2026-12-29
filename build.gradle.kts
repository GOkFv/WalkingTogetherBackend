import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.ServiceFileTransformer

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktor)
    alias(libs.plugins.kotlin.serialization)
}

group = "com.walkingtogether"
version = "0.0.1"

application {
    mainClass.set("com.walkingtogether.ApplicationKt")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // Ktor server
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.default.headers)
    implementation(libs.ktor.server.websockets)
    implementation(libs.logback.classic)

    // RuStore push HTTP client (server -> vkpns.rustore.ru)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)

    // Database
    implementation(libs.exposed.core)
    implementation(libs.exposed.dao)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.java.time)
    implementation(libs.exposed.json)
    implementation(libs.postgresql)
    implementation(libs.hikaricp)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)

    // Security
    implementation(libs.bcrypt)
    // SMTP mail for one-time email verification codes.
    implementation("org.eclipse.angus:angus-mail:2.0.3")

    // Tests
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.websockets)
    testImplementation(libs.kotlin.test.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "skipped", "failed")
    }
}

// The fat jar must merge META-INF/services files, otherwise dependency plugins
// registered via ServiceLoader (e.g. Flyway database/resource plugins) are lost.
// Duplicates must be INCLUDEd: the Ktor plugin sets EXCLUDE for the shadow jar, which
// drops all but one provider file before the merging transformer can see it.
tasks.named<ShadowJar>("shadowJar") {
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    transform(ServiceFileTransformer::class.java) {
        path = "META-INF/services"
    }
}
