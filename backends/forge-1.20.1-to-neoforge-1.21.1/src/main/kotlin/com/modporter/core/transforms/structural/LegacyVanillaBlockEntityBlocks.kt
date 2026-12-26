package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * MC 1.21.1 enforces `BlockEntity.validateBlockState()` inside `BlockEntity.<init>`.
 * Custom subclasses of vanilla `EntityBlock` classes (e.g. `BedBlock`, `CampfireBlock`,
 * `StandingSignBlock`, etc.) that inherit `newBlockEntity(...)` without overriding it
 * crash on placement or chunk broadcast unless added to the matching `BlockEntityType`
 * via NeoForge's `BlockEntityTypeAddBlocksEvent`.
 */
internal object LegacyVanillaBlockEntityBlocks {
    const val RULE_ID = "struct-vanilla-block-entity-add-blocks-121"
    private const val CLASS_NAME = "LegacyVanillaBlockEntityBlocks"

    private val VANILLA_BE_BASES: Map<String, String> = mapOf(
        "net.minecraft.world.level.block.BedBlock" to "BED",
        "net.minecraft.world.level.block.StandingSignBlock" to "SIGN",
        "net.minecraft.world.level.block.WallSignBlock" to "SIGN",
        "net.minecraft.world.level.block.CeilingHangingSignBlock" to "HANGING_SIGN",
        "net.minecraft.world.level.block.WallHangingSignBlock" to "HANGING_SIGN",
        "net.minecraft.world.level.block.CampfireBlock" to "CAMPFIRE",
        "net.minecraft.world.level.block.BarrelBlock" to "BARREL",
        "net.minecraft.world.level.block.BeehiveBlock" to "BEEHIVE",
        "net.minecraft.world.level.block.LecternBlock" to "LECTERN",
        "net.minecraft.world.level.block.SkullBlock" to "SKULL",
        "net.minecraft.world.level.block.WallSkullBlock" to "SKULL",
        "net.minecraft.world.level.block.BannerBlock" to "BANNER",
        "net.minecraft.world.level.block.WallBannerBlock" to "BANNER"
    )

    data class Result(val changes: List<Change>, val gates: List<String>)

    private data class ClassInfo(
        val fqn: String,
        val packageName: String,
        val parentRaw: String?,
        val imports: List<String>,
        val wildcardImports: List<String>,
        val isAbstract: Boolean,
        val isPublicTopLevel: Boolean,
        val declaresNewBlockEntity: Boolean,
        val file: Path
    )

    fun migrate(
        projectDir: Path,
        modId: String,
        compatPackageSupplier: () -> String,
        dryRun: Boolean
    ): Result {
        val srcDir = projectDir.resolve("src/main/java")
        if (!srcDir.isDirectory()) return Result(emptyList(), emptyList())

        val files = JavaSourceText.walkJavaSourceRoots(srcDir).use { paths ->
            paths.filter { it.extension == "java" }
                .filter { !it.invariantSeparatorsPathString.contains("/com/modporter/generated/") }
                .sorted()
                .toList()
        }
        if (files.isEmpty()) return Result(emptyList(), emptyList())

        val sources = files.associateWith { runCatching { it.readText() }.getOrDefault("") }
        if (sources.values.any { "BlockEntityTypeAddBlocksEvent" in JavaSourceText.maskCommentsAndLiterals(it) }) {
            return Result(emptyList(), emptyList())
        }

        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )
        val classesByFqn = linkedMapOf<String, ClassInfo>()
        for ((file, source) in sources) {
            if (!source.contains("extends")) continue
            val cu = parseUnit(parser, source) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val explicitImports = cu.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }
            val wildcardImports = cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }
            for (type in cu.types) {
                if (type !is ClassOrInterfaceDeclaration || type.isInterface) continue
                val fqn = if (pkg.isBlank()) type.nameAsString else "$pkg.${type.nameAsString}"
                val parentRaw = type.extendedTypes.firstOrNull()?.let { it.nameWithScope }
                val declaresNbe = type.methods.any { it.nameAsString == "newBlockEntity" && it.parameters.size == 2 }
                classesByFqn[fqn] = ClassInfo(
                    fqn = fqn,
                    packageName = pkg,
                    parentRaw = parentRaw,
                    imports = explicitImports,
                    wildcardImports = wildcardImports,
                    isAbstract = type.isAbstract,
                    isPublicTopLevel = type.isPublic,
                    declaresNewBlockEntity = declaresNbe,
                    file = file
                )
            }
        }
        if (classesByFqn.isEmpty()) return Result(emptyList(), emptyList())

        val bindings = linkedMapOf<String, String>()
        val gates = mutableListOf<String>()

        for ((fqn, info) in classesByFqn) {
            if (info.isAbstract || info.parentRaw == null) continue
            val resolved = resolveVanillaBase(info, classesByFqn) ?: continue
            if (!info.isPublicTopLevel) {
                gates += "Non-public vanilla EntityBlock subclass $fqn cannot be bound via BlockEntityTypeAddBlocksEvent"
                continue
            }
            bindings[fqn] = resolved
        }

        if (gates.isNotEmpty() || bindings.isEmpty()) {
            return Result(emptyList(), gates)
        }

        val sortedBindings = bindings.toSortedMap()
        val compatPackage = compatPackageSupplier()
        val targetPath = srcDir.resolve(compatPackage.replace('.', '/')).resolve("$CLASS_NAME.java")
        val content = generateHelperSource(compatPackage, modId, sortedBindings)
        if (targetPath.exists()) {
            val existing = targetPath.readText()
            if (existing == content) return Result(emptyList(), emptyList())
            return Result(
                emptyList(),
                listOf("Refusing to overwrite unrelated existing file ${projectDir.relativize(targetPath)}")
            )
        }
        if (!dryRun) {
            targetPath.parent.createDirectories()
            targetPath.writeText(content)
        }
        val description = "Bind ${sortedBindings.size} vanilla EntityBlock subclass(es) via BlockEntityTypeAddBlocksEvent"
        return Result(
            changes = listOf(
                Change(
                    file = targetPath,
                    line = 1,
                    description = description,
                    before = "",
                    after = content,
                    confidence = Confidence.HIGH,
                    ruleId = RULE_ID
                )
            ),
            gates = emptyList()
        )
    }

    private fun parseUnit(parser: JavaParser, source: String): CompilationUnit? =
        runCatching { parser.parse(source).result.orElse(null) }.getOrNull()

    private fun resolveVanillaBase(start: ClassInfo, classesByFqn: Map<String, ClassInfo>): String? {
        val visited = mutableSetOf<String>()
        var current: ClassInfo = start
        while (true) {
            if (!visited.add(current.fqn)) return null
            if (current.declaresNewBlockEntity) return null
            val raw = current.parentRaw ?: return null
            val parentFqn = resolveParentFqn(raw, current, classesByFqn) ?: return null
            VANILLA_BE_BASES[parentFqn]?.let { return it }
            current = classesByFqn[parentFqn] ?: return null
        }
    }

    private fun resolveParentFqn(
        raw: String,
        owner: ClassInfo,
        classesByFqn: Map<String, ClassInfo>
    ): String? {
        val cleaned = raw.substringBefore('<').trim()
        if (cleaned.isEmpty()) return null
        if (cleaned in VANILLA_BE_BASES || cleaned in classesByFqn) return cleaned

        val simple = cleaned.substringAfterLast('.')
        val explicitMatches = owner.imports.filter {
            it == cleaned || ('.' !in cleaned && it.substringAfterLast('.') == simple)
        }.distinct()
        if (explicitMatches.size == 1) {
            val candidate = explicitMatches.single()
            if (candidate in VANILLA_BE_BASES || candidate in classesByFqn) return candidate
        }
        if (explicitMatches.size > 1) return null

        if ('.' !in cleaned) {
            val samePkg = if (owner.packageName.isBlank()) cleaned else "${owner.packageName}.$cleaned"
            if (samePkg in classesByFqn || samePkg in VANILLA_BE_BASES) return samePkg

            val wildcardCandidates = owner.wildcardImports.map { "$it.$cleaned" }
                .filter { it in VANILLA_BE_BASES || it in classesByFqn }
                .distinct()
            if (wildcardCandidates.size == 1) return wildcardCandidates.single()
        }
        return null
    }

    private fun generateHelperSource(
        compatPackage: String,
        modId: String,
        bindings: Map<String, String>
    ): String {
        val checks = bindings.entries.joinToString("\n") { (fqn, field) ->
            """            if (block instanceof $fqn) {
                event.modify(BlockEntityType.$field, block);
            }"""
        }
        return """package $compatPackage;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.BlockEntityTypeAddBlocksEvent;

/** Registers legacy subclasses of vanilla EntityBlock types with NeoForge's BlockEntityType validation. */
@EventBusSubscriber(modid = "$modId", bus = EventBusSubscriber.Bus.MOD)
public final class $CLASS_NAME {
    private $CLASS_NAME() {
    }

    @SubscribeEvent
    public static void register(BlockEntityTypeAddBlocksEvent event) {
        for (Block block : BuiltInRegistries.BLOCK) {
$checks
        }
    }
}
"""
    }
}
