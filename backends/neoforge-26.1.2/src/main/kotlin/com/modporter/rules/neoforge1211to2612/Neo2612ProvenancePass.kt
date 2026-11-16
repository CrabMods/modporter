package com.modporter.rules.neoforge1211to2612

import com.modporter.AppInfo
import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import kotlin.io.path.*

/** Retain the input port's attribution while describing this exact migration and its generated code. */
class Neo2612ProvenancePass(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 provenance"
    override val order = 4
    private val json = Json { prettyPrint = true }
    init { require(context.source.platform == "neoforge@1.21.1" && context.target.platform == "neoforge@26.1.2") }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    private fun sha(path: Path) = Files.newInputStream(path).use { stream ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) { val count = stream.read(buffer); if (count == -1) break; digest.update(buffer, 0, count) }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream(name)) { "Missing bundled resource: $name" }.bufferedReader().use { it.readText() }
    private fun process(project: Path, write: Boolean): PassResult {
        val edits = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        fun update(path: Path, text: String) {
            val before = if (path.exists()) path.readText() else ""
            if (before == text) return
            edits[path] = text
            changes.removeAll { it.file == path }
            changes += Change(path, 1, "Bind current migration provenance and generated support licensing", before, text, Confidence.HIGH, "neo2612-provenance")
        }
        try {
            val properties = Properties().apply { project.resolve("gradle.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
            val modId = properties.getProperty("mod_id") ?: properties.getProperty("modid")
            require(modId == null || modId.matches(Regex("[a-z][a-z0-9_]{1,63}"))) { "Support provenance needs a literal owning mod_id" }
            val support = if (modId != null) project.resolve("src/main/java/com/modporter/generated/$modId/v2612") else null
            val files = if (support?.isDirectory() == true) Files.walk(support).use { paths -> paths.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList() } else emptyList()
            val records = buildJsonArray { for (file in files) add(buildJsonObject {
                require(file.readText().contains("SPDX-License-Identifier: Apache-2.0")) { "Generated support source has no declared license: ${file.name}" }
                put("path", project.relativize(file).toString().replace('\\', '/')); put("sha256", sha(file)); put("license", "Apache-2.0")
            }) }
            if (files.isNotEmpty()) {
                val license = project.resolve("MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt")
                val text = resource("/META-INF/modporter/LICENSE")
                require(text.contains("Apache License") && text.contains("Version 2.0"))
                require(!license.exists() || license.readText() == text) { "Support license conflicts with an input file" }
                update(license, text)
            }
            val metadata = project.resolve("MODPORTER-PROVENANCE.json")
            if (metadata.exists()) {
                val input = json.parseToJsonElement(metadata.readText()).jsonObject
                val priorMigration = input["migration"]?.jsonObject
                if (priorMigration?.get("to")?.jsonPrimitive?.content == context.target.platform) {
                    require(priorMigration["from"]?.jsonPrimitive?.content == context.source.platform && input["generatedSupportSources"] == records) {
                        "Previously migrated provenance no longer matches its source-bound generated files"
                    }
                } else {
                    require(input["schemaVersion"]?.jsonPrimitive?.int == 1 && input["generator"]?.jsonObject?.get("name")?.jsonPrimitive?.content == "ModPorter") {
                        "Input provenance is not a supported ModPorter source record"
                    }
                    val version = Neo2612Packaging.literalProjectVersion(project) ?: properties.getProperty("mod_version")
                        ?: throw IllegalArgumentException("A prior candidate needs a literal target project version or mod_version")
                    val candidate = input.getValue("candidate").jsonObject
                    val tool = Path.of(Neo2612ProvenancePass::class.java.protectionDomain.codeSource.location.toURI())
                    val generator = buildJsonObject {
                        put("name", AppInfo.name); put("version", AppInfo.version); put("repository", "https://github.com/CrabMods/modporter"); put("license", "Apache-2.0")
                        if (tool.isRegularFile()) { put("jarFile", tool.name); put("jarSha256", sha(tool)); put("distribution", "development") }
                        else put("distribution", "development classes")
                    }
                    val migration = buildJsonObject {
                        put("from", context.source.platform); put("to", context.target.platform); put("targetLoaderVersion", context.target.loaderVersion)
                        put("rulePack", "neoforge1211-neoforge2612"); put("validation", "separate exact-artifact strict receipts")
                        val inventory = project.resolve(".modporter/source-sdk/inventory-current.json")
                        if (inventory.isRegularFile()) put("sourceSdkInventorySha256", sha(inventory))
                    }
                    val policy = input["policy"]?.jsonObject.orEmpty() + mapOf("metadataAndPackagingEditsOnly" to JsonPrimitive(false), "modLogicHandPatches" to JsonPrimitive(false))
                    val output = JsonObject(input + mapOf("schemaVersion" to JsonPrimitive(2), "inputPort" to input, "generator" to generator,
                        "candidate" to JsonObject(candidate + ("version" to JsonPrimitive(version))), "migration" to migration,
                        "generatedSupportSources" to records, "supportLicense" to if (files.isEmpty()) JsonNull else JsonPrimitive("Apache-2.0"), "policy" to JsonObject(policy)))
                    update(metadata, json.encodeToString(JsonObject.serializer(), output) + "\n")
                    val notice = project.resolve("MODPORTER-NOTICE")
                    if (notice.exists()) {
                        // The previous notice is evidence of the input generation, including its original attribution.
                        val withNotice = JsonObject(output + ("inputPortNotice" to JsonPrimitive(notice.readText())))
                        update(metadata, json.encodeToString(JsonObject.serializer(), withNotice) + "\n")
                        val display = candidate["displayName"]?.jsonPrimitive?.content ?: modId.orEmpty()
                        val text = resource("/rules/neoforge1211to2612/candidate-notice.txt.template").replace("@DISPLAY_NAME@", display).replace("@VERSION@", version)
                            .replace("@FROM@", context.source.platform).replace("@TO@", context.target.platform)
                            .replace("@SUPPORT_LICENSE_NOTICE@", if (files.isEmpty()) "" else "Generated ModPorter support sources use Apache-2.0; the license is included\nat META-INF/modporter/neoforge-26.1.2/Apache-2.0.txt.")
                        update(notice, text)
                    }
                }
            }
        } catch (failure: Exception) {
            errors += "Cannot preserve migration provenance: ${failure.message}"
        }
        if (write && errors.isEmpty()) edits.forEach { (path, text) -> path.parent.createDirectories(); path.writeText(text) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }
}
