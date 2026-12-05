package com.pqopay.server

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.io.File

/**
 * Runs the server on a real PostgreSQL without needing Docker: an embedded instance with
 * its data under data/pg, kept between runs. Start it with `./gradlew :server:runDev`.
 * Lives in the test source set so the embedded binaries never ship in the server image.
 */
fun main() {
    val dir = File(System.getenv("PQO_DATA_DIR") ?: "data", "pg").apply { mkdirs() }
    val pg = EmbeddedPostgres.builder()
        .setDataDirectory(dir)
        .setCleanDataDirectory(false)
        .setPort(54329)
        .start()
    Runtime.getRuntime().addShutdownHook(Thread { pg.close() })
    println("PostgreSQL on localhost:54329 (user postgres, db postgres), data in ${dir.absolutePath}")

    val ds = pg.postgresDatabase
    PostgresStore.migrate(ds)
    runServer(PostgresStore(ds))
}
