package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.SourceMask
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable private data class PublicRuntimeDelta(val from: String, val to: String, val file: String, val oldBlock: String, val newBlock: String)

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
}
