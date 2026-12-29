package com.modporter.rules.fabric1192to1201

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/** Independent coordinate identities from validation/prepare_sdk.py. The SDK
 * lock authenticates its files, but a renamed JAR can itself be in a valid lock. */
internal class Fabric1192YarnPins(
    private val sourceSha256: String = "116df44bc49704d9e0ac8f4e99eb0f7ae5550c6041ff7f2915461e776283301f",
    private val targetSha256: String = "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea",
) {
    fun source(jars: List<Path>) = build(jars, "1.19.2", "28", sourceSha256)
    fun target(jars: List<Path>) = build(jars, "1.20.1", "10", targetSha256)

    private fun build(jars: List<Path>, version: String, number: String, digest: String): String? {
        val name = "yarn-$version+build.$number-v2.jar"
        var found = false
        for (path in jars) {
            val filename = path.fileName.toString()
            JarFile(path.toFile()).use { jar ->
                val entries = jar.entries().asSequence().filter { it.name == "mappings/mappings.tiny" }.toList()
                if (entries.isEmpty() && !filename.startsWith("yarn-")) return@use
                val mapping = entries.singleOrNull() ?: return null
                jar.getInputStream(mapping).bufferedReader().use tiny@{ reader ->
                    val header = reader.readLine()
                    if (header == "tiny\t2\t0\tofficial\tintermediary" && filename == "intermediary-$version-v2.jar") {
                        return@tiny
                    }
                    if (found || filename != name || header != "tiny\t2\t0\tintermediary\tnamed") return null
                    val row = reader.readLine()?.split('\t') ?: return null
                    if (row.size != 3 || row.first() != "c" || row.any { it.isBlank() }) return null
                    val sha = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                    if (HexFormat.of().formatHex(sha) != digest) return null
                    found = true
                }
            }
        }
        return if (found) number else null
    }
}
