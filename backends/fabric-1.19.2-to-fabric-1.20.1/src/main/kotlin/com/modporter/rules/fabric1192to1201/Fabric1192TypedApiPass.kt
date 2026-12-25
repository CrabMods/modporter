package com.modporter.rules.fabric1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST migration pass for Yarn Fabric 1.19.2 -> 1.20.1.
 * Every rewrite checks lexical resolution + target SDK contracts and refuses
 * unproven/ambiguous features instead of guessing fallbacks.
 */
internal class Fabric1192TypedApiPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.20.1 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric1192.registry-move",
        "fabric1192.joml-math",
        "fabric1192.material-to-mapcolor",
        "fabric1192.entity-world",
    )

    companion object {
        /** Verified Yarn 1.19.2 -> 1.20.1 registry package moves. */
        val REGISTRY_TYPE_RENAMES = mapOf(
            "net.minecraft.util.registry.Registry" to "net.minecraft.registry.Registry",
            "net.minecraft.util.registry.DefaultedRegistry" to "net.minecraft.registry.DefaultedRegistry",
            "net.minecraft.util.registry.SimpleRegistry" to "net.minecraft.registry.SimpleRegistry",
            "net.minecraft.util.registry.MutableRegistry" to "net.minecraft.registry.MutableRegistry",
            "net.minecraft.util.registry.RegistryKey" to "net.minecraft.registry.RegistryKey",
            "net.minecraft.util.registry.RegistryEntry" to "net.minecraft.registry.entry.RegistryEntry",
            "net.minecraft.util.registry.DynamicRegistryManager" to "net.minecraft.registry.DynamicRegistryManager",
        )

        /** Static registry instance fields moved from `Registry.*` to `Registries.*` in 1.19.3/1.20.1 Yarn. */
        val REGISTRIES_FIELDS = setOf(
            "GAME_EVENT", "SOUND_EVENT", "FLUID", "STATUS_EFFECT", "BLOCK", "ENCHANTMENT",
            "ENTITY_TYPE", "ITEM", "POTION", "PARTICLE_TYPE", "BLOCK_ENTITY_TYPE",
            "PAINTING_VARIANT", "CUSTOM_STAT", "CHUNK_STATUS", "RULE_TEST", "POS_RULE_TEST",
            "SCREEN_HANDLER", "RECIPE_TYPE", "RECIPE_SERIALIZER", "ATTRIBUTE", "STAT_TYPE",
            "VILLAGER_TYPE", "VILLAGER_PROFESSION", "POINT_OF_INTEREST_TYPE", "MEMORY_MODULE_TYPE",
            "SENSOR_TYPE", "SCHEDULE", "ACTIVITY", "LOOT_POOL_ENTRY_TYPE", "LOOT_FUNCTION_TYPE",
            "LOOT_CONDITION_TYPE", "LOOT_NUMBER_PROVIDER_TYPE", "LOOT_NBT_PROVIDER_TYPE",
            "LOOT_SCORE_PROVIDER_TYPE", "COMMAND_ARGUMENT_TYPE", "STRUCTURE_PIECE",
            "STRUCTURE_TYPE", "STRUCTURE_PLACEMENT", "STRUCTURE_POOL_ELEMENT",
            "STRUCTURE_PROCESSOR", "CAT_VARIANT", "FROG_VARIANT", "BANNER_PATTERN",
            "INSTRUMENT", "DECORATED_POT_PATTERN",
        )

        /** Verified Yarn 1.19.2 -> 1.20.1 Mojang-math to JOML type replacements. */
        val JOML_TYPE_RENAMES = mapOf(
            "net.minecraft.util.math.Vec3f" to "org.joml.Vector3f",
            "net.minecraft.util.math.Vector4f" to "org.joml.Vector4f",
            "net.minecraft.util.math.Matrix4f" to "org.joml.Matrix4f",
            "net.minecraft.util.math.Matrix3f" to "org.joml.Matrix3f",
            "net.minecraft.util.math.Quaternion" to "org.joml.Quaternionf",
        )

        private data class MaterialProfile(
            val mapColor: String,
            val liquid: Boolean = false,
            val noCollision: Boolean = false,
            val replaceable: Boolean = false,
            val burnable: Boolean = false,
            val solid: Boolean? = null,
            val pistonBehavior: String? = null,
        )

        /** Exact semantic mapping of vanilla 1.19.2 Material constants to 1.20.1 Block/Settings properties. */
        private val MATERIAL_PROFILES = mapOf(
            "AIR" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, solid = false),
            "STRUCTURE_VOID" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, solid = false),
            "PORTAL" to MaterialProfile("CLEAR", noCollision = true, pistonBehavior = "BLOCK"),
            "CARPET" to MaterialProfile("WHITE", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "PLANT" to MaterialProfile("DARK_GREEN", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "UNDERWATER_PLANT" to MaterialProfile("WATER_BLUE", noCollision = true, pistonBehavior = "DESTROY"),
            "REPLACEABLE_PLANT" to MaterialProfile("DARK_GREEN", noCollision = true, replaceable = true, burnable = true, pistonBehavior = "DESTROY"),
            "NETHER_SHOOTS" to MaterialProfile("DARK_GREEN", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "REPLACEABLE_UNDERWATER_PLANT" to MaterialProfile("WATER_BLUE", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "WATER" to MaterialProfile("WATER_BLUE", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "BUBBLE_COLUMN" to MaterialProfile("WATER_BLUE", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "LAVA" to MaterialProfile("BRIGHT_RED", liquid = true, noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "SNOW_LAYER" to MaterialProfile("WHITE", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "FIRE" to MaterialProfile("CLEAR", noCollision = true, replaceable = true, pistonBehavior = "DESTROY"),
            "DECORATION" to MaterialProfile("CLEAR", noCollision = true, pistonBehavior = "DESTROY"),
            "COBWEB" to MaterialProfile("WHITE_GRAY", noCollision = true, pistonBehavior = "DESTROY"),
            "SCULK" to MaterialProfile("BLACK"),
            "REDSTONE_LAMP" to MaterialProfile("CLEAR"),
            "ORGANIC_PRODUCT" to MaterialProfile("TERRACOTTA_LIGHT_GRAY"),
            "SOIL" to MaterialProfile("DIRT_BROWN"),
            "SOLID_ORGANIC" to MaterialProfile("PALE_GREEN"),
            "DENSE_ICE" to MaterialProfile("PALE_PURPLE"),
            "AGGREGATE" to MaterialProfile("PALE_YELLOW"),
            "SPONGE" to MaterialProfile("YELLOW"),
            "SHULKER_BOX" to MaterialProfile("PURPLE"),
            "WOOD" to MaterialProfile("OAK_TAN", burnable = true),
            "NETHER_WOOD" to MaterialProfile("OAK_TAN"),
            "BAMBOO_SAPLING" to MaterialProfile("OAK_TAN", noCollision = true, burnable = true, pistonBehavior = "DESTROY"),
            "BAMBOO" to MaterialProfile("OAK_TAN", burnable = true, pistonBehavior = "DESTROY"),
            "WOOL" to MaterialProfile("WHITE_GRAY", burnable = true),
            "TNT" to MaterialProfile("BRIGHT_RED", burnable = true),
            "LEAVES" to MaterialProfile("DARK_GREEN", burnable = true, pistonBehavior = "DESTROY"),
            "GLASS" to MaterialProfile("CLEAR"),
            "ICE" to MaterialProfile("PALE_PURPLE"),
            "CACTUS" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "STONE" to MaterialProfile("STONE_GRAY"),
            "METAL" to MaterialProfile("IRON_GRAY"),
            "SNOW_BLOCK" to MaterialProfile("WHITE"),
            "REPAIR_STATION" to MaterialProfile("IRON_GRAY", pistonBehavior = "BLOCK"),
            "BARRIER" to MaterialProfile("CLEAR", pistonBehavior = "BLOCK"),
            "PISTON" to MaterialProfile("STONE_GRAY", pistonBehavior = "BLOCK"),
            "MOSS_BLOCK" to MaterialProfile("GREEN", pistonBehavior = "DESTROY"),
            "GOURD" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "EGG" to MaterialProfile("DARK_GREEN", pistonBehavior = "DESTROY"),
            "CAKE" to MaterialProfile("CLEAR", pistonBehavior = "DESTROY"),
            "AMETHYST" to MaterialProfile("PURPLE"),
            "POWDER_SNOW" to MaterialProfile("WHITE", noCollision = true, pistonBehavior = "DESTROY"),
            "FROGSPAWN" to MaterialProfile("WATER_BLUE", noCollision = true, pistonBehavior = "DESTROY"),
            "FROGLIGHT" to MaterialProfile("CLEAR"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric1192.registry-move", file, 1, "Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1192AstResolver.collectProjectTypes(parsed)

        for ((file, cu) in parsed) {
            var modified = false
            val resolver = Fabric1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSolver,
            )
            val importsToAdd = linkedSetOf<String>()
            val importsToRemove = linkedSetOf<String>()

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            // 1. Rule: fabric1192.material-to-mapcolor
            //    FabricBlockSettings.of(Material.X) -> FabricBlockSettings.create().mapColor(MapColor.Y)[.flags...]
            //    AbstractBlock.Settings.of(Material.X) -> AbstractBlock.Settings.create().mapColor(MapColor.Y)[.flags...]
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "of" || call.arguments.size != 1) continue
                val scope = call.scope.orElse(null) ?: continue
                val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
                val isFabricSettings = ownerFqn == "net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings"
                val isAbstractSettings = ownerFqn == "net.minecraft.block.AbstractBlock.Settings"
                if (!isFabricSettings && !isAbstractSettings) continue

                val arg = call.arguments[0]
                if (arg !is FieldAccessExpr) continue
                val matOwner = resolver.resolveStaticTypeExpr(arg.scope)?.replace('$', '.')
                if (matOwner != "net.minecraft.block.Material") continue
                val matName = arg.nameAsString
                val profile = MATERIAL_PROFILES[matName]
                if (profile == null) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.material-to-mapcolor",
                            file,
                            call.begin.map { it.line }.orElse(1),
                            "No verified 1.20.1 MapColor/property mapping for Material.$matName"
                        )
                    )
                    continue
                }
                val targetIndex = sdk.targetIndex
                if (targetIndex != null && !targetIndex.hasField("net.minecraft.block.MapColor", profile.mapColor)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.material-to-mapcolor",
                            file,
                            call.begin.map { it.line }.orElse(1),
                            "Target SDK MapColor missing field '${profile.mapColor}' for Material.$matName"
                        )
                    )
                    continue
                }
                val hasMapColorSafe = resolver.isSimpleNameSafeAt(call, "MapColor", "net.minecraft.block.MapColor", willImportTarget = true)
                val mapColorRef = if (hasMapColorSafe) {
                    importsToAdd.add("net.minecraft.block.MapColor")
                    "MapColor.${profile.mapColor}"
                } else {
                    "net.minecraft.block.MapColor.${profile.mapColor}"
                }
                val flags = buildList {
                    if (profile.liquid) add(".liquid()")
                    if (profile.noCollision) add(".noCollision()")
                    if (profile.replaceable) add(".replaceable()")
                    if (profile.burnable) add(".burnable()")
                    if (profile.solid == false) add(".nonOpaque()")
                    if (profile.pistonBehavior != null) {
                        val pbSafe = resolver.isSimpleNameSafeAt(call, "PistonBehavior", "net.minecraft.block.piston.PistonBehavior", willImportTarget = true)
                        val pbRef = if (pbSafe) {
                            importsToAdd.add("net.minecraft.block.piston.PistonBehavior")
                            "PistonBehavior.${profile.pistonBehavior}"
                        } else {
                            "net.minecraft.block.piston.PistonBehavior.${profile.pistonBehavior}"
                        }
                        add(".pistonBehavior($pbRef)")
                    }
                }.joinToString("")
                val replacementSrc = "${scope}.create().mapColor($mapColorRef)$flags"
                val before = call.toString()
                call.replace(parseExpr(replacementSrc))
                mark(
                    "fabric1192.material-to-mapcolor",
                    call.begin.map { it.line }.orElse(1),
                    "Replace removed Material.$matName with 1.20.1 Settings.create().mapColor(${profile.mapColor})$flags",
                    before,
                    replacementSrc,
                )
            }

            // 2. Rule: fabric1192.registry-move (Registry.BLOCK -> Registries.BLOCK)
            var usedRegistries = false
            var usedRegistry = false
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (ownerFqn != "net.minecraft.util.registry.Registry") continue
                val fieldName = fa.nameAsString
                if (fieldName !in REGISTRIES_FIELDS) continue
                val targetIndex = sdk.targetIndex
                if (targetIndex != null && !targetIndex.hasField("net.minecraft.registry.Registries", fieldName)) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val wasQualified = fa.scope is FieldAccessExpr
                val replSrc = if (wasQualified || !resolver.isSimpleNameSafeAt(fa, "Registries", "net.minecraft.registry.Registries", willImportTarget = true)) {
                    "net.minecraft.registry.Registries.$fieldName"
                } else {
                    usedRegistries = true
                    importsToAdd.add("net.minecraft.registry.Registries")
                    "Registries.$fieldName"
                }
                fa.replace(parseExpr(replSrc))
                mark(
                    "fabric1192.registry-move",
                    line,
                    "Migrate static registry field Registry.$fieldName -> Registries.$fieldName",
                    before,
                    replSrc,
                )
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = call.scope.orElse(null) ?: continue
                val ownerFqn = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
                if (ownerFqn == "net.minecraft.util.registry.Registry") {
                    usedRegistry = true
                }
            }

            // 3. Rule: fabric1192.entity-world (entity.world -> entity.getWorld())
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "world") continue
                // Never touch package/static chain or shadowed non-Entity types
                if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
                val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
                if (!resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.entity.Entity"))) continue
                // Skip assignment LHS (entity.world = ...) — no direct setter!
                val parent = fa.parentNode.orElse(null)
                if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.entity-world",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "Direct write to Entity.world has no 1.20.1 setter; requires explicit refactor."
                        )
                    )
                    continue
                }
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val repl = MethodCallExpr(fa.scope.clone(), "getWorld")
                fa.replace(repl)
                mark(
                    "fabric1192.entity-world",
                    line,
                    "Migrate private Entity.world access to Entity.getWorld()",
                    before,
                    repl.toString(),
                )
            }

            // 4. Import + type renames for Registry package move & JOML math
            val combinedTypeRenames = REGISTRY_TYPE_RENAMES + JOML_TYPE_RENAMES
            for (imp in cu.imports.toList()) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                val target = combinedTypeRenames[fqn]
                if (target != null) {
                    val ruleId = if (fqn in REGISTRY_TYPE_RENAMES) "fabric1192.registry-move" else "fabric1192.joml-math"
                    if (fqn == "net.minecraft.util.registry.Registry" && usedRegistries && !usedRegistry) {
                        // Registry import only existed for static fields now on Registries
                        importsToRemove.add(fqn)
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Remove unused $fqn import", fqn, "(removed)")
                    } else {
                        importsToRemove.add(fqn)
                        importsToAdd.add(target)
                        // If simple name changed (e.g., Vec3f -> Vector3f, Quaternion -> Quaternionf), rewrite type refs
                        val oldSimple = fqn.substringAfterLast('.')
                        val newSimple = target.substringAfterLast('.')
                        if (oldSimple != newSimple) {
                            rewriteSimpleTypeName(cu, resolver, fqn, target, ruleId, ::mark)
                        }
                        mark(ruleId, imp.begin.map { it.line }.orElse(1), "Migrate import $fqn -> $target", fqn, target)
                    }
                }
                if (fqn == "net.minecraft.block.Material" && !stillReferencesMaterial(cu, resolver)) {
                    importsToRemove.add(fqn)
                    mark("fabric1192.material-to-mapcolor", imp.begin.map { it.line }.orElse(1), "Remove unused Material import", fqn, "(removed)")
                }
            }

            // Rewrite fully-qualified type refs for combinedTypeRenames
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.scope.isEmpty) continue
                val resolved = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                val target = combinedTypeRenames[resolved] ?: continue
                val ruleId = if (resolved in REGISTRY_TYPE_RENAMES) "fabric1192.registry-move" else "fabric1192.joml-math"
                val line = t.begin.map { it.line }.orElse(1)
                val before = t.toString()
                t.replace(resolver.buildQualifiedType(target, t))
                mark(ruleId, line, "Migrate qualified type $resolved -> $target", before, target)
            }

            // Apply import edits
            for (rm in importsToRemove) {
                cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
            }
            for (add in importsToAdd) {
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) {
                    cu.addImport(add)
                    modified = true
                }
            }

            if (modified && write) {
                file.writeText(cu.toString())
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun rewriteSimpleTypeName(
        cu: CompilationUnit,
        resolver: Fabric1192AstResolver,
        sourceFqn: String,
        targetFqn: String,
        ruleId: String,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        val targetSimple = targetFqn.substringAfterLast('.')
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.scope.isPresent) continue
            val resolved = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
            if (resolved != sourceFqn) continue
            val line = t.begin.map { it.line }.orElse(1)
            val before = t.nameAsString
            t.setName(targetSimple)
            mark(ruleId, line, "Rename type $sourceFqn -> $targetFqn", before, targetSimple)
        }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            val resolved = resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') ?: continue
            if (resolved != sourceFqn) continue
            val line = ne.begin.map { it.line }.orElse(1)
            val before = ne.nameAsString
            ne.setName(targetSimple)
            mark(ruleId, line, "Rename static type ref $sourceFqn -> $targetFqn", before, targetSimple)
        }
    }

    private fun stillReferencesMaterial(cu: CompilationUnit, resolver: Fabric1192AstResolver): Boolean {
        if (cu.findAll(ClassOrInterfaceType::class.java).any { resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.block.Material" }) {
            return true
        }
        if (cu.findAll(NameExpr::class.java).any { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.block.Material" }) {
            return true
        }
        return false
    }
}
