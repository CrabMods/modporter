package com.modporter.rules.forge1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Type-aware JavaParser 17 AST migration pass for Forge 1.19.2 -> Forge 1.18.2.
 * Implements generic, lexical-scope-guarded rewrites for:
 * - Component.literal/translatable/empty/keybind/score/selector -> 1.18.2 *Component classes
 * - RandomSource -> java.util.Random (with explicit refusal for non-lossless methods/factories)
 * - Strictly 1-to-1 reversible class renames from routes/forge1192to1182/class-renames.tsv
 * - Explicit refusals for 1.19-only features (RegisterEvent, warden/allay/frog/sculk/mangrove,
 *   chat signing, and SDK-proven missing vanilla constants)
 */
internal class Forge1192ToForge1182TypedApiPass(
    private val sdkContext: Forge1192BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.18.2 typed Java AST migration"
    override val order = 30
    override val registeredRuleIds = ALL_RULE_IDS

    companion object {
        const val RULE_TEXT_COMPONENTS = "forge1192-1182.text-components"
        const val RULE_RANDOM_SOURCE = "forge1192-1182.random-source"
        const val RULE_CLASS_RENAMES = "forge1192-1182.class-renames"
        const val RULE_UNSUPPORTED_119_FEATURE = "forge1192-1182.unsupported-119-feature"

        val ALL_RULE_IDS = setOf(
            RULE_TEXT_COMPONENTS,
            RULE_RANDOM_SOURCE,
            RULE_CLASS_RENAMES,
            RULE_UNSUPPORTED_119_FEATURE,
        )

        private const val COMPONENT_FQN = "net.minecraft.network.chat.Component"
        private const val TEXT_COMPONENT_FQN = "net.minecraft.network.chat.TextComponent"
        private const val TRANSLATABLE_COMPONENT_FQN = "net.minecraft.network.chat.TranslatableComponent"
        private const val KEYBIND_COMPONENT_FQN = "net.minecraft.network.chat.KeybindComponent"
        private const val SCORE_COMPONENT_FQN = "net.minecraft.network.chat.ScoreComponent"
        private const val SELECTOR_COMPONENT_FQN = "net.minecraft.network.chat.SelectorComponent"
        private const val RANDOM_SOURCE_FQN = "net.minecraft.util.RandomSource"
        private const val JAVA_RANDOM_FQN = "java.util.Random"

        private val LOSSY_RANDOM_SOURCE_METHODS = setOf(
            "fork",
            "forkPositional",
            "consumeCount",
            "nextIntBetweenInclusive",
            "triangle",
            "createThreadSafe",
            "createNewThreadLocalInstance",
            "createInsecure",
        )

        private val UNSUPPORTED_119_EXACT_IMPORTS = mapOf(
            "net.minecraftforge.registries.RegisterEvent" to "RegisterEvent has no lossless 1.18.2 auto-lowering (use DeferredRegister or RegistryEvent)",
            "net.minecraft.network.chat.ChatType" to "1.19 ChatType chat-signing API has no 1.18.2 equivalent",
            "net.minecraft.network.chat.PlayerChatMessage" to "1.19 chat signing (PlayerChatMessage) has no 1.18.2 equivalent",
            "net.minecraft.network.chat.MessageSignature" to "1.19 chat signing (MessageSignature) has no 1.18.2 equivalent",
            "net.minecraft.network.chat.SignedMessageChain" to "1.19 chat signing (SignedMessageChain) has no 1.18.2 equivalent",
            "net.minecraft.network.chat.LastSeenMessages" to "1.19 chat signing (LastSeenMessages) has no 1.18.2 equivalent",
            "net.minecraft.world.level.block.SculkCatalystBlock" to "1.19 deep-dark sculk catalyst block has no 1.18.2 equivalent",
            "net.minecraft.world.level.block.SculkShriekerBlock" to "1.19 deep-dark sculk shrieker block has no 1.18.2 equivalent",
            "net.minecraft.world.level.block.MangrovePropaguleBlock" to "1.19 mangrove propagule block has no 1.18.2 equivalent",
            "net.minecraft.world.level.block.MudBlock" to "1.19 mud block has no 1.18.2 equivalent",
            "net.minecraft.world.item.InstrumentItem" to "1.19 goat horn InstrumentItem has no 1.18.2 equivalent",
            "net.minecraftforge.common.world.BiomeModifier" to "1.19 Forge BiomeModifier has no lossless 1.18.2 auto-lowering",
        )

        private val UNSUPPORTED_119_PREFIXES = listOf(
            "net.minecraft.world.entity.monster.warden." to "1.19 Warden entity",
            "net.minecraft.world.entity.animal.allay." to "1.19 Allay entity",
            "net.minecraft.world.entity.animal.frog." to "1.19 Frog/Tadpole entity",
            "net.minecraft.network.chat.contents." to "1.19 chat component contents API",
        )

        internal data class FileOutcome(
            val updatedSource: String?,
            val changes: List<Change>,
            val refusals: List<String>,
        )

        internal fun rewriteUnit(
            file: Path,
            cu: CompilationUnit,
            sdkContext: Forge1192BackportSdkContext,
        ): FileOutcome {
            val changes = mutableListOf<Change>()
            val refusals = mutableListOf<String>()
            val neededImports = linkedSetOf<String>()
            val removableImports = linkedSetOf<String>()
            val mappings = sdkContext.mappings

            val explicitImports = cu.imports
                .filter { !it.isStatic && !it.isAsterisk }
                .associateBy { it.name.identifier }
            val wildcardPackages = cu.imports
                .filter { !it.isStatic && it.isAsterisk }
                .map { it.nameAsString }
                .toSet()

            fun isTypeShadowed(node: Node, simpleName: String): Boolean {
                var cur: Node? = node.parentNode.orElse(null)
                while (cur != null) {
                    when (cur) {
                        is TypeDeclaration<*> -> {
                            if (cur.nameAsString == simpleName) return true
                            if (cur.members.any { it is TypeDeclaration<*> && it.nameAsString == simpleName }) return true
                            val tps = when (cur) {
                                is ClassOrInterfaceDeclaration -> cur.typeParameters
                                is RecordDeclaration -> cur.typeParameters
                                else -> emptyList()
                            }
                            if (tps.any { it.nameAsString == simpleName }) return true
                        }
                        is MethodDeclaration -> if (cur.typeParameters.any { it.nameAsString == simpleName }) return true
                    }
                    cur = cur.parentNode.orElse(null)
                }
                return false
            }

            fun hasTopLevelCollision(simpleName: String): Boolean =
                cu.types.any { it.nameAsString == simpleName } ||
                    cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == simpleName && !it.nameAsString.startsWith("net.minecraft.network.chat.") && it.nameAsString != JAVA_RANDOM_FQN }

            // 1. Explicit refusals for 1.19-only unsupported imports
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val exactReason = UNSUPPORTED_119_EXACT_IMPORTS[fqn]
                if (exactReason != null) {
                    refusals += "${file.fileName}:${imp.begin.map { it.line }.orElse(1)}: [$RULE_UNSUPPORTED_119_FEATURE] $fqn: $exactReason"
                    continue
                }
                val prefixHit = UNSUPPORTED_119_PREFIXES.firstOrNull { fqn.startsWith(it.first) }
                if (prefixHit != null) {
                    refusals += "${file.fileName}:${imp.begin.map { it.line }.orElse(1)}: [$RULE_UNSUPPORTED_119_FEATURE] $fqn: ${prefixHit.second} has no 1.18.2 equivalent"
                }
            }

            // 2. SDK-proven missing vanilla constant checks (Items / Blocks / Biomes / EntityType)
            val srcIdx = sdkContext.sourceIndex
            val dstIdx = sdkContext.targetIndex
            if (srcIdx != null && dstIdx != null) {
                val vanillaOwners = mapOf(
                    "net.minecraft.world.item.Items" to "Lnet/minecraft/world/item/Item;",
                    "net.minecraft.world.level.block.Blocks" to "Lnet/minecraft/world/level/block/Block;",
                    "net.minecraft.world.level.biome.Biomes" to "Lnet/minecraft/resources/ResourceKey;",
                    "net.minecraft.world.entity.EntityType" to "Lnet/minecraft/world/entity/EntityType;",
                )
                val missingBySimple = vanillaOwners.entries.associate { (owner, desc) ->
                    val s = srcIdx.vanillaFieldIds(owner, desc)
                    val d = dstIdx.vanillaFieldIds(owner, desc)
                    val missing = if (s.isNotEmpty() && d.isNotEmpty()) s - d else emptySet()
                    owner.substringAfterLast('.') to (owner to missing)
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val scopeName = fa.scope.toString()
                    val simple = scopeName.substringAfterLast('.')
                    val entry = missingBySimple[simple] ?: continue
                    val (ownerFqn, missingFields) = entry
                    if (missingFields.isEmpty()) continue
                    val owned = scopeName == ownerFqn || explicitImports[simple]?.nameAsString == ownerFqn
                    if (!owned) continue
                    val fldLower = fa.nameAsString.lowercase()
                    if (fldLower in missingFields) {
                        refusals += "${file.fileName}:${fa.begin.map { it.line }.orElse(1)}: [$RULE_UNSUPPORTED_119_FEATURE] $ownerFqn.${fa.nameAsString} is present in 1.19.2 SDK but absent in 1.18.2 SDK"
                    }
                }
            }

            // 3. Component.* static factory rewrites -> 1.18.2 *Component classes
            val hasComponentImport = explicitImports["Component"]?.nameAsString == COMPONENT_FQN ||
                "net.minecraft.network.chat" in wildcardPackages
            for (mref in cu.findAll(MethodReferenceExpr::class.java)) {
                val scopeStr = mref.scope.toString()
                val isComponentRef = scopeStr == COMPONENT_FQN || (scopeStr == "Component" && hasComponentImport)
                if (isComponentRef && mref.identifier in setOf("literal", "translatable", "empty", "keybind", "score", "selector")) {
                    refusals += "${file.fileName}:${mref.begin.map { it.line }.orElse(1)}: [$RULE_TEXT_COMPONENTS] Method reference $scopeStr::${mref.identifier} cannot be rewritten losslessly to a constructor reference without extra proof"
                }
            }

            val componentCalls = cu.findAll(MethodCallExpr::class.java).toList()
            for (call in componentCalls) {
                val scopeExpr = call.scope.orElse(null) ?: continue
                val scopeStr = scopeExpr.toString()
                val isFqn = scopeStr == COMPONENT_FQN
                val isSimple = scopeStr == "Component" && hasComponentImport
                if (!isFqn && !isSimple) continue
                if (isSimple && isTypeShadowed(call, "Component")) {
                    refusals += "${file.fileName}:${call.begin.map { it.line }.orElse(1)}: [$RULE_TEXT_COMPONENTS] Shadowed Component qualifier on Component.${call.nameAsString}(...); refusing unsafe rewrite"
                    continue
                }
                val line = call.begin.map { it.line }.orElse(1)
                val args = call.arguments
                when (call.nameAsString) {
                    "literal" -> if (args.size == 1) {
                        val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.literal(...) to new TextComponent(...)", "Component.literal", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "translatable" -> if (args.isNotEmpty()) {
                        val ref = targetTypeRef(TRANSLATABLE_COMPONENT_FQN, "TranslatableComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.translatable(...) to new TranslatableComponent(...)", "Component.translatable", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "empty" -> if (args.isEmpty()) {
                        val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                        val repl = FieldAccessExpr(NameExpr(ref), "EMPTY")
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.empty() to TextComponent.EMPTY", "Component.empty()", "$ref.EMPTY", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "keybind" -> if (args.size == 1) {
                        val ref = targetTypeRef(KEYBIND_COMPONENT_FQN, "KeybindComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.keybind(...) to new KeybindComponent(...)", "Component.keybind", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "score" -> if (args.size == 2) {
                        val ref = targetTypeRef(SCORE_COMPONENT_FQN, "ScoreComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.score(...) to new ScoreComponent(...)", "Component.score", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "selector" -> if (args.size == 2) {
                        val ref = targetTypeRef(SELECTOR_COMPONENT_FQN, "SelectorComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.selector(...) to new SelectorComponent(...)", "Component.selector", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                }
            }

            // 4. RandomSource -> java.util.Random (lossless subset; refuse non-lossless methods/factories)
            val hasRandomSourceImport = explicitImports["RandomSource"]?.nameAsString == RANDOM_SOURCE_FQN ||
                "net.minecraft.util" in wildcardPackages
            if (hasRandomSourceImport || cu.findAll(ClassOrInterfaceType::class.java).any { it.toString().substringBefore('<') == RANDOM_SOURCE_FQN }) {
                val shadowedTopLevel = cu.types.any { it.nameAsString == "RandomSource" }
                if (shadowedTopLevel) {
                    refusals += "${file.fileName}:1: [$RULE_RANDOM_SOURCE] Top-level declaration RandomSource clashes with import $RANDOM_SOURCE_FQN"
                } else {
                    val hasUserRandom = cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == "Random" && it.nameAsString != JAVA_RANDOM_FQN } ||
                        cu.types.any { it.nameAsString == "Random" }
                    val randomRef = if (hasUserRandom) JAVA_RANDOM_FQN else {
                        neededImports += JAVA_RANDOM_FQN
                        "Random"
                    }
                    // Refuse lossy RandomSource calls first
                    for (call in cu.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString in LOSSY_RANDOM_SOURCE_METHODS) {
                            val scopeStr = call.scope.orElse(null)?.toString()
                            val isStaticRs = scopeStr == "RandomSource" || scopeStr == RANDOM_SOURCE_FQN
                            val isResolvedRs = isStaticRs || runCatching {
                                call.scope.orElse(null)?.calculateResolvedType()?.describe() == RANDOM_SOURCE_FQN
                            }.getOrDefault(false)
                            if (isResolvedRs || (call.nameAsString in setOf("fork", "forkPositional", "consumeCount", "nextIntBetweenInclusive") && hasRandomSourceImport)) {
                                refusals += "${file.fileName}:${call.begin.map { it.line }.orElse(1)}: [$RULE_RANDOM_SOURCE] RandomSource.${call.nameAsString}(...) has no lossless java.util.Random equivalent"
                            }
                        }
                    }
                    // Rewrite RandomSource.create() / RandomSource.create(seed) -> new Random(...)
                    for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val scopeStr = call.scope.orElse(null)?.toString() ?: continue
                        val isRs = scopeStr == RANDOM_SOURCE_FQN || (scopeStr == "RandomSource" && hasRandomSourceImport)
                        if (!isRs || call.nameAsString != "create") continue
                        if (call.arguments.size > 1) {
                            refusals += "${file.fileName}:${call.begin.map { it.line }.orElse(1)}: [$RULE_RANDOM_SOURCE] RandomSource.create with ${call.arguments.size} arguments has no lossless java.util.Random equivalent"
                            continue
                        }
                        if (scopeStr == "RandomSource" && isTypeShadowed(call, "RandomSource")) {
                            refusals += "${file.fileName}:${call.begin.map { it.line }.orElse(1)}: [$RULE_RANDOM_SOURCE] Shadowed RandomSource qualifier"
                            continue
                        }
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, randomRef), NodeList(call.arguments.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Rewrite RandomSource.create(...) to new Random(...)",
                            "RandomSource.create", "new $randomRef", Confidence.HIGH, RULE_RANDOM_SOURCE,
                        )
                    }
                    // Rewrite type references RandomSource -> Random
                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val raw = if (t.scope.isPresent) "${t.scope.get()}.${t.nameAsString}" else t.nameAsString
                        if (raw == RANDOM_SOURCE_FQN) {
                            t.setScope(null)
                            t.setName(randomRef)
                            changes += Change(file, t.begin.map { it.line }.orElse(1), "Rewrite $RANDOM_SOURCE_FQN to $randomRef", raw, randomRef, Confidence.HIGH, RULE_RANDOM_SOURCE)
                        } else if (raw == "RandomSource" && hasRandomSourceImport) {
                            if (isTypeShadowed(t, "RandomSource")) {
                                refusals += "${file.fileName}:${t.begin.map { it.line }.orElse(1)}: [$RULE_RANDOM_SOURCE] Shadowed RandomSource type reference"
                                continue
                            }
                            t.setName(randomRef)
                            changes += Change(file, t.begin.map { it.line }.orElse(1), "Rewrite RandomSource to $randomRef", raw, randomRef, Confidence.HIGH, RULE_RANDOM_SOURCE)
                        }
                    }
                    if (refusals.none { RULE_RANDOM_SOURCE in it }) {
                        removableImports += RANDOM_SOURCE_FQN
                    }
                }
            }

            // 5. Strictly 1-to-1 reversible class renames from class-renames.tsv
            if (mappings.classRenames.isNotEmpty()) {
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val orig = imp.nameAsString
                    val mappedDollar = mappings.classRenames[orig] ?: continue
                    val mapped = mappedDollar.replace('$', '.')
                    val oldSimple = orig.substringAfterLast('.')
                    val newSimple = mapped.substringAfterLast('.')
                    if (cu.types.any { it.nameAsString == oldSimple }) {
                        refusals += "${file.fileName}:${imp.begin.map { it.line }.orElse(1)}: [$RULE_CLASS_RENAMES] Top-level declaration '$oldSimple' clashes with import $orig"
                        continue
                    }
                    if (oldSimple != newSimple) {
                        if (cu.types.any { it.nameAsString == newSimple }) {
                            refusals += "${file.fileName}:${imp.begin.map { it.line }.orElse(1)}: [$RULE_CLASS_RENAMES] Target simple name '$newSimple' clashes with top-level declaration"
                            continue
                        }
                        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                            if (t.scope.isEmpty && t.nameAsString == oldSimple && !isTypeShadowed(t, oldSimple)) {
                                t.setName(newSimple)
                            }
                        }
                        for (ne in cu.findAll(NameExpr::class.java)) {
                            if (ne.nameAsString == oldSimple && !isTypeShadowed(ne, oldSimple)) {
                                ne.setName(newSimple)
                            }
                        }
                    }
                    imp.setName(mapped)
                    changes += Change(
                        file, imp.begin.map { it.line }.orElse(1),
                        "Rename Forge 1.19.2 class $orig to 1.18.2 $mapped",
                        orig, mapped, Confidence.HIGH, RULE_CLASS_RENAMES,
                    )
                }
            }

            if (refusals.isNotEmpty()) {
                return FileOutcome(null, changes, refusals)
            }
            if (changes.isEmpty()) {
                return FileOutcome(null, emptyList(), emptyList())
            }

            for (fqn in removableImports) {
                cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
            }
            val existingImports = cu.imports.mapTo(linkedSetOf()) { it.nameAsString }
            for (fqn in neededImports) {
                if (fqn !in existingImports) {
                    cu.addImport(ImportDeclaration(fqn, false, false))
                }
            }
            return FileOutcome(cu.toString(), changes, emptyList())
        }

        private fun targetTypeRef(
            fqn: String,
            simple: String,
            hasCollision: (String) -> Boolean,
            neededImports: MutableSet<String>,
        ): String {
            return if (hasCollision(simple)) {
                fqn
            } else {
                neededImports += fqn
                simple
            }
        }
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                passName = name,
                changes = emptyList(),
                errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.18.2 SDKs"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val javaFiles = Forge1192BackportJavaLayout.javaFiles(project, includeTests = false)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val session = sdkContext.createSourceSolverSession(project) ?: return PassResult(
            passName = name,
            changes = emptyList(),
            errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.18.2 SDKs"),
            registeredRuleIds = registeredRuleIds,
        )
        return session.use { activeSession ->
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                    .setSymbolResolver(JavaSymbolSolver(activeSession.solver)),
            )
            val allChanges = mutableListOf<Change>()
            val allErrors = mutableListOf<String>()
            val accepted = mutableListOf<String>()
            for (file in javaFiles) {
                val raw = Forge1192BackportJavaLayout.readUtf8(file)
                val cu = runCatching { parser.parse(raw).result.orElse(null) }.getOrNull()
                if (cu == null) {
                    allErrors += "Failed to parse Java file: ${project.relativize(file)}"
                    continue
                }
                val outcome = rewriteUnit(file, cu, sdkContext)
                allChanges += outcome.changes
                allErrors += outcome.refusals
                if (apply && outcome.refusals.isEmpty() && outcome.updatedSource != null) {
                    Files.writeString(file, outcome.updatedSource, UTF_8)
                }
            }
            if (allErrors.isEmpty()) {
                accepted += RULE_UNSUPPORTED_119_FEATURE
            }
            PassResult(name, allChanges, allErrors, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
        }
    }
}
