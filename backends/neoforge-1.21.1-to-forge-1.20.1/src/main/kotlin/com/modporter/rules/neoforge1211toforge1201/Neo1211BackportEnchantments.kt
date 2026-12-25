package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Lowers pure marker/metadata NeoForge 1.21.1 data-driven enchantments and
 * holder-based enchantment Java APIs to Forge 1.20.1 `DeferredRegister<Enchantment>`.
 *
 * Strictly refuses:
 * - Data-driven enchantment JSON with `effects`, `exclusive_set`, or any unsupported key
 * - 1.21-only vanilla enchantments (`DENSITY`, `BREACH`, `WIND_BURST`)
 * - Missing or ambiguous `@Mod` entry class when generating enchantment registration
 */
internal class Neo1211BackportEnchantments(
    private val symbols: Neo1211SourceClasspath
) : Pass {
    override val name = "Backport NeoForge 1.21.1 enchantments to Forge 1.20.1"
    override val order = 4
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private data class SpanEdit(val start: Int, val before: String, val after: String)

    private data class CostSpec(val base: Int, val perLevelAboveFirst: Int)
    private data class EnchantmentSpec(
        val namespace: String,
        val path: String,
        val sourceFile: Path,
        val supportedItems: List<String>,
        val primaryItems: List<String>?,
        val weight: Int,
        val maxLevel: Int,
        val minCost: CostSpec,
        val maxCost: CostSpec,
        val slots: List<String>,
        val nonTreasure: Boolean,
        val tradeable: Boolean,
        val onRandomLoot: Boolean,
        val inTable: Boolean
    ) {
        val fullId: String get() = "$namespace:$path"
    }

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(symbols.parserConfiguration())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        // 1. Discover and validate data-driven enchantment JSONs and minecraft enchantment tags.
        val resRoots = listOf(
            project.resolve("src/main/resources/data"),
            project.resolve("src/generated/resources/data")
        ).filter { it.isDirectory(NOFOLLOW_LINKS) }

        val mcTagFiles = mutableMapOf<String, Path>()
        val tagMembers = mutableMapOf<String, Set<String>>()
        for (root in resRoots) {
            val tagDir = root.resolve("minecraft/tags/enchantment")
            if (!tagDir.isDirectory(NOFOLLOW_LINKS)) continue
            for (tagName in listOf("in_enchanting_table", "non_treasure", "on_random_loot", "tradeable")) {
                val f = tagDir.resolve("$tagName.json")
                if (!f.isRegularFile(NOFOLLOW_LINKS)) continue
                mcTagFiles[tagName] = f
                val parsed = runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
                if (parsed == null) {
                    errors += "${project.relativize(f)}: Invalid JSON in enchantment tag"
                    continue
                }
                val vals = parsed["values"]?.jsonArray?.mapNotNull { el ->
                    when (el) {
                        is JsonPrimitive -> el.content.removePrefix("#")
                        is JsonObject -> el["id"]?.jsonPrimitive?.content
                        else -> null
                    }
                }?.toSet().orEmpty()
                tagMembers[tagName] = tagMembers[tagName].orEmpty() + vals
            }
        }

        val enchFiles = mutableListOf<Triple<String, String, Path>>()
        for (root in resRoots) {
            Files.list(root).use { nsStream ->
                nsStream.filter { it.isDirectory(NOFOLLOW_LINKS) }.sorted().forEach { nsDir ->
                    val ns = nsDir.fileName.toString()
                    val eDir = nsDir.resolve("enchantment")
                    if (!eDir.isDirectory(NOFOLLOW_LINKS)) return@forEach
                    Files.walk(eDir).use { fs ->
                        fs.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "json" }.sorted().forEach { f ->
                            val rel = eDir.relativize(f).joinToString("/") { it.toString() }.removeSuffix(".json")
                            enchFiles += Triple(ns, rel, f)
                        }
                    }
                }
            }
        }

        val specs = mutableListOf<EnchantmentSpec>()
        val allowedKeys = setOf(
            "description", "supported_items", "primary_items",
            "weight", "max_level", "min_cost", "max_cost", "anvil_cost", "slots"
        )
        for ((ns, path, file) in enchFiles) {
            val obj = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull()
            if (obj == null) {
                errors += "${project.relativize(file)}: Invalid JSON in data-driven enchantment"
                continue
            }
            val effects = obj["effects"]
            val hasEffects = effects != null && !(effects is JsonObject && effects.isEmpty())
            val hasExclusive = obj.containsKey("exclusive_set")
            val unknownKeys = obj.keys - allowedKeys
            if (hasEffects || hasExclusive || unknownKeys.isNotEmpty()) {
                val detail = buildList {
                    if (hasEffects) add("effects")
                    if (hasExclusive) add("exclusive_set")
                    if (unknownKeys.isNotEmpty()) add("unsupported keys ${unknownKeys.sorted()}")
                }.joinToString(", ")
                errors += "${project.relativize(file)}: Data-driven 1.21.1 enchantment $ns:$path uses unproven $detail with no lossless Forge 1.20.1 equivalent"
                continue
            }
            val supported = parseItemSet(obj["supported_items"])
            if (supported == null || supported.isEmpty()) {
                errors += "${project.relativize(file)}: Data-driven 1.21.1 enchantment $ns:$path has unsupported supported_items"
                continue
            }
            val primary = obj["primary_items"]?.let { el ->
                parseItemSet(el) ?: run {
                    errors += "${project.relativize(file)}: Data-driven 1.21.1 enchantment $ns:$path has unsupported primary_items"
                    return@let null
                }
            }
            val weight = obj["weight"]?.jsonPrimitive?.intOrNull
            val maxLevel = obj["max_level"]?.jsonPrimitive?.intOrNull
            val minCost = parseCost(obj["min_cost"])
            val maxCost = parseCost(obj["max_cost"])
            val slots = obj["slots"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content }
            if (weight == null || maxLevel == null || minCost == null || maxCost == null || slots.isNullOrEmpty()) {
                errors += "${project.relativize(file)}: Data-driven 1.21.1 enchantment $ns:$path is missing required numeric/slot fields"
                continue
            }
            val fullId = "$ns:$path"
            specs += EnchantmentSpec(
                namespace = ns,
                path = path,
                sourceFile = file,
                supportedItems = supported,
                primaryItems = primary,
                weight = weight,
                maxLevel = maxLevel,
                minCost = minCost,
                maxCost = maxCost,
                slots = slots,
                nonTreasure = fullId in tagMembers["non_treasure"].orEmpty() || mcTagFiles["non_treasure"] == null,
                tradeable = fullId in tagMembers["tradeable"].orEmpty(),
                onRandomLoot = fullId in tagMembers["on_random_loot"].orEmpty(),
                inTable = fullId in tagMembers["in_enchanting_table"].orEmpty()
            )
        }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors)

        // 2. Collect all Java source files.
        val javaFiles = mutableListOf<Path>()
        Files.walk(project).use { stream ->
            stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "java" }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val srcIdx = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (srcIdx == null || parts.take(srcIdx).any { it in excluded }) return@forEach
                javaFiles.add(file)
            }
        }

        // 3. Lower data-driven enchantments into a generated DeferredRegister<Enchantment> class wired in @Mod ctor.
        if (specs.isNotEmpty()) {
            val modMatches = mutableListOf<Triple<Path, CompilationUnit, ClassOrInterfaceDeclaration>>()
            for (f in javaFiles) {
                val text = f.readText()
                if ("@Mod" !in text) continue
                val p = parser.parse(text)
                if (!p.isSuccessful) continue
                val u = p.result.orElseThrow()
                for (t in u.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                    if (t.annotations.any { it.nameAsString == "Mod" || it.nameAsString == "net.neoforged.fml.common.Mod" }) {
                        modMatches += Triple(f, u, t)
                    }
                }
            }
            if (modMatches.size != 1) {
                return PassResult(
                    name, emptyList(),
                    errors = listOf("Expected exactly one @Mod entry class to register backported enchantments, found ${modMatches.size}")
                )
            }
            val (modFile, modUnit, modCls) = modMatches.single()
            val modPkg = modUnit.packageDeclaration.map { it.nameAsString }.orElse("")
            val modCtor = modCls.constructors.firstOrNull()
                ?: return PassResult(
                    name, emptyList(),
                    errors = listOf("${project.relativize(modFile)}: @Mod class has no constructor to register backported enchantments")
                )
            val modSource = modFile.readText()
            val starts = computeLineStarts(modSource)
            val busExpr = if (modCtor.parameters.isNotEmpty() &&
                (modCtor.getParameter(0).typeAsString == "IEventBus" || modCtor.getParameter(0).typeAsString == "net.neoforged.bus.api.IEventBus")
            ) {
                modCtor.getParameter(0).nameAsString
            } else {
                "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()"
            }
            val genFqn = if (modPkg.isNotEmpty()) "$modPkg.ModporterBackportEnchantments" else "ModporterBackportEnchantments"
            val genCode = generateEnchantmentsClass(modPkg, specs)
            val srcRoot = modFile.let { f ->
                val rel = project.relativize(f)
                val idx = rel.map { it.toString() }.indexOfFirst { it == "java" }
                project.resolve(rel.subpath(0, idx + 1))
            }
            val genFile = if (modPkg.isNotEmpty()) {
                srcRoot.resolve(modPkg.replace('.', '/')).resolve("ModporterBackportEnchantments.java")
            } else {
                srcRoot.resolve("ModporterBackportEnchantments.java")
            }
            val bp = modCtor.body.range.orElseThrow().begin
            val openIdx = starts[bp.line - 1] + bp.column
            val regStmt = "\n        $genFqn.register($busExpr);"
            val modAfter = modSource.substring(0, openIdx) + regStmt + modSource.substring(openIdx)

            if (apply) {
                Files.createDirectories(genFile.parent)
                genFile.writeText(genCode)
                modFile.writeText(modAfter)
                for (spec in specs) {
                    Files.deleteIfExists(spec.sourceFile)
                    var dir = spec.sourceFile.parent
                    while (dir != null && dir.fileName?.toString() == "enchantment" &&
                        Files.list(dir).use { it.findFirst().isEmpty }
                    ) {
                        Files.deleteIfExists(dir)
                        dir = dir.parent
                    }
                }
                for ((_, f) in mcTagFiles) {
                    Files.deleteIfExists(f)
                    val dir = f.parent
                    if (dir != null && Files.isDirectory(dir) && Files.list(dir).use { it.findFirst().isEmpty }) {
                        Files.deleteIfExists(dir)
                    }
                }
            }
            changes += Change(
                genFile, 1, "Generate Forge 1.20.1 DeferredRegister<Enchantment> from data-driven 1.21.1 enchantments",
                "", genCode, Confidence.HIGH, "backport-enchantment-data-1201"
            )
            changes += Change(
                modFile, bp.line, "Wire backported enchantment DeferredRegister into @Mod constructor",
                modSource, modAfter, Confidence.HIGH, "backport-enchantment-data-1201"
            )
        }

        // 4. Lower Java enchantment APIs across all source files.
        for (file in javaFiles) {
            val orig = file.readText()
            if ("Enchantment" !in orig && "supportsEnchantment" !in orig && "getEnchantmentLevel" !in orig && ".enchant(" !in orig) {
                continue
            }
            val res = runCatching { rewriteJavaFile(orig, parser) }
            if (res.isFailure) {
                errors += "${project.relativize(file)}: ${res.exceptionOrNull()?.message ?: "Failed to backport enchantment API"}"
                continue
            }
            val after = res.getOrThrow()
            if (after != orig) {
                if (apply) file.writeText(after)
                changes += Change(
                    file, 1, "Backport 1.21.1 Enchantment holder APIs to Forge 1.20.1",
                    orig, after, Confidence.HIGH, "backport-enchantment-api-1201"
                )
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun parseItemSet(el: kotlinx.serialization.json.JsonElement?): List<String>? {
        return when (el) {
            is JsonPrimitive -> listOf(el.content)
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.content }.takeIf { it.size == el.size }
            else -> null
        }
    }

    private fun parseCost(el: kotlinx.serialization.json.JsonElement?): CostSpec? {
        val o = el as? JsonObject ?: return null
        val base = o["base"]?.jsonPrimitive?.intOrNull ?: return null
        val per = o["per_level_above_first"]?.jsonPrimitive?.intOrNull ?: return null
        return CostSpec(base, per)
    }

    private fun generateEnchantmentsClass(pkg: String, specs: List<EnchantmentSpec>): String {
        val byNs = specs.groupBy { it.namespace }
        return buildString {
            if (pkg.isNotEmpty()) append("package $pkg;\n\n")
            append("import net.minecraft.core.registries.BuiltInRegistries;\n")
            append("import net.minecraft.resources.ResourceLocation;\n")
            append("import net.minecraft.tags.ItemTags;\n")
            append("import net.minecraft.world.entity.EquipmentSlot;\n")
            append("import net.minecraft.world.item.Item;\n")
            append("import net.minecraft.world.item.ItemStack;\n")
            append("import net.minecraft.world.item.enchantment.Enchantment;\n")
            append("import net.minecraft.world.item.enchantment.EnchantmentCategory;\n")
            append("import net.minecraftforge.eventbus.api.IEventBus;\n")
            append("import net.minecraftforge.registries.DeferredRegister;\n")
            append("import net.minecraftforge.registries.ForgeRegistries;\n")
            append("import net.minecraftforge.registries.RegistryObject;\n\n")
            append("public final class ModporterBackportEnchantments {\n")
            append("    private ModporterBackportEnchantments() {}\n\n")
            val regFields = mutableListOf<String>()
            for ((ns, list) in byNs) {
                val regField = "REG_" + ns.uppercase().replace(Regex("[^A-Z0-9_]"), "_")
                regFields += regField
                append("    public static final DeferredRegister<Enchantment> $regField = DeferredRegister.create(ForgeRegistries.ENCHANTMENTS, \"$ns\");\n")
                for (spec in list) {
                    val fieldName = (ns + "_" + spec.path).uppercase().replace(Regex("[^A-Z0-9_]"), "_")
                    val rarity = when {
                        spec.weight >= 10 -> "Enchantment.Rarity.COMMON"
                        spec.weight >= 5 -> "Enchantment.Rarity.UNCOMMON"
                        spec.weight >= 2 -> "Enchantment.Rarity.RARE"
                        else -> "Enchantment.Rarity.VERY_RARE"
                    }
                    val slotArray = expandSlots(spec.slots).joinToString(", ") { "EquipmentSlot.$it" }
                    val supportedPred = buildItemPredicate(spec.supportedItems)
                    val primaryPred = spec.primaryItems?.let { buildItemPredicate(it) }
                    val catId = "${spec.namespace}_${spec.path.replace('/', '_')}"
                    append("    public static final RegistryObject<Enchantment> $fieldName = $regField.register(\"${spec.path}\", () -> {\n")
                    append("        EnchantmentCategory category = EnchantmentCategory.create(\"$catId\", item -> $supportedPred);\n")
                    append("        return new Enchantment($rarity, category, new EquipmentSlot[]{ $slotArray }) {\n")
                    append("            @Override public int getMaxLevel() { return ${spec.maxLevel}; }\n")
                    append("            @Override public int getMinCost(int level) { return ${spec.minCost.base} + ${spec.minCost.perLevelAboveFirst} * (level - 1); }\n")
                    append("            @Override public int getMaxCost(int level) { return ${spec.maxCost.base} + ${spec.maxCost.perLevelAboveFirst} * (level - 1); }\n")
                    append("            @Override public boolean isTreasureOnly() { return ${!spec.nonTreasure}; }\n")
                    append("            @Override public boolean isTradeable() { return ${spec.tradeable}; }\n")
                    append("            @Override public boolean isDiscoverable() { return ${spec.onRandomLoot || spec.inTable}; }\n")
                    if (primaryPred != null) {
                        append("            @Override public boolean canApplyAtEnchantingTable(ItemStack stack) { Item item = stack.getItem(); return ($primaryPred) && super.canApplyAtEnchantingTable(stack); }\n")
                    } else {
                        append("            @Override public boolean canApplyAtEnchantingTable(ItemStack stack) { return super.canApplyAtEnchantingTable(stack); }\n")
                    }
                    append("        };\n")
                    append("    });\n")
                }
            }
            append("\n    public static void register(IEventBus modEventBus) {\n")
            for (rf in regFields) {
                append("        $rf.register(modEventBus);\n")
            }
            append("    }\n")
            append("}\n")
        }
    }

    private fun expandSlots(slots: List<String>): List<String> {
        val out = linkedSetOf<String>()
        for (s in slots) {
            when (s) {
                "any" -> out += listOf("MAINHAND", "OFFHAND", "HEAD", "CHEST", "LEGS", "FEET")
                "hand" -> out += listOf("MAINHAND", "OFFHAND")
                "armor" -> out += listOf("HEAD", "CHEST", "LEGS", "FEET")
                "mainhand" -> out += "MAINHAND"
                "offhand" -> out += "OFFHAND"
                "head" -> out += "HEAD"
                "chest" -> out += "CHEST"
                "legs" -> out += "LEGS"
                "feet" -> out += "FEET"
                else -> throw IllegalArgumentException("Unsupported enchantment slot: $s")
            }
        }
        return out.toList()
    }

    private fun buildItemPredicate(entries: List<String>): String =
        entries.joinToString(" || ") { raw ->
            if (raw.startsWith("#")) {
                val id = raw.removePrefix("#")
                val ns = id.substringBefore(':', "minecraft")
                val path = id.substringAfter(':')
                "BuiltInRegistries.ITEM.wrapAsHolder(item).is(ItemTags.create(new ResourceLocation(\"$ns\", \"$path\")))"
            } else {
                val ns = raw.substringBefore(':', "minecraft")
                val path = raw.substringAfter(':')
                "BuiltInRegistries.ITEM.getKey(item).equals(new ResourceLocation(\"$ns\", \"$path\"))"
            }
        }

    private fun rewriteJavaFile(source: String, parser: JavaParser): String {
        val afterPass1 = rewriteEnchantmentConstants(source, parser)
        return rewriteEnchantmentHolders(afterPass1, parser)
    }

    private fun rewriteEnchantmentConstants(source: String, parser: JavaParser): String {
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Unparseable Java source: ${parsed.problems.joinToString { it.message }}" }
        val unit = parsed.result.orElseThrow()
        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()
        fun overlaps(s: Int, e: Int): Boolean = edits.any { x -> s < x.start + x.before.length && x.start < e }
        fun addEdit(s: Int, e: Int, repl: String) {
            if (s < 0 || e > source.length || e < s || overlaps(s, e)) return
            edits += SpanEdit(s, source.substring(s, e), repl)
        }
        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (starts[r.begin.line - 1] + r.begin.column - 1) to (starts[r.end.line - 1] + r.end.column)
        }

        // Strict refusal of 1.21-only vanilla enchantments.
        val hasEnchantmentsImport = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.enchantment.Enchantments"
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val sc = fa.scope.toString()
            if (sc == "net.minecraft.world.item.enchantment.Enchantments" || (hasEnchantmentsImport && sc == "Enchantments")) {
                val constName = fa.nameAsString
                require(constName !in UNSUPPORTED_121_ENCHANTMENTS) {
                    "1.21-only enchantment Enchantments.$constName has no Forge 1.20.1 equivalent"
                }
            }
        }

        // Rewrite `Enchantments.<NEW>` inside `.getOrThrow(...)` and `.is(...)` to ResourceKey lookup via BuiltInRegistries.ENCHANTMENT.
        for (mc in unit.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString in setOf("getOrThrow", "is") && mc.arguments.size == 1) {
                val arg = mc.getArgument(0)
                if (arg is FieldAccessExpr) {
                    val sc = arg.scope.toString()
                    if (sc == "net.minecraft.world.item.enchantment.Enchantments" || (hasEnchantmentsImport && sc == "Enchantments")) {
                        val oldConst = ENCHANTMENT_FIELD_MAP[arg.nameAsString]
                            ?: throw IllegalArgumentException("Unverified vanilla enchantment Enchantments.${arg.nameAsString}")
                        val (as_, ae) = bounds(arg)
                        addEdit(
                            as_, ae,
                            "net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.getResourceKey(net.minecraft.world.item.enchantment.Enchantments.$oldConst).orElseThrow()"
                        )
                    }
                }
            }
        }
        if (edits.isEmpty()) return source
        val sb = StringBuilder(source)
        var guard = source.length
        for (e in edits.distinctBy { Triple(it.start, it.before, it.after) }.sortedByDescending { it.start }) {
            val end = e.start + e.before.length
            require(e.start >= 0 && end <= guard && source.startsWith(e.before, e.start)) {
                "Token drift or overlapping enchantment edit at offset ${e.start}"
            }
            sb.replace(e.start, end, e.after)
            guard = e.start
        }
        return sb.toString()
    }

    private fun rewriteEnchantmentHolders(source: String, parser: JavaParser): String {
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Unparseable Java source: ${parsed.problems.joinToString { it.message }}" }
        val unit = parsed.result.orElseThrow()
        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()
        fun overlaps(s: Int, e: Int): Boolean = edits.any { x -> s < x.start + x.before.length && x.start < e }
        fun addEdit(s: Int, e: Int, repl: String) {
            if (s < 0 || e > source.length || e < s || overlaps(s, e)) return
            edits += SpanEdit(s, source.substring(s, e), repl)
        }
        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (starts[r.begin.line - 1] + r.begin.column - 1) to (starts[r.end.line - 1] + r.end.column)
        }

        // Rewrite `@Override public boolean supportsEnchantment(ItemStack stack, Holder<Enchantment> enchantment)`
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.nameAsString == "supportsEnchantment" && m.parameters.size == 2 &&
                m.getParameter(0).typeAsString in setOf("ItemStack", "net.minecraft.world.item.ItemStack") &&
                m.getParameter(1).typeAsString.let { it == "Holder<Enchantment>" || it == "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment>" }
            ) {
                val p1 = m.getParameter(1)
                val p1Name = p1.nameAsString
                val (ns, ne) = bounds(m.name)
                addEdit(ns, ne, "canApplyAtEnchantingTable")
                val (ts, te) = bounds(p1)
                addEdit(ts, te, "net.minecraft.world.item.enchantment.Enchantment modporterEnchantment")
                val body = m.body.orElse(null)
                if (body != null) {
                    val bp = body.range.orElseThrow().begin
                    val openIdx = starts[bp.line - 1] + bp.column
                    addEdit(
                        openIdx, openIdx,
                        "\n        net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> $p1Name = net.minecraftforge.registries.ForgeRegistries.ENCHANTMENTS.getHolder(modporterEnchantment).orElseThrow();"
                    )
                }
            }
        }

        // Track Holder<Enchantment> locals/params per method/constructor to unwrap `.value()` safely.
        fun isEnchantmentLookup(expr: Expression?): Boolean {
            if (expr !is MethodCallExpr) return false
            if (expr.nameAsString in setOf("lookup", "lookupOrThrow") && expr.arguments.size == 1 &&
                expr.getArgument(0).toString().endsWith("Registries.ENCHANTMENT")
            ) return true
            return false
        }

        fun collectHolderVars(root: Node): Set<String> {
            val regVars = mutableSetOf<String>()
            for (v in root.findAll(VariableDeclarator::class.java)) {
                if (isEnchantmentLookup(v.initializer.orElse(null))) regVars += v.nameAsString
            }
            val holderVars = mutableSetOf<String>()
            if (root is MethodDeclaration) {
                for (p in root.parameters) {
                    val t = p.typeAsString
                    if (t == "Holder<Enchantment>" || t == "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment>") {
                        holderVars += p.nameAsString
                    }
                }
            }
            for (v in root.findAll(VariableDeclarator::class.java)) {
                val t = v.typeAsString
                if (t == "Holder<Enchantment>" || t == "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment>") {
                    holderVars += v.nameAsString
                    continue
                }
                val init = v.initializer.orElse(null)
                if (init is MethodCallExpr && init.nameAsString == "getOrThrow" && init.arguments.size == 1) {
                    val sc = init.scope.orElse(null)
                    if (sc is NameExpr && sc.nameAsString in regVars) {
                        holderVars += v.nameAsString
                    } else if (isEnchantmentLookup(sc)) {
                        holderVars += v.nameAsString
                    }
                }
            }
            return holderVars
        }

        fun isHolderExpr(expr: Expression, holderVars: Set<String>): Boolean {
            if (expr is NameExpr && expr.nameAsString in holderVars) return true
            if (expr is MethodCallExpr && expr.nameAsString == "getOrThrow" && expr.arguments.size == 1) {
                val sc = expr.scope.orElse(null)
                if (isEnchantmentLookup(sc)) return true
                if (sc is NameExpr && (sc.nameAsString.contains("enchantment", ignoreCase = true))) return true
                val argStr = expr.getArgument(0).toString()
                if (argStr.contains("ModEnchantments.") || argStr.contains("Enchantments.")) return true
            }
            return false
        }

        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val holderVars = collectHolderVars(method)
            for (mc in method.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "getEnchantmentLevel" && mc.arguments.size == 1) {
                    val arg = mc.getArgument(0)
                    if (isHolderExpr(arg, holderVars)) {
                        val (as_, ae) = bounds(arg)
                        addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                    }
                } else if (mc.nameAsString == "enchant" && mc.arguments.size == 2) {
                    val arg = mc.getArgument(0)
                    if (isHolderExpr(arg, holderVars)) {
                        val (as_, ae) = bounds(arg)
                        addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                    }
                } else if (mc.nameAsString == "supportsEnchantment" && mc.arguments.size == 2) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "canApplyAtEnchantingTable")
                    val arg = mc.getArgument(1)
                    if (isHolderExpr(arg, holderVars)) {
                        val (as_, ae) = bounds(arg)
                        addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                    }
                }
            }
            for (oc in method.findAll(ObjectCreationExpr::class.java)) {
                if ((oc.type.nameAsString == "EnchantmentInstance" || oc.type.nameWithScope == "net.minecraft.world.item.enchantment.EnchantmentInstance") &&
                    oc.arguments.size == 2
                ) {
                    val arg = oc.getArgument(0)
                    if (isHolderExpr(arg, holderVars)) {
                        val (as_, ae) = bounds(arg)
                        addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                    }
                }
            }
        }
        for (ctor in unit.findAll(ConstructorDeclaration::class.java)) {
            val holderVars = collectHolderVars(ctor)
            for (mc in ctor.findAll(MethodCallExpr::class.java)) {
                if ((mc.nameAsString == "getEnchantmentLevel" && mc.arguments.size == 1) ||
                    (mc.nameAsString == "enchant" && mc.arguments.size == 2)
                ) {
                    val arg = mc.getArgument(0)
                    if (isHolderExpr(arg, holderVars)) {
                        val (as_, ae) = bounds(arg)
                        addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                    }
                }
            }
        }

        // Also handle field/lambda-level `new EnchantmentInstance(enchantments.getOrThrow(...), lvl)` outside methods (e.g. static CreativeModeTab initializers).
        for (oc in unit.findAll(ObjectCreationExpr::class.java)) {
            if ((oc.type.nameAsString == "EnchantmentInstance" || oc.type.nameWithScope == "net.minecraft.world.item.enchantment.EnchantmentInstance") &&
                oc.arguments.size == 2
            ) {
                val arg = oc.getArgument(0)
                if (isHolderExpr(arg, emptySet())) {
                    val (as_, ae) = bounds(arg)
                    addEdit(as_, ae, "(${source.substring(as_, ae)}).value()")
                }
            }
        }

        if (edits.isEmpty()) return source
        val sb = StringBuilder(source)
        var guard = source.length
        for (e in edits.distinctBy { Triple(it.start, it.before, it.after) }.sortedByDescending { it.start }) {
            val end = e.start + e.before.length
            require(e.start >= 0 && end <= guard && source.startsWith(e.before, e.start)) {
                "Token drift or overlapping enchantment edit at offset ${e.start}"
            }
            sb.replace(e.start, end, e.after)
            guard = e.start
        }
        return sb.toString()
    }

    private fun computeLineStarts(text: String): List<Int> {
        val starts = mutableListOf(0)
        for (i in text.indices) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
        }
        return starts
    }

    companion object {
        private val UNSUPPORTED_121_ENCHANTMENTS = setOf("DENSITY", "BREACH", "WIND_BURST")
        private val ENCHANTMENT_FIELD_MAP = mapOf(
            "PROTECTION" to "ALL_DAMAGE_PROTECTION",
            "FIRE_PROTECTION" to "FIRE_PROTECTION",
            "FEATHER_FALLING" to "FALL_PROTECTION",
            "BLAST_PROTECTION" to "BLAST_PROTECTION",
            "PROJECTILE_PROTECTION" to "PROJECTILE_PROTECTION",
            "RESPIRATION" to "RESPIRATION",
            "AQUA_AFFINITY" to "AQUA_AFFINITY",
            "THORNS" to "THORNS",
            "DEPTH_STRIDER" to "DEPTH_STRIDER",
            "FROST_WALKER" to "FROST_WALKER",
            "BINDING_CURSE" to "BINDING_CURSE",
            "SOUL_SPEED" to "SOUL_SPEED",
            "SWIFT_SNEAK" to "SWIFT_SNEAK",
            "SHARPNESS" to "SHARPNESS",
            "SMITE" to "SMITE",
            "BANE_OF_ARTHROPODS" to "BANE_OF_ARTHROPODS",
            "KNOCKBACK" to "KNOCKBACK",
            "FIRE_ASPECT" to "FIRE_ASPECT",
            "LOOTING" to "MOB_LOOTING",
            "SWEEPING_EDGE" to "SWEEPING_EDGE",
            "EFFICIENCY" to "BLOCK_EFFICIENCY",
            "SILK_TOUCH" to "SILK_TOUCH",
            "UNBREAKING" to "UNBREAKING",
            "FORTUNE" to "BLOCK_FORTUNE",
            "POWER" to "POWER_ARROWS",
            "PUNCH" to "PUNCH_ARROWS",
            "FLAME" to "FLAMING_ARROWS",
            "INFINITY" to "INFINITY_ARROWS",
            "LUCK_OF_THE_SEA" to "FISHING_LUCK",
            "LURE" to "FISHING_SPEED",
            "LOYALTY" to "LOYALTY",
            "IMPALING" to "IMPALING",
            "RIPTIDE" to "RIPTIDE",
            "CHANNELING" to "CHANNELING",
            "MULTISHOT" to "MULTISHOT",
            "QUICK_CHARGE" to "QUICK_CHARGE",
            "PIERCING" to "PIERCING",
            "MENDING" to "MENDING",
            "VANISHING_CURSE" to "VANISHING_CURSE"
        )
    }
}
