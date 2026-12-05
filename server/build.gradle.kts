plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.pqopay.server.MainKt")
}

dependencies {
    implementation(project(":core"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.json)
    implementation(libs.logback)
    implementation(libs.postgres.jdbc)
    implementation(libs.hikari)
    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.postgres)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.embedded.postgres)
    testRuntimeOnly(libs.flyway.postgres)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
}

// Server on an embedded PostgreSQL that keeps its data in server/data/pg.
tasks.register<JavaExec>("runDev") {
    group = "application"
    description = "Runs the server against a local embedded PostgreSQL"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.pqopay.server.DevServerKt")
    workingDir = projectDir
    environment("PQO_DEV_PAYMENTS", "1")
}

// End-to-end check against a running server: ./gradlew :server:smoke -PserverUrl=https://...
tasks.register<JavaExec>("smoke") {
    group = "verification"
    description = "Runs register, load, offline transfer, sync, double spend and refresh against a live server"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.pqopay.server.SmokeKt")
    args(providers.gradleProperty("serverUrl").getOrElse("http://127.0.0.1:8080"))
}
