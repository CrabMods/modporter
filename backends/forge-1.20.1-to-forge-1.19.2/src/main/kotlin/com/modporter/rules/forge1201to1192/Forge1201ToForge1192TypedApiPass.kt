package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Orchestrates SDK-verified Java AST rewrites for Forge 1.20.1 -> Forge 1.19.2.
 * Each rewriter checks resolved ownership against the paired 1.20.1 / 1.19.2 SDKs,
 * preserves unrelated symbols, and records explicit refusals for unproved inputs.
 */
internal class Forge1201ToForge1192TypedApiPass(
    private val sdkContext: Forge1201BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.20.1 -> 1.19.2 typed SDK-verified API migration"
    override val order = 30
    override val registeredRuleIds = setOf(
        Forge1201TypeAndMemberRewriters.RULE_CLASS_RENAME,
        Forge1201TypeAndMemberRewriters.RULE_JOML_MATH,
        Forge1201TypeAndMemberRewriters.RULE_ITEM_DISPLAY_CONTEXT,
        Forge1201CommandFeedbackRewriter.RULE_CALL,
        Forge1201CommandFeedbackRewriter.RULE_BRIDGE,
        Forge1201LootAndRecipeRewriters.RULE_LOOT_OR,
        Forge1201LootAndRecipeRewriters.RULE_LOOT_PARAMS_BUILDER,
        Forge1201EntityWorldBlockRewriters.RULE_ENTITY_LEVEL,
        Forge1201EntityWorldBlockRewriters.RULE_ENTITY_GROUND,
        Forge1201EntityWorldBlockRewriters.RULE_BLOCKPOS_CONTAINING,
        Forge1201EntityWorldBlockRewriters.RULE_SOUND_FACTORY,
        Forge1201EntityWorldBlockRewriters.RULE_REGISTRY_OWNER,
        Forge1201EntityWorldBlockRewriters.RULE_PARTICLE_REGISTER,
        Forge1201EntityWorldBlockRewriters.RULE_BLOCK_PROPERTIES,
        Forge1201EntityWorldBlockRewriters.RULE_BLOCKSTATE_MATERIAL,
        Forge1201EntityWorldBlockRewriters.RULE_CREATIVE_TAB,
        Forge1201EntityWorldBlockRewriters.RULE_RECIPE_SIGNATURE,
        Forge1201GuiAndClientRewriters.RULE_GUI_GRAPHICS,
        Forge1201GuiAndClientRewriters.RULE_BUTTON_BUILDER,
        Forge1201GuiAndClientRewriters.RULE_EDITBOX_FOCUS,
        Forge1201BlockAndItemRewriters.RULE_ITEMSTACK_COPY,
        Forge1201BlockAndItemRewriters.RULE_ITEMSTACK_SAME,
        Forge1201BlockAndItemRewriters.RULE_TRANSLATION_FALLBACK,
        Forge1201BlockAndItemRewriters.RULE_ARMOR_TYPE,
        Forge1201BlockAndItemRewriters.RULE_MENU_TYPE,
        Forge1201BlockAndItemRewriters.RULE_CREATIVE_TAB_EVENT,
        Forge1201DatagenAndGameplayRewriters.RULE_PACK_OUTPUT,
        Forge1201DatagenAndGameplayRewriters.RULE_RECIPE_DATAGEN,
        Forge1201DatagenAndGameplayRewriters.RULE_LOOT_DATAGEN,
        Forge1201DatagenAndGameplayRewriters.RULE_SIMPLE_RECIPE_SERIALIZER,
        Forge1201DatagenAndGameplayRewriters.RULE_GAMETEST_ASSERT,
        Forge1201WorldAndGameTestRewriters.RULE_FIXED_BIOME_GENERATOR,
        Forge1201WorldAndGameTestRewriters.RULE_WORLDGEN_SCALARS,
        Forge1201WorldAndGameTestRewriters.RULE_DRAGON_FIGHT_READ,
        Forge1201WorldAndGameTestRewriters.RULE_GAMETEST_SURVIVAL_PLAYER,
        Forge1201WorldAndGameTestRewriters.RULE_SPAWN_CANCELLATION,
        Forge1201WorldAndGameTestRewriters.RULE_WORLD_CALL_BOUNDARY,
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.20.1 -> 1.19.2 requires --sdk-lock with named 1.20.1 and 1.19.2 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val sharedFiles = Forge1201BackportJavaLayout.sharedJavaRoots(project).flatMap { root ->
            Files.walk(root).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }.sorted().toList() }
        }
        val javaFiles = (Forge1201BackportJavaLayout.javaFiles(project, includeTests = false) + sharedFiles).distinct()
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val refusals = mutableListOf<RuleRefusal>()

        val solverSession = sdkContext.createSourceSolverSession(project)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1)
        if (solverSession != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(solverSession.solver))
        }
        val parser = JavaParser(parserCfg)

        // Pre-parse all project units once for cross-file shadow checks (e.g., CommandSourceStack subclass)
        val parsedUnits = linkedMapOf<Path, Pair<String, CompilationUnit>>()
        val allUnits = mutableListOf<CompilationUnit>()
        try {
            for (file in javaFiles) {
                val text = Forge1201BackportJavaLayout.readUtf8(file)
                val res = parser.parse(text)
                val cu = res.result.orElse(null)
                if (cu != null && res.isSuccessful) {
                    parsedUnits[file] = text to cu
                    allUnits += cu
                }
            }
            val commandShadow = Forge1201CommandFeedbackRewriter.hasCommandSourceStackOverride(allUnits)
            val projectTypeIndex = Forge1201NameResolution.ProjectTypeIndex.fromUnits(allUnits)
            val generatorSpecs = mutableListOf<Forge1201WorldAndGameTestRewriters.FixedBiomeGeneratorSpec>()
            val dirtyAcrossFiles = mutableSetOf<Path>()

            // Project-wide fixed-biome ChunkGenerator detection & rewriting before per-file loop
            for ((file, pair) in parsedUnits.entries.toList()) {
                val spec = Forge1201WorldAndGameTestRewriters.rewriteFixedBiomeGenerator(file, pair.second, refusals, changes, sdkContext, projectTypeIndex)
                if (spec != null) {
                    generatorSpecs += spec
                    dirtyAcrossFiles.add(file)
                }
            }
            for (spec in generatorSpecs) {
                for ((file, pair) in parsedUnits.entries.toList()) {
                    if (Forge1201WorldAndGameTestRewriters.rewriteFixedBiomeGeneratorCallers(file, pair.second, spec, changes, refusals)) {
                        dirtyAcrossFiles.add(file)
                    }
                }
            }

            val removedTabHandlers = mutableListOf<Forge1201BlockAndItemRewriters.RemovedTabHandler>()
            val replacedTabRegisters = mutableListOf<Forge1201BlockAndItemRewriters.ReplacedTabRegister>()
            val latestUnits = linkedMapOf<Path, Pair<String, CompilationUnit>>()

            for ((file, pair) in parsedUnits) {
                var dirty = file in dirtyAcrossFiles
                var currentSource = if (dirty) pair.second.toString() else pair.first
                var currentUnit = if (dirty) (parser.parse(currentSource).result.orElse(pair.second)) else pair.second

                // 1. Lazy command feedback (exact span edit to preserve comments/formatting)
                val cmdOut = Forge1201CommandFeedbackRewriter.rewrite(file, currentSource, currentUnit, commandShadow)
                changes += cmdOut.changes
                refusals += cmdOut.refusals
                if (cmdOut.updatedSource != null && cmdOut.updatedSource != currentSource) {
                    currentSource = cmdOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 2. Loot AnyOfCondition -> AlternativeLootItemCondition
                val lootOut = Forge1201LootAndRecipeRewriters.rewrite(file, currentSource, currentUnit, sdkContext, projectTypeIndex)
                changes += lootOut.changes
                refusals += lootOut.refusals
                if (lootOut.updatedSource != null && lootOut.updatedSource != currentSource) {
                    currentSource = lootOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 3. Block / Item / CreativeModeTab / Armor / Translation rewrites
                //    (MUST run before EntityWorldBlockRewriters so Registries.CREATIVE_MODE_TAB is lowered first!)
                val itemOut = Forge1201BlockAndItemRewriters.rewrite(file, currentUnit, sdkContext, projectTypeIndex)
                changes += itemOut.changes
                refusals += itemOut.refusals
                removedTabHandlers += itemOut.removedTabHandlers
                replacedTabRegisters += itemOut.replacedTabRegisters
                if (itemOut.updatedSource != null && itemOut.updatedSource != currentSource) {
                    currentSource = itemOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 4. Entity / World / BlockPos / SoundEvent / Registry / Particle APIs
                val apiOut = Forge1201EntityWorldBlockRewriters.rewrite(file, currentUnit, sdkContext, project, projectTypeIndex)
                changes += apiOut.changes
                refusals += apiOut.refusals
                if (apiOut.updatedSource != null && apiOut.updatedSource != currentSource) {
                    currentSource = apiOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 5. GUI / Button / Tooltip / EditBox rewrites
                val guiOut = Forge1201GuiAndClientRewriters.rewrite(file, currentUnit, sdkContext, projectTypeIndex)
                changes += guiOut.changes
                refusals += guiOut.refusals
                if (guiOut.updatedSource != null && guiOut.updatedSource != currentSource) {
                    currentSource = guiOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 6. Datagen / Recipe / SimpleRecipeSerializer / GameTest rewrites
                val dataOut = Forge1201DatagenAndGameplayRewriters.rewrite(file, currentUnit, sdkContext, projectTypeIndex)
                changes += dataOut.changes
                refusals += dataOut.refusals
                if (dataOut.updatedSource != null && dataOut.updatedSource != currentSource) {
                    currentSource = dataOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 6b. WorldGen scalars, dragon fight read, GameTest survival player, and honest 1.19.2 boundary refusals
                val worldOut = Forge1201WorldAndGameTestRewriters.rewrite(file, currentUnit, sdkContext, projectTypeIndex)
                changes += worldOut.changes
                refusals += worldOut.refusals
                if (worldOut.updatedSource != null && worldOut.updatedSource != currentSource) {
                    currentSource = worldOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                // 7. Guarded 1:1 class renames (MapColor, Renderable, IForgeTransformation, ItemDisplayContext, JOML)
                val typeOut = Forge1201TypeAndMemberRewriters.rewrite(file, currentUnit, sdkContext, projectTypeIndex)
                changes += typeOut.changes
                refusals += typeOut.refusals
                if (typeOut.updatedSource != null && typeOut.updatedSource != currentSource) {
                    currentSource = typeOut.updatedSource
                    dirty = true
                    val reparsed = parser.parse(currentSource).result.orElse(null)
                    if (reparsed != null) currentUnit = reparsed
                }

                latestUnits[file] = currentSource to currentUnit
                if (dirty) {
                    dirtyAcrossFiles.add(file)
                }
            }

            if (removedTabHandlers.isNotEmpty() || replacedTabRegisters.isNotEmpty()) {
                for ((file, pair) in latestUnits.entries.toList()) {
                    val cu = pair.second
                    val filePkg = cu.packageDeclaration.orElse(null)?.nameAsString
                    var fileChanged = false
                    for (call in cu.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).toList()) {
                        if (removedTabHandlers.isNotEmpty() && call.nameAsString == "addListener" && call.arguments.size == 1) {
                            val mref = call.getArgument(0) as? com.github.javaparser.ast.expr.MethodReferenceExpr ?: continue
                            val refScope = mref.scope.toString()
                            val matched = removedTabHandlers.any { h ->
                                if (h.methodName != mref.identifier) return@any false
                                if (refScope == h.ownerFqn) return@any true
                                if (refScope != h.ownerSimple) return@any false
                                val hasExplicitImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == h.ownerFqn }
                                val ownerPkg = h.ownerFqn.substringBeforeLast('.', "")
                                val samePkg = !filePkg.isNullOrBlank() && filePkg == ownerPkg
                                hasExplicitImport || samePkg
                            }
                            if (matched) {
                                val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
                                changes += Change(file, call.begin.map { it.line }.orElse(1),
                                    "Remove dangling addListener(${mref}) after lowering creative tab subscriber",
                                    call.toString(), "(removed)", com.modporter.core.pipeline.Confidence.HIGH,
                                    Forge1201BlockAndItemRewriters.RULE_CREATIVE_TAB_EVENT)
                                stmt.remove()
                                fileChanged = true
                            }
                        } else if (replacedTabRegisters.isNotEmpty() && call.nameAsString == "register" && call.arguments.size == 1) {
                            val fa = call.scope.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: continue
                            val ownerScope = fa.scope.toString()
                            val ownerMatches = replacedTabRegisters.any { r ->
                                if (r.fieldName != fa.nameAsString) return@any false
                                if (ownerScope == r.ownerFqn) return@any true
                                if (ownerScope != r.ownerSimple) return@any false
                                val hasExplicitImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == r.ownerFqn }
                                val ownerPkg = r.ownerFqn.substringBeforeLast('.', "")
                                val samePkg = !filePkg.isNullOrBlank() && filePkg == ownerPkg
                                hasExplicitImport || samePkg
                            }
                            if (!ownerMatches) continue
                            val beforeCall = call.toString()
                            call.setScope(fa.scope.clone())
                            call.setName("modporter\$registerTabs")
                            changes += Change(file, call.begin.map { it.line }.orElse(1),
                                "Rewrite ${fa}.register(bus) -> ${fa.scope}.modporter\$registerTabs(bus)",
                                beforeCall, call.toString(), com.modporter.core.pipeline.Confidence.HIGH,
                                Forge1201BlockAndItemRewriters.RULE_CREATIVE_TAB_EVENT)
                            fileChanged = true
                        }
                    }
                    if (fileChanged) {
                        latestUnits[file] = cu.toString() to cu
                        dirtyAcrossFiles.add(file)
                    }
                }
            }

            if (apply) {
                for (file in dirtyAcrossFiles) {
                    val updated = latestUnits[file]?.first ?: continue
                    Files.writeString(file, updated, UTF_8)
                }
            }
        } finally {
            solverSession?.close()
        }

        return PassResult(
            passName = name,
            changes = changes,
            errors = errors,
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
