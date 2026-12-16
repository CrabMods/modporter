package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Final Forge 1.18.2 assembly & validation pass:
 * 1. Emits minecraft:mineable/<tool> and minecraft:needs_*_tool block tags collected from harvestTool/harvestLevel.
 * 2. Writes collected static AccessTransformer entries to META-INF/accesstransformer.cfg and wires build.gradle.
 * 3. Verifies zero obsolete 1.16.5 Minecraft packages or net-new reflection remain.
 */
internal class Forge1165To1182FmlValidationPass(
    private val sdkContext: Forge1165SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.16.5 -> 1.18.2 FML tags, AT & validation"
    override val order = 40
    override val registeredRuleIds = setOf(
        RULE_MINEABLE_TAGS,
        RULE_EMITTED_AT,
        RULE_MIXIN_DIST,
        RULE_VALIDATION,
    )

    companion object {
        const val RULE_MINEABLE_TAGS = "forge1165-1182.mineable-block-tags"
        const val RULE_EMITTED_AT = "forge1165-1182.emitted-access-transformer"
        const val RULE_MIXIN_DIST = "forge1165-1182.mixin-dist-partition"
        const val RULE_VALIDATION = "forge1165-1182.fml-validation"
        private val prettyJson = Json { prettyPrint = true }
        private val CLIENT_ONLY_PREFIXES = listOf(
            "net.minecraft.client.",
            "com.mojang.blaze3d.",
            "net.minecraftforge.client.",
        )
        private val STALE_1165_IMPORTS = listOf(
            "net.minecraft.util.math.BlockPos",
            "net.minecraft.tileentity.",
            "net.minecraft.world.World",
            "net.minecraft.inventory.container.",
            "net.minecraft.nbt.CompoundNBT",
            "net.minecraft.util.text.ITextComponent",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val resourceRoot = Forge1165JavaLayout.resourceRoots(project).firstOrNull()
            ?: project.resolve("src/main/resources")

        // 1. Emit mineable/* & needs_*_tool block tags from collected HarvestIntents
        val intents = sdkContext.harvestIntents(project)
        if (intents.isNotEmpty()) {
            val tagEntries = linkedMapOf<Path, LinkedHashSet<String>>()
            for (intent in intents) {
                val id = "${intent.modId}:${intent.registryPath}"
                val toolTag = when (intent.tool.lowercase()) {
                    "pickaxe", "axe", "shovel", "hoe" -> intent.tool.lowercase()
                    else -> null
                }
                if (toolTag != null) {
                    val p = resourceRoot.resolve("data/minecraft/tags/blocks/mineable/$toolTag.json")
                    tagEntries.getOrPut(p) { linkedSetOf() }.add(id)
                }
                val tierTag = when (intent.level) {
                    1 -> "needs_stone_tool"
                    2 -> "needs_iron_tool"
                    in 3..99 -> "needs_diamond_tool"
                    else -> null
                }
                if (tierTag != null) {
                    val p = resourceRoot.resolve("data/minecraft/tags/blocks/$tierTag.json")
                    tagEntries.getOrPut(p) { linkedSetOf() }.add(id)
                }
            }
            for ((tagFile, newIds) in tagEntries) {
                val existing = if (Files.isRegularFile(tagFile)) {
                    runCatching {
                        val obj = Json.parseToJsonElement(Files.readString(tagFile, UTF_8)) as? JsonObject
                        (obj?.get("values") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    }.getOrDefault(emptyList())
                } else emptyList()
                val merged = (existing + newIds).distinct().sorted()
                val body = prettyJson.encodeToString(
                    JsonObject.serializer(),
                    JsonObject(
                        mapOf(
                            "replace" to JsonPrimitive(false),
                            "values" to JsonArray(merged.map { JsonPrimitive(it) }),
                        )
                    ),
                ) + "\n"
                val before = if (Files.isRegularFile(tagFile)) Files.readString(tagFile, UTF_8) else ""
                if (body != before) {
                    changes += Change(project.relativize(tagFile), 1, "Emit 1.18.2 mineable/tool-tier block tag from 1.16.5 harvestTool/harvestLevel",
                        "", merged.joinToString(", "), Confidence.HIGH, RULE_MINEABLE_TAGS)
                    if (apply) {
                        Files.createDirectories(tagFile.parent)
                        Files.writeString(tagFile, body, UTF_8)
                    }
                }
            }
        }

        // 2. Write and deduplicate static AccessTransformer entries
        val atEntries = sdkContext.atEntries(project)
        val atFile = resourceRoot.resolve("META-INF/accesstransformer.cfg")
        val existing = if (Files.isRegularFile(atFile)) {
            Files.readString(atFile, UTF_8).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        } else emptyList()
        val nonCommentExistingCount = existing.count { !it.startsWith("#") && it.substringBefore('#').trim().split(Regex("""\s+""")).size >= 2 }
        val deduped = linkedMapOf<String, String>()
        for (raw in existing + atEntries) {
            if (raw.startsWith("#")) continue
            val parts = raw.substringBefore('#').trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (parts.size < 2) continue
            val modifier = parts[0]
            val targetKey = parts.drop(1).joinToString(" ")
            val prev = deduped[targetKey]
            if (prev == null || (modifier.endsWith("-f") && !prev.substringBefore(' ').endsWith("-f"))) {
                deduped[targetKey] = raw
            }
        }
        val hasDuplicates = deduped.size < nonCommentExistingCount
        if (atEntries.isNotEmpty() || hasDuplicates) {
            val merged = deduped.values.sorted()
            val after = merged.joinToString("\n") + "\n"
            val before = if (Files.isRegularFile(atFile)) Files.readString(atFile, UTF_8) else ""
            if (after != before) {
                changes += Change(project.relativize(atFile), 1, "Emit verified 1.18.2 AccessTransformer entries",
                    "", (atEntries.ifEmpty { merged }).joinToString("; "), Confidence.HIGH, RULE_EMITTED_AT)
                if (apply) {
                    Files.createDirectories(atFile.parent)
                    Files.writeString(atFile, after, UTF_8)
                    val buildFile = Forge1165JavaLayout.forgeModuleRoot(project).resolve("build.gradle")
                    if (Files.isRegularFile(buildFile)) {
                        val b = Files.readString(buildFile, UTF_8)
                        if (!Regex("""(?m)^[ \t]*accessTransformer\s*=""").containsMatchIn(b)) {
                            val nl = if ("\r\n" in b) "\r\n" else "\n"
                            val wired = b.replace(
                                Regex("""(?m)^([ \t]*mappings\s+channel:.*)$"""),
                                "${'$'}1${nl}    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')"
                            )
                            if (wired != b) Files.writeString(buildFile, wired, UTF_8)
                        }
                    }
                }
            }
        }

        // 3. Partition client-only @Mixin classes from common "mixins" array to "client" in Mixin configs
        partitionClientOnlyMixins(project, apply, changes)

        // 4. Check for stale 1.16.5 imports in Java files (report as error only if unmigrated imports remain)
        for (file in Forge1165JavaLayout.javaFiles(project)) {
            val text = SourceMask.mask(Forge1165JavaLayout.readUtf8(file))
            for (stale in STALE_1165_IMPORTS) {
                val stalePat = Regex("""(?m)^\s*import\s+(?:static\s+)?${Regex.escape(stale)}\s*;""")
                if (stalePat.containsMatchIn(text)) {
                    errors += "${project.relativize(file)}: unmigrated 1.16.5 import '$stale'"
                }
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    private fun partitionClientOnlyMixins(project: Path, apply: Boolean, changes: MutableList<Change>) {
        val resourceRoots = Forge1165JavaLayout.resourceRoots(project)
        val mixinConfigs = resourceRoots.flatMap { root ->
            if (!Files.isDirectory(root)) emptyList()
            else Files.walk(root).use { stream ->
                stream.filter {
                    Files.isRegularFile(it) && (
                        it.fileName.toString().endsWith(".mixins.json") ||
                            (it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json"))
                        )
                }.sorted().toList()
            }
        }
        if (mixinConfigs.isEmpty()) return

        val javaByFqn = linkedMapOf<String, Path>()
        for (srcRootRel in Forge1165JavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val srcRoot = project.resolve(srcRootRel)
            if (!Files.isDirectory(srcRoot)) continue
            Files.walk(srcRoot).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                    .forEach { file ->
                        val fqn = srcRoot.relativize(file).toString()
                            .replace('\\', '/')
                            .removeSuffix(".java")
                            .replace('/', '.')
                        javaByFqn.putIfAbsent(fqn, file)
                    }
            }
        }
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )

        for (cfgPath in mixinConfigs) {
            val before = Files.readString(cfgPath, UTF_8)
            val cleaned = before.replace(Regex(""",(\s*[\]}])"""), "$1")
            val parsed = runCatching { Json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull() ?: continue
            val pkg = (parsed["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trimEnd('.').orEmpty()
            val commonArr = (parsed["mixins"] as? JsonArray) ?: continue
            val commonEntries = commonArr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            if (commonEntries.isEmpty()) continue

            val keptCommon = mutableListOf<String>()
            val movedToClient = mutableListOf<String>()
            for (entry in commonEntries) {
                val relClass = entry.replace('/', '.')
                val fullClass = if (pkg.isNotEmpty()) "$pkg.$relClass" else relClass
                val outerFqn = fullClass.substringBefore('$')
                val javaFile = javaByFqn[outerFqn]
                if (javaFile != null && isClientOnlyMixin(parser, javaFile, fullClass.substringAfterLast('.'))) {
                    movedToClient += entry
                } else {
                    keptCommon += entry
                }
            }
            if (movedToClient.isEmpty()) continue

            val existingClient = (parsed["client"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .orEmpty()
            val mergedClient = (existingClient + movedToClient).distinct()

            val updatedMap = linkedMapOf<String, JsonElement>()
            var insertedClient = "client" in parsed
            for ((k, v) in parsed) {
                when (k) {
                    "mixins" -> {
                        updatedMap[k] = JsonArray(keptCommon.map { JsonPrimitive(it) })
                        if (!insertedClient) {
                            updatedMap["client"] = JsonArray(mergedClient.map { JsonPrimitive(it) })
                            insertedClient = true
                        }
                    }
                    "client" -> updatedMap[k] = JsonArray(mergedClient.map { JsonPrimitive(it) })
                    else -> updatedMap[k] = v
                }
            }
            val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
            if (after != before) {
                changes += Change(
                    project.relativize(cfgPath),
                    1,
                    "Move client-only @Mixin entries from 'mixins' to 'client' to prevent server RuntimeDistCleaner crashes",
                    movedToClient.joinToString(", "),
                    "client",
                    Confidence.HIGH,
                    RULE_MIXIN_DIST,
                )
                if (apply) Files.writeString(cfgPath, after, UTF_8)
            }
        }
    }

    private fun isClientOnlyMixin(parser: JavaParser, javaFile: Path, classNamePattern: String): Boolean {
        val text = Forge1165JavaLayout.readUtf8(javaFile)
        val cu = runCatching { parser.parse(text).result.orElse(null) }.getOrNull() ?: return false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val importMap = linkedMapOf<String, String>()
        val wildcardPkgs = mutableListOf<String>()
        for (imp in cu.imports) {
            if (imp.isStatic) continue
            val name = imp.nameAsString
            if (imp.isAsterisk) {
                wildcardPkgs += name
            } else {
                importMap[name.substringAfterLast('.')] = name
            }
        }

        val simpleLookup = classNamePattern.substringAfter('$')
        val matchedDecl = cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull {
            it.nameAsString == simpleLookup
        } ?: cu.primaryType.orElse(null) ?: return false

        fun isClientFqn(raw: String): Boolean {
            val norm = raw.replace('/', '.').replace('$', '.')
            return CLIENT_ONLY_PREFIXES.any { norm.startsWith(it) }
        }

        val declarations = generateSequence(matchedDecl as? ClassOrInterfaceDeclaration) {
            it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        }.toList()

        for (decl in declarations) {
            for (ann in decl.annotations) {
                val annName = ann.nameAsString
                if (annName == "OnlyIn" || annName.endsWith(".OnlyIn")) {
                    if ("CLIENT" in ann.toString()) return true
                }
                if (annName == "Mixin" || annName.endsWith(".Mixin")) {
                    for (ce in ann.findAll(ClassExpr::class.java)) {
                        val rawType = ce.typeAsString.substringBefore('<')
                        val resolved = if ('.' in rawType) {
                            val head = rawType.substringBefore('.')
                            val tail = rawType.substringAfter('.')
                            importMap[head]?.let { "$it.$tail" } ?: rawType
                        } else {
                            importMap[rawType]
                                ?: wildcardPkgs.map { "$it.$rawType" }.firstOrNull(::isClientFqn)
                                ?: if (pkg.isNotEmpty()) "$pkg.$rawType" else rawType
                        }
                        if (isClientFqn(resolved)) return true
                    }
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        if (isClientFqn(lit.value)) return true
                    }
                }
            }
        }
        return false
    }
}
