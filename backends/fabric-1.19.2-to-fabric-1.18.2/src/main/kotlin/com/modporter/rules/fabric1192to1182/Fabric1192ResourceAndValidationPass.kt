package com.modporter.rules.fabric1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Backports Fabric 1.19.2 metadata (`fabric.mod.json`, mixin configs, `pack.mcmeta`) to Fabric 1.18.2
 * and validates that zero 1.19.2-only imports or qualified type references remain after apply.
 */
internal class Fabric1192ResourceAndValidationPass(
    @Suppress("unused") private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Resources & Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.1192.mod-json",
        "fabric.1192.mixin-compat-level",
        "fabric.1192.pack-mcmeta",
        "fabric.1192.validate-no-1192-only-imports",
    )

    private val prettyJson = Json { prettyPrint = true }

    private val forbidden1192Types = setOf(
        "net.minecraft.util.math.random.Random",
        "net.minecraft.text.LiteralTextContent",
        "net.minecraft.text.TranslatableTextContent",
        "net.minecraft.command.CommandRegistryAccess",
        "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback",
        "net.minecraft.client.option.SimpleOption",
        "net.minecraft.network.message.SignedMessage",
        "net.minecraft.network.encryption.PlayerPublicKey",
        "net.minecraft.entity.mob.WardenEntity",
        "net.minecraft.entity.passive.AllayEntity",
        "net.minecraft.entity.passive.FrogEntity",
        "net.minecraft.entity.passive.TadpoleEntity",
    ) + Fabric1192Mappings.classRenames.keys

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        // 1. fabric.mod.json depends.minecraft -> ~1.18.2
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val parsed = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull()
            if (parsed == null) {
                refusals.add(RuleRefusal("fabric.1192.mod-json", fmj, 1, "Invalid fabric.mod.json"))
            } else {
                val depends = parsed["depends"] as? JsonObject
                if (depends != null && depends.containsKey("minecraft")) {
                    val oldMc = depends["minecraft"]
                    val needsUpdate = when (oldMc) {
                        is JsonPrimitive -> oldMc.content.contains("1.19") && !oldMc.content.contains("1.18.2")
                        is JsonArray -> oldMc.any { (it as? JsonPrimitive)?.content?.contains("1.19") == true } &&
                            oldMc.none { (it as? JsonPrimitive)?.content?.contains("1.18.2") == true }
                        else -> false
                    }
                    if (needsUpdate) {
                        val updatedDepends = JsonObject(depends + ("minecraft" to JsonPrimitive("~1.18.2")))
                        val updatedRoot = JsonObject(parsed + ("depends" to updatedDepends))
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
                        changes.add(
                            Change(
                                fmj,
                                1,
                                "Update fabric.mod.json minecraft dependency to ~1.18.2",
                                "minecraft=$oldMc",
                                "minecraft=\"~1.18.2\"",
                                Confidence.HIGH,
                                "fabric.1192.mod-json",
                            )
                        )
                        accepted.add("fabric.1192.mod-json")
                        if (write) fmj.writeText(rendered)
                    }
                }
            }
        }

        // 2. Mixin config compatibilityLevel -> JAVA_17
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            val obj = runCatching { Json.parseToJsonElement(cfgPath.readText()).jsonObject }.getOrNull() ?: continue
            val oldCompat = (obj["compatibilityLevel"] as? JsonPrimitive)?.content
            if (oldCompat != null && oldCompat != "JAVA_17") {
                val updated = JsonObject(obj + ("compatibilityLevel" to JsonPrimitive("JAVA_17")))
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Set mixin config compatibilityLevel to JAVA_17",
                        "${decl.configName} ($oldCompat)",
                        "${decl.configName} (JAVA_17)",
                        Confidence.HIGH,
                        "fabric.1192.mixin-compat-level",
                    )
                )
                accepted.add("fabric.1192.mixin-compat-level")
                if (write) cfgPath.writeText(rendered)
            }
        }

        // 3. pack.mcmeta pack_format for Minecraft 1.18.2 (resource=8, data=9)
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = runCatching { Json.parseToJsonElement(metadata.readText()).jsonObject }.getOrNull()
            if (document == null) {
                refusals.add(RuleRefusal("fabric.1192.pack-mcmeta", metadata, 1, "Invalid pack.mcmeta JSON"))
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(RuleRefusal("fabric.1192.pack-mcmeta", metadata, 1, "Missing 'pack' object in pack.mcmeta"))
                continue
            }
            val targetFormat = if (hasData && !hasAssets) 9 else 8
            val updatedPack = JsonObject(pack + ("pack_format" to JsonPrimitive(targetFormat)))
            val migrated = JsonObject(document + ("pack" to updatedPack))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Backport pack.mcmeta pack_format for Minecraft 1.18.2 ($targetFormat)",
                        "pack_format=${pack["pack_format"] ?: "(none)"}",
                        "pack_format=$targetFormat",
                        Confidence.HIGH,
                        "fabric.1192.pack-mcmeta",
                    )
                )
                accepted.add("fabric.1192.pack-mcmeta")
                if (write) metadata.writeText(rendered)
            }
        }

        // 4. Validate zero 1.19.2-only imports or qualified references remain after apply
        if (write) {
            val updatedInfo = Fabric1192ProjectLayout.inspect(root)
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )
            val parsedUpdated = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (file in updatedInfo.allJavaFiles) {
                val res = parser.parse(file)
                if (!res.isSuccessful || res.result.isEmpty) {
                    refusals.add(RuleRefusal("fabric.1192.validate-no-1192-only-imports", file, 1, "Failed to parse Java AST during validation."))
                    continue
                }
                parsedUpdated[file] = res.result.get()
            }
            val allTypes = Fabric1192AstResolver.collectProjectTypes(parsedUpdated)
            for ((file, cu) in parsedUpdated) {
                val resolver = Fabric1192AstResolver(cu, allTypes)
                for (imp in cu.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbidden1192Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1192.validate-no-1192-only-imports",
                                file,
                                imp.begin.map { it.line }.orElse(1),
                                "1.19.2-only import remains after backport: ${imp.nameAsString}"
                            )
                        )
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty) continue
                    val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                    if (fqn in forbidden1192Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1192.validate-no-1192-only-imports",
                                file,
                                t.begin.map { it.line }.orElse(1),
                                "1.19.2-only qualified type remains after backport: $fqn"
                            )
                        )
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                    if (fqn in forbidden1192Types) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1192.validate-no-1192-only-imports",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "1.19.2-only static reference remains after backport: $fqn"
                            )
                        )
                    }
                }
            }
            if (refusals.none { it.ruleId == "fabric.1192.validate-no-1192-only-imports" }) {
                accepted.add("fabric.1192.validate-no-1192-only-imports")
                notes.add(ReportNote("Validation", "Verified zero 1.19.2-only imports or qualified references remain across ${updatedInfo.allJavaFiles.size} Java files."))
            }
        }

        return PassResult(name, changes, notes = notes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
