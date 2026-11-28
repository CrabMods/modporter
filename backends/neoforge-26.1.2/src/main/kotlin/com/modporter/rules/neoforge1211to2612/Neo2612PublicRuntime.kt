package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.SourceMask
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable private data class PublicRuntimeDelta(val from: String, val to: String, val file: String, val oldBlock: String, val newBlock: String,
    val launcherOldBlock: String = "", val launcherNewBlock: String = "",
    val inventorySourceSha256: List<String> = emptyList(),val inventoryResource: String = "")

/** Move the reviewed public ensure command to Gradle's supported process provider without weakening its gate. */
internal object Neo2612PublicRuntime {
    private val delta = Json.decodeFromString<PublicRuntimeDelta>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/public-runtime.json"))
        .bufferedReader().use { it.readText() }).also {
        require(it.from == "neoforge@1.21.1" && it.to == "neoforge@26.1.2" && it.file == "gradle/modporter-testing.gradle")
    }
    fun migrate(source: String): String {
        val code = SourceMask.mask(source)
        if (!Regex("""\bproject\.exec\s*\{""").containsMatchIn(code)) return source
        val ending = if (source.contains("\r\n")) "\r\n" else "\n"
        val old = delta.oldBlock.replace("\n", ending)
        val replacement = delta.newBlock.replace("\n", ending)
        val index = source.indexOf(old)
        require(index >= 0 && source.indexOf(old, index + 1) == -1 &&
            code.indexOf("project.exec", index) == index + old.indexOf("project.exec")) {
            "Public runtime ensure has an unsupported process contract; its command was preserved"
        }
        return source.replaceRange(index until index + old.length, replacement)
    }
    fun migrateLauncher(source: String): String {
        if (delta.launcherOldBlock.isEmpty()) return source
        val ending = if (source.contains("\r\n")) "\r\n" else "\n"
        val old = delta.launcherOldBlock.replace("\n", ending)
        val replacement = delta.launcherNewBlock.replace("\n", ending)
        val index = source.indexOf(old)
        if (index < 0) {
            require(!source.contains("build_file = project_root / \"build.gradle\"")) { "Public launcher has an unsupported Gradle build-file contract" }
            return source
        }
        require(source.indexOf(old, index + 1) == -1)
        return source.replaceRange(index until index + old.length, replacement)
    }
    /** Replace only reviewed tool-owned inventories, preserving user-edited runtime scripts. */
    fun migrateInventory(source:String):String {
        if(delta.inventoryResource.isEmpty())return source
        val normalized=source.removePrefix("\uFEFF").replace("\r\n","\n")
        val current=requireNotNull(javaClass.getResourceAsStream(delta.inventoryResource)).bufferedReader().use { it.readText() }.removePrefix("\uFEFF").replace("\r\n","\n")
        if(normalized==current)return source
        val hash=MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
        if(hash !in delta.inventorySourceSha256)return source
        return if(source.contains("\r\n"))current.replace("\n","\r\n") else current
    }
}
