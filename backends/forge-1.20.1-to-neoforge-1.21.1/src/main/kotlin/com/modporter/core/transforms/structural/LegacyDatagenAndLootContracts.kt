package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleModLayout
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Source-shape datagen, serializer, and loot-context parameter-set migrations for 1.20.1 -> 1.21.1:
 * 1. BlockLootSubProvider static silk-touch/shears field @Accessor -> instance @Invoker on BlockLootSubProvider subclasses.
 * 2. GatherDataEvent DatapackBuiltinEntriesProvider lookupProvider chaining when subsequent providers consume it.
 * 3. Recipe#getSerializer() mismatch repair when a Recipe subclass's own registered RecipeSerializer differs from a copied return.
 * 4. Namespaced LootContextParamSets IDs via a ResourceLocation#withDefaultNamespace @WrapOperation mixin.
 */
internal object LegacyDatagenAndLootContracts {
    private const val RULE_BLOCK_LOOT_INVOKER = "struct-block-loot-silk-touch-invoker"
    private const val RULE_LOOKUP_CHAIN = "struct-datapack-builtin-lookup-chain"
    private const val RULE_RECIPE_SERIALIZER = "struct-recipe-serializer-return-type"
    private const val RULE_LOOT_CONTEXT_MIXIN = "struct-namespaced-loot-context-param-sets"
    private const val MIXIN_NAME = "ModPorterLegacyLootContextsMixin"

    private val SILK_TOUCH_FIELD_METHODS = mapOf(
        "HAS_SILK_TOUCH" to "hasSilkTouch",
        "HAS_SHEARS_OR_SILK_TOUCH" to "hasShearsOrSilkTouch"
    )

    private data class EditedFile(val original: String, val updated: String, val ruleId: String, val description: String)

    private data class RegisteredSerializer(
        val ownerFqn: String,
        val ownerSimple: String,
        val fieldName: String,
        val recipeFqn: String
    )

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): List<Change> {
        val moduleDir = GradleModLayout.modModule(projectDir)
        val javaRoot = moduleDir.resolve("src/main/java")
        if (!javaRoot.isDirectory()) return emptyList()
        val generatedRoot = javaRoot.resolve("com/modporter/generated").toAbsolutePath().normalize()
        val javaFiles = Files.walk(javaRoot).use { tree ->
            tree.filter { it.isRegularFile() && it.extension == "java" && !it.toAbsolutePath().normalize().startsWith(generatedRoot) }
                .sorted()
                .toList()
        }
        if (javaFiles.isEmpty()) return emptyList()

        val workspace = WorkingUnits(pass, javaRoot, javaFiles)
        migrateBlockLootStaticAccessors(workspace)
        migrateDatapackBuiltinLookupChain(workspace)
        migrateStateModelPropertyReads(workspace)
        migrateRecipeSerializerReturnTypes(workspace)
        migrateNamespacedLootContextParamSets(workspace, moduleDir.resolve("src/main/resources"))

        val committed = workspace.edits()
        if (!dryRun) {
            committed.forEach { (file, edit) ->
                file.parent.createDirectories()
                file.writeText(edit.updated)
            }
        }
        return committed.map { (file, edit) ->
            Change(file, 1, edit.description, edit.original.take(120), edit.updated.take(120), Confidence.HIGH, edit.ruleId)
        }
    }

    private class WorkingUnits(
        private val pass: StructuralRefactorPass,
        val javaRoot: Path,
        val javaFiles: List<Path>
    ) {
        private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        private val originals = linkedMapOf<Path, String>()
        private val current = linkedMapOf<Path, String>()
        private val created = linkedSetOf<Path>()
        private val ruleIds = linkedMapOf<Path, String>()
        private val descriptions = linkedMapOf<Path, String>()
        private val lineStarts = mutableMapOf<String, IntArray>()

        val parents: Map<String, String> by lazy {
            pass.projectParents.ifEmpty { ProjectValueFacts.collect(pass, javaFiles).parents }
        }

        fun text(file: Path): String = current[file] ?: file.readText().also {
            originals[file] = it
            current[file] = it
        }

        fun parse(file: Path): CompilationUnit? = parser.parse(text(file)).result.orElse(null)

        fun write(file: Path, updated: String, ruleId: String, description: String) {
            if (!originals.containsKey(file)) {
                if (file.isRegularFile()) {
                    originals[file] = file.readText()
                } else {
                    originals[file] = ""
                    created.add(file)
                }
            }
            current[file] = updated
            ruleIds.putIfAbsent(file, ruleId)
            descriptions.putIfAbsent(file, description)
        }

        fun offset(source: String, line: Int, column: Int): Int {
            val starts = lineStarts.getOrPut(source) {
                buildList {
                    add(0)
                    source.forEachIndexed { idx, ch -> if (ch == '\n') add(idx + 1) }
                }.toIntArray()
            }
            return starts[line - 1] + column - 1
        }

        fun range(source: String, node: com.github.javaparser.ast.Node): IntRange? {
            val r = node.range.orElse(null) ?: return null
            val start = offset(source, r.begin.line, r.begin.column)
            val end = offset(source, r.end.line, r.end.column)
            return if (start in 0..end && end < source.length) start..end else null
        }

        fun applyReplacements(file: Path, replacements: List<Pair<IntRange, String>>, ruleId: String, description: String) {
            if (replacements.isEmpty()) return
            val source = text(file)
            val sorted = replacements.sortedByDescending { it.first.first }
            for (i in 0 until sorted.size - 1) {
                if (sorted[i].first.first <= sorted[i + 1].first.last) return
            }
            val builder = StringBuilder(source)
            for ((range, rep) in sorted) {
                builder.replace(range.first, range.last + 1, rep)
            }
            val updated = builder.toString()
            if (updated != source) write(file, updated, ruleId, description)
        }

        fun edits(): Map<Path, EditedFile> = current.mapNotNull { (file, text) ->
            val orig = originals.getValue(file)
            if (text == orig && file !in created) null
            else file to EditedFile(orig, text, ruleIds.getValue(file), descriptions.getValue(file))
        }.toMap()
    }

    // --- 1. BlockLootSubProvider @Accessor(HAS_SILK_TOUCH / HAS_SHEARS_OR_SILK_TOUCH) -> instance @Invoker ---

    private fun migrateBlockLootStaticAccessors(ws: WorkingUnits) {
        data class AccessorMethodCandidate(
            val file: Path,
            val fqn: String,
            val simpleName: String,
            val methodName: String,
            val invokerName: String
        )

        val candidates = mutableListOf<AccessorMethodCandidate>()
        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if ("Accessor" !in src || "BlockLootSubProvider" !in src) continue
            val cu = ws.parse(file) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val hasBlockLootImport = cu.imports.any { !it.isAsterisk && it.nameAsString == "net.minecraft.data.loot.BlockLootSubProvider" }
            val hasWildcardLootImport = cu.imports.any { it.isAsterisk && it.nameAsString == "net.minecraft.data.loot" }
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!decl.isInterface) continue
                val mixinTargets = extractMixinTargets(decl, cu)
                val targetsBlockLoot = mixinTargets.any { target ->
                    target == "net.minecraft.data.loot.BlockLootSubProvider" ||
                        (target == "BlockLootSubProvider" && (hasBlockLootImport || hasWildcardLootImport))
                }
                if (!targetsBlockLoot) continue
                val simpleName = decl.nameAsString
                val fqn = if (pkg.isBlank()) simpleName else "$pkg.$simpleName"
                for (method in decl.methods) {
                    if (!method.isStatic || method.parameters.isNotEmpty()) continue
                    val field = accessorFieldValue(method) ?: continue
                    val invoker = SILK_TOUCH_FIELD_METHODS[field] ?: continue
                    val retName = method.typeAsString.substringAfterLast('.').removeSuffix(" ")
                    if (retName !in setOf("Builder", "LootItemCondition.Builder")) continue
                    candidates += AccessorMethodCandidate(file, fqn, simpleName, method.nameAsString, invoker)
                }
            }
        }
        if (candidates.isEmpty()) return

        fun isBlockLootSubclass(classFqn: String?): Boolean {
            var current = classFqn
            val seen = mutableSetOf<String>()
            while (current != null && seen.add(current)) {
                if (current == "net.minecraft.data.loot.BlockLootSubProvider" ||
                    current.substringAfterLast('.').endsWith("BlockLootSubProvider")
                ) return true
                current = ws.parents[current]
            }
            return false
        }

        for (candidate in candidates) {
            val allCallFiles = ws.javaFiles.filter { ws.text(it).contains(candidate.methodName) }
            if (allCallFiles.any { ws.text(it).contains("::${candidate.methodName}") }) continue
            val callReplacements = mutableMapOf<Path, MutableList<Pair<IntRange, String>>>()
            var allValid = true
            var foundCalls = 0
            for (file in allCallFiles) {
                if (file == candidate.file) continue
                val src = ws.text(file)
                val cu = ws.parse(file) ?: continue
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != candidate.methodName || call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null)
                    val scopeText = scope?.toString()
                    if (scopeText != candidate.simpleName && scopeText != candidate.fqn) {
                        continue
                    }
                    val enclosingCallable = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        ?: call.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                    val isStaticContext = (enclosingCallable as? MethodDeclaration)?.isStatic == true
                    val enclosingType = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val enclosingFqn = enclosingType?.fullyQualifiedName?.orElse(null)
                    if (isStaticContext || !isBlockLootSubclass(enclosingFqn)) {
                        allValid = false
                        break
                    }
                    val range = ws.range(src, call)
                    if (range == null) {
                        allValid = false
                        break
                    }
                    foundCalls++
                    callReplacements.getOrPut(file) { mutableListOf() } +=
                        range to "((${scopeText}) (Object) this).${candidate.methodName}()"
                }
                if (!allValid) break
            }
            if (!allValid || foundCalls == 0) continue

            val accessorSrc = ws.text(candidate.file)
            val accessorCu = ws.parse(candidate.file) ?: continue
            val accessorDecl = accessorCu.findAll(ClassOrInterfaceDeclaration::class.java)
                .firstOrNull { it.fullyQualifiedName.orElse(null) == candidate.fqn } ?: continue
            val accessorMethod = accessorDecl.methods.singleOrNull { it.nameAsString == candidate.methodName } ?: continue
            val methodRange = ws.range(accessorSrc, accessorMethod) ?: continue
            val retRange = ws.range(accessorSrc, accessorMethod.type) ?: continue
            val retText = accessorSrc.substring(retRange.first, retRange.last + 1)
            val lineStart = accessorSrc.lastIndexOf('\n', methodRange.first) + 1
            val indent = accessorSrc.substring(lineStart, methodRange.first).takeIf { it.all { ch -> ch == ' ' || ch == '\t' } } ?: "    "
            val newDecl = "@org.spongepowered.asm.mixin.gen.Invoker(\"${candidate.invokerName}\")\n$indent$retText ${candidate.methodName}();"

            ws.applyReplacements(
                candidate.file,
                listOf(methodRange to newDecl),
                RULE_BLOCK_LOOT_INVOKER,
                "Convert static BlockLootSubProvider field @Accessor(${candidate.invokerName}) to instance @Invoker"
            )
            callReplacements.forEach { (file, reps) ->
                ws.applyReplacements(
                    file,
                    reps,
                    RULE_BLOCK_LOOT_INVOKER,
                    "Call BlockLootSubProvider.${candidate.invokerName}() via provider instance"
                )
            }
        }
    }

    private fun extractMixinTargets(decl: ClassOrInterfaceDeclaration, cu: CompilationUnit): Set<String> {
        val mixinAnn = decl.annotations.firstOrNull {
            val n = it.nameAsString
            n == "Mixin" || n == "org.spongepowered.asm.mixin.Mixin"
        } ?: return emptySet()
        val exprs = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> listOf(mixinAnn.memberValue)
            is NormalAnnotationExpr -> mixinAnn.pairs.filter { it.nameAsString == "value" }.map { it.value }
            else -> emptyList()
        }
        val targets = linkedSetOf<String>()
        fun collect(expr: Expression) {
            when (expr) {
                is ClassExpr -> {
                    val raw = expr.typeAsString.substringBefore('<')
                    targets += raw
                    if ('.' !in raw) {
                        cu.imports.firstOrNull { !it.isAsterisk && it.name.identifier == raw }?.let {
                            targets += it.nameAsString
                        }
                    }
                }
                is ArrayInitializerExpr -> expr.values.forEach(::collect)
            }
        }
        exprs.forEach(::collect)
        return targets
    }

    private fun accessorFieldValue(method: MethodDeclaration): String? {
        val ann = method.annotations.firstOrNull {
            val n = it.nameAsString
            n == "Accessor" || n == "org.spongepowered.asm.mixin.gen.Accessor"
        } ?: return null
        val valueExpr = when (ann) {
            is SingleMemberAnnotationExpr -> ann.memberValue
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        }
        return (valueExpr as? StringLiteralExpr)?.value
    }

    // --- 2. GatherDataEvent DatapackBuiltinEntriesProvider lookupProvider chaining ---

    // 1.20.1 inStructure accepted a key. The 1.21.1 advancement generator dereferences
    // it, so the vanilla lookup from GatherDataEvent no longer suffices for mod structures.
    // Loot tables and recipes can resolve enchantment keys before the mod's
    // registry provider runs. Prove the forwarding constructors without changing
    // registration order or passing the future back into its own producer.
    private fun wireEarlyAdvancements(
        ws: WorkingUnits, cu: CompilationUnit, src: String, method: MethodDeclaration, block: BlockStmt,
        lookupVars: Set<String>, providers: Set<String>, edits: MutableList<Pair<IntRange, String>>
    ) {
        val event = method.parameters.singleOrNull { it.typeAsString.substringAfterLast('.') == "GatherDataEvent" } ?: return
        if (lookupVars.size != 1) return
        val lookup = lookupVars.single()
        val vars = block.statements.mapIndexedNotNull { index, statement ->
            val expr = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return@mapIndexedNotNull null
            expr.variables.singleOrNull()?.let { index to it }
        }
        val (lookupIndex, original) = vars.singleOrNull { it.second.nameAsString == lookup } ?: return
        if (original.initializer.orElse(null)?.toString() != "${event.nameAsString}.getLookupProvider()") return
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        fun resolve(type: String): String {
            if ('.' in type) return type
            return cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == type }?.nameAsString
                ?: if (pkg.isEmpty()) type else "$pkg.$type"
        }
        val (dataIndex, data) = vars.singleOrNull { (_, v) ->
            val ctor = v.initializer.orElse(null) as? ObjectCreationExpr ?: return@singleOrNull false
            resolve(ctor.type.nameWithScope) in providers && ctor.arguments.any { it is NameExpr && it.nameAsString == lookup }
        } ?: return
        if (lookupIndex >= dataIndex || block.findAll(AssignExpr::class.java).any {
                it.target.toString() in setOf(lookup, data.nameAsString)
            }) return
        val (readyIndex, ready) = vars.singleOrNull { (_, v) ->
            v.initializer.orElse(null)?.toString() == "${data.nameAsString}.getRegistryProvider()"
        } ?: return
        if (readyIndex != dataIndex + 1) return
        val registration = (block.statements.getOrNull(readyIndex + 1) as? ExpressionStmt)?.expression as? MethodCallExpr ?: return
        if (registration.nameAsString != "addProvider" || registration.arguments.size != 2 ||
            registration.getArgument(1).toString() != data.nameAsString) return
        val earlier = block.statements.subList(lookupIndex + 1, dataIndex)
        if (earlier.any { it !is ExpressionStmt }) return
        fun forwardsLookup(type: String, arity: Int): Boolean {
            var current = type
            val seen = mutableSetOf<String>()
            while (seen.add(current)) {
                val path = ws.javaRoot.resolve(current.replace('.', '/') + ".java")
                if (path !in ws.javaFiles) return false
                val owner = ws.parse(path)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
                val constructor = owner.constructors.singleOrNull() ?: return false
                if (constructor.parameters.size != arity || arity !in 2..3) return false
                val forward = constructor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    ?: return false
                if (forward.isThis) return false
                val parent = ws.parents[current] ?: return false
                val slot = if (parent == "net.minecraft.data.loot.LootTableProvider") 3 else 1
                if (forward.arguments.getOrNull(slot)?.toString() != constructor.getParameter(1).nameAsString) return false
                when (parent) {
                    "net.neoforged.neoforge.common.data.AdvancementProvider" -> return arity == 3
                    "net.minecraft.data.loot.LootTableProvider" -> return arity == 2 && forward.arguments.size == 4
                    "net.minecraft.data.recipes.RecipeProvider" -> return arity == 2 && forward.arguments.size == 2
                }
                if (forward.arguments.size != arity) return false
                current = parent
            }
            return false
        }
        val uses = earlier.mapNotNull { stmt ->
            val call = (stmt as ExpressionStmt).expression as? MethodCallExpr ?: return@mapNotNull null
            if (call.nameAsString != "addProvider" || call.arguments.size != 2 ||
                call.scope != registration.scope || call.getArgument(0) != registration.getArgument(0)) return@mapNotNull null
            val ctor = call.getArgument(1) as? ObjectCreationExpr ?: return@mapNotNull null
            val fqn = resolve(ctor.type.nameWithScope)
            if (ctor.arguments.getOrNull(1)?.toString() != lookup || !forwardsLookup(fqn, ctor.arguments.size))
                return@mapNotNull null
            ws.range(src, ctor.getArgument(1))
        }
        if (uses.isEmpty()) return
        val bridge = "modporterAdvancementLookup"
        if (listOf(bridge, "modporterEntries", "modporterFailure").any { it in method.toString() }) return
        val start = ws.range(src, block.statements[lookupIndex]) ?: return
        val end = ws.range(src, block.statements[readyIndex]) ?: return
        edits += start to (src.substring(start) + "\n        var $bridge = new java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>();")
        for (use in uses) edits += use to bridge
        edits += end to (src.substring(end) + """

            ${ready.nameAsString}.whenComplete((modporterEntries, modporterFailure) -> {
                if (modporterFailure != null) $bridge.completeExceptionally(modporterFailure);
                else $bridge.complete(modporterEntries);
            });
        """.trimIndent().let { "\n        " + it.replace("\n", "\n        ") })
    }

    private fun migrateDatapackBuiltinLookupChain(ws: WorkingUnits) {
        val datapackProviderClasses = mutableSetOf<String>()
        for ((child, parent) in ws.parents) {
            var cursor: String? = parent
            val seen = mutableSetOf<String>()
            while (cursor != null && seen.add(cursor)) {
                if (cursor == "net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider" ||
                    cursor == "DatapackBuiltinEntriesProvider"
                ) {
                    datapackProviderClasses += child
                    break
                }
                cursor = ws.parents[cursor]
            }
        }
        if (datapackProviderClasses.isEmpty()) return
        val simpleProviderNames = datapackProviderClasses.map { it.substringAfterLast('.') }.toSet()

        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if ("addProvider" !in src || "GatherDataEvent" !in src) continue
            val cu = ws.parse(file) ?: continue
            val reps = mutableListOf<Pair<IntRange, String>>()
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val hasGatherEvent = method.parameters.any { param ->
                    val t = param.typeAsString.substringAfterLast('.')
                    t == "GatherDataEvent"
                }
                if (!hasGatherEvent) continue
                val body = method.body.orElse(null) ?: continue
                // Collect local lookupProvider variables initialized from event.getLookupProvider().
                val lookupVars = linkedSetOf<String>()
                for (stmt in body.statements) {
                    val exprStmt = stmt as? ExpressionStmt ?: continue
                    val vde = exprStmt.expression as? VariableDeclarationExpr ?: continue
                    for (variable in vde.variables) {
                        val init = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
                        if (init.nameAsString == "getLookupProvider" && init.arguments.isEmpty()) {
                            lookupVars += variable.nameAsString
                        }
                    }
                }
                if (lookupVars.isEmpty()) continue
                wireEarlyAdvancements(ws, cu, src, method, body, lookupVars, datapackProviderClasses, reps)
                val stmts = body.statements
                for (idx in stmts.indices) {
                    val stmt = stmts[idx] as? ExpressionStmt ?: continue
                    val call = stmt.expression as? MethodCallExpr ?: continue
                    if (call.nameAsString != "addProvider" || call.arguments.size != 2) continue
                    val created = call.getArgument(1) as? ObjectCreationExpr ?: continue
                    val createdName = created.type.nameWithScope
                    val isDatapackProvider = createdName in datapackProviderClasses || createdName in simpleProviderNames
                    if (!isDatapackProvider) continue
                    val usedLookupVar = created.arguments.filterIsInstance<NameExpr>()
                        .map { it.nameAsString }
                        .firstOrNull { it in lookupVars } ?: continue
                    val hasSubsequentUse = ((idx + 1) until stmts.size).any { laterIdx ->
                        stmts[laterIdx].findAll(NameExpr::class.java).any { it.nameAsString == usedLookupVar }
                    }
                    if (!hasSubsequentUse) continue
                    val stmtRange = ws.range(src, stmt) ?: continue
                    val callRange = ws.range(src, call) ?: continue
                    val callText = src.substring(callRange.first, callRange.last + 1)
                    reps += stmtRange to "$usedLookupVar = $callText.getRegistryProvider();"
                }
            }
            ws.applyReplacements(
                file,
                reps,
                RULE_LOOKUP_CHAIN,
                "Thread DatapackBuiltinEntriesProvider.getRegistryProvider() into downstream GatherDataEvent lookup consumers"
            )
        }
    }

    /**
     * StateHolder switched from equality to identity keys. A model or light selector may
     * request the vanilla property while the state was built with an equal local
     * property. Rebind only this read; keep the distinct property objects intact.
     */
    private fun migrateStateModelPropertyReads(ws: WorkingUnits) {
        val base = "net.neoforged.neoforge.client.model.generators.BlockStateProvider"
        val helper = "modporterModelProperty"
        val nodes = mutableMapOf<String, ClassOrInterfaceDeclaration?>()
        fun declaration(fqn: String): ClassOrInterfaceDeclaration? = nodes.getOrPut(fqn) {
            val path = ws.javaRoot.resolve(fqn.replace('.', '/') + ".java")
            if (path !in ws.javaFiles) null else ws.parse(path)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration
        }
        fun inherited(owner: ClassOrInterfaceDeclaration, name: String): Boolean {
            var current = owner
            val visited = mutableSetOf<String>()
            while (true) {
                val type = current.fullyQualifiedName.orElse(null) ?: return false
                if (!visited.add(type) || current.getMethodsByName(name).any { it.parameters.size == 2 || it.parameters.any { p -> p.isVarArgs } }) return false
                val superName = ws.parents[type] ?: return false
                if (superName == base) return true
                current = declaration(superName) ?: return false
            }
        }
        for (file in ws.javaFiles) {
            val text = ws.text(file)
            if ("getValue" !in text || helper in text ||
                ("horizontalBlock" !in text && "directionalBlock" !in text && "ToIntFunction" !in text)) continue
            val cu = ws.parse(file) ?: continue
            val owner = cu.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val edits = mutableListOf<Pair<IntRange, String>>()
            val callbacks = mutableListOf<LambdaExpr>()
            val exact = ExactJavaSemantics(cu)
            // Light emission factories are evaluated while BlockState instances
            // are being constructed. Prove the lambda parameter from the factory
            // return type, independently of the identifier used at the call site.
            for (method in owner.methods) {
                val result = method.type as? ClassOrInterfaceType ?: continue
                if (!exact.exactTypeReference(result.nameWithScope, "ToIntFunction", "java.util.function.ToIntFunction")) continue
                val argument = result.typeArguments.orElse(null)?.singleOrNull() ?: continue
                if (!exact.exactTypeReference(argument.asString(), "BlockState", "net.minecraft.world.level.block.state.BlockState") ||
                    (owner.typeParameters + method.typeParameters).any { it.nameAsString in setOf("BlockState", "ToIntFunction") }) continue
                val returned = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: continue
                val lambda = returned.expression.orElse(null) as? LambdaExpr ?: continue
                callbacks += lambda
            }
            for (call in owner.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in setOf("horizontalBlock", "directionalBlock") || call.arguments.size != 2 ||
                    call.scope.map { it !is ThisExpr || it.typeName.isPresent }.orElse(false) ||
                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== owner ||
                    call.findAncestor(ObjectCreationExpr::class.java).isPresent ||
                    !inherited(owner, call.nameAsString)) continue
                callbacks += call.getArgument(1) as? LambdaExpr ?: continue
            }
            for (callback in callbacks) {
                val param = callback.parameters.singleOrNull() ?: continue
                if (!param.type.isUnknownType && param.typeAsString !in setOf("BlockState", "net.minecraft.world.level.block.state.BlockState")) continue
                for (read in callback.body.findAll(MethodCallExpr::class.java)) {
                    if (read.nameAsString != "getValue" || read.arguments.size != 1 ||
                        (read.scope.orElse(null) as? NameExpr)?.nameAsString != param.nameAsString ||
                        read.findAncestor(LambdaExpr::class.java).orElse(null) !== callback ||
                        read.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== owner ||
                        read.findAncestor(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }.isPresent) continue
                    val key = read.getArgument(0)
                    if (key !is NameExpr && key !is FieldAccessExpr) continue
                    val range = ws.range(text, read) ?: continue
                    edits += range to "$helper(${param.nameAsString}, $key)"
                }
            }
            if (edits.isEmpty()) continue
            val end = ws.range(text, owner)?.last ?: continue
            if (text[end] != '}') continue
            val props = "net.minecraft.world.level.block.state.properties.Property"
            edits += (end..end) to """

                private static <T extends Comparable<T>> T $helper(
                        net.minecraft.world.level.block.state.BlockState state, $props<T> key) {
                    if (!state.hasProperty(key)) {
                        for ($props<?> candidate : state.getProperties()) {
                            if (key.equals(candidate) && key.getValueClass() == candidate.getValueClass()) {
                                return key.getValueClass().cast(state.getValue(candidate));
                            }
                        }
                    }
                    return state.getValue(key);
                }
            }
            """.trimIndent()
            ws.applyReplacements(file, edits, "struct-model-state-property-identity",
                "Resolve equivalent state properties for block model selectors and typed state functions")
        }
    }

    // --- 3. Recipe#getSerializer() mismatch repair against project serializer registry ---

    private fun migrateRecipeSerializerReturnTypes(ws: WorkingUnits) {
        val registeredByRecipe = linkedMapOf<String, MutableList<RegisteredSerializer>>()
        val registeredByRef = linkedMapOf<Pair<String, String>, RegisteredSerializer>()

        // Index nested Serializer classes -> enclosing Recipe FQN
        val serializerClassToRecipe = linkedMapOf<String, String>()
        val simpleRecipeNames = linkedMapOf<String, MutableList<String>>()

        for (file in ws.javaFiles) {
            val cu = ws.parse(file) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (outer in cu.types) {
                val outerSimple = outer.nameAsString
                val outerFqn = if (pkg.isBlank()) outerSimple else "$pkg.$outerSimple"
                simpleRecipeNames.getOrPut(outerSimple) { mutableListOf() } += outerFqn
                for (nested in outer.members.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                    val nestedFqn = "$outerFqn.${nested.nameAsString}"
                    serializerClassToRecipe["$outerSimple.${nested.nameAsString}"] = outerFqn
                    serializerClassToRecipe[nestedFqn] = outerFqn
                }
            }
        }

        fun resolveType(raw: String, cu: CompilationUnit): String? {
            val base = raw.substringBefore('<').trim()
            if ('.' in base && !base.startsWith(".")) {
                serializerClassToRecipe[base]?.let { return it }
                val head = base.substringBefore('.')
                cu.imports.firstOrNull { !it.isAsterisk && it.name.identifier == head }?.let { imp ->
                    val fqn = "${imp.nameAsString}.${base.substringAfter('.')}"
                    return serializerClassToRecipe[fqn] ?: fqn
                }
            }
            cu.imports.firstOrNull { !it.isAsterisk && it.name.identifier == base }?.let { return it.nameAsString }
            val candidates = simpleRecipeNames[base].orEmpty()
            return candidates.singleOrNull()
        }

        fun inferRecipeFromRegisterCall(call: MethodCallExpr, field: FieldDeclaration, cu: CompilationUnit): String? {
            // Check explicit factory argument like `R.Serializer::new`, `new R.Serializer(...)`, or `() -> new Simple...Serializer<>(R::new)`
            val factoryArg = call.arguments.getOrNull(1)
            if (factoryArg != null) {
                for (mref in factoryArg.findAll(MethodReferenceExpr::class.java)) {
                    if (mref.identifier == "new") {
                        val scopeText = mref.scope.toString()
                        serializerClassToRecipe[scopeText]?.let { return it }
                        resolveType(scopeText, cu)?.let { resolved ->
                            if (resolved in serializerClassToRecipe) return serializerClassToRecipe.getValue(resolved)
                            if (ws.parents.containsKey(resolved)) return resolved
                        }
                    }
                }
                for (oce in factoryArg.findAll(ObjectCreationExpr::class.java)) {
                    val created = oce.typeAsString.substringBefore('<')
                    serializerClassToRecipe[created]?.let { return it }
                    val argType = oce.type.typeArguments.orElse(null)?.singleOrNull()?.asString()
                    if (argType != null) resolveType(argType, cu)?.let { return it }
                }
            }
            // Fallback to field type argument e.g. DeferredHolder<RecipeSerializer<?>, FooRecipe.Serializer> or CustomSerializer<FooRecipe>
            val fieldType = field.commonType as? ClassOrInterfaceType ?: return null
            val args = fieldType.typeArguments.orElse(null) ?: return null
            val second = args.lastOrNull() as? ClassOrInterfaceType ?: return null
            val rawSecond = second.nameWithScope
            serializerClassToRecipe[rawSecond]?.let { return it }
            val innerArg = (second.typeArguments.orElse(null)?.lastOrNull() as? ClassOrInterfaceType)?.nameWithScope
            return innerArg?.let { resolveType(it, cu) }
        }

        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if ("RecipeSerializer" !in src || ".register(" !in src) continue
            val cu = ws.parse(file) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val ownerSimple = decl.nameAsString
                val ownerFqn = if (pkg.isBlank()) ownerSimple else "$pkg.$ownerSimple"
                for (field in decl.fields) {
                    if (!field.isStatic) continue
                    val v = field.variables.singleOrNull() ?: continue
                    val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (init.nameAsString != "register" || init.arguments.size < 2) continue
                    if ("RecipeSerializer" !in field.commonType.asString()) continue
                    val recipeFqn = inferRecipeFromRegisterCall(init, field, cu) ?: continue
                    val entry = RegisteredSerializer(ownerFqn, ownerSimple, v.nameAsString, recipeFqn)
                    registeredByRecipe.getOrPut(recipeFqn) { mutableListOf() } += entry
                    registeredByRef[ownerSimple to v.nameAsString] = entry
                }
            }
        }
        val uniqueByRecipe = registeredByRecipe.mapNotNull { (k, list) ->
            list.singleOrNull()?.let { k to it }
        }.toMap()
        if (uniqueByRecipe.isEmpty()) return

        val referencedTokens = ws.javaFiles.filter { file ->
            val name = file.fileName.toString()
            "Provider" in name || "Data" in name || "Builder" in name
        }.joinToString("\n") { ws.text(it) }

        fun inheritsFrom(sub: String, ancestor: String): Boolean {
            var cur: String? = sub
            val seen = mutableSetOf<String>()
            while (cur != null && seen.add(cur)) {
                if (cur == ancestor) return true
                cur = ws.parents[cur]
            }
            return false
        }

        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if ("getSerializer" !in src) continue
            val cu = ws.parse(file) ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val reps = mutableListOf<Pair<IntRange, String>>()
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val recipeFqn = if (pkg.isBlank()) decl.nameAsString else "$pkg.${decl.nameAsString}"
                val expected = uniqueByRecipe[recipeFqn] ?: continue
                if (!referencedTokens.contains("${expected.ownerSimple}.${expected.fieldName}")) continue
                val getter = decl.methods.singleOrNull { it.nameAsString == "getSerializer" && it.parameters.isEmpty() } ?: continue
                val stmt = getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: continue
                val retCall = stmt.expression.orElse(null) as? MethodCallExpr ?: continue
                if (retCall.nameAsString != "get" || retCall.arguments.isNotEmpty()) continue
                val fieldAccess = retCall.scope.orElse(null) as? FieldAccessExpr ?: continue
                val actualOwner = (fieldAccess.scope as? NameExpr)?.nameAsString ?: continue
                val actualField = fieldAccess.nameAsString
                val actualEntry = registeredByRef[actualOwner to actualField] ?: continue
                if (actualEntry.recipeFqn == recipeFqn || inheritsFrom(recipeFqn, actualEntry.recipeFqn)) continue
                val accessRange = ws.range(src, fieldAccess) ?: continue
                reps += accessRange to "${expected.ownerSimple}.${expected.fieldName}"
            }
            ws.applyReplacements(
                file,
                reps,
                RULE_RECIPE_SERIALIZER,
                "Return the Recipe subclass's own registered RecipeSerializer in getSerializer()"
            )
        }
    }

    // --- 4. Namespaced LootContextParamSets registration IDs ---

    private fun migrateNamespacedLootContextParamSets(ws: WorkingUnits, resourcesDir: Path) {
        if (!resourcesDir.isDirectory()) return
        // Collect @Mixin(LootContextParamSets.class) accessor methods
        val paramSetInvokers = mutableMapOf<String, Set<String>>() // simpleName -> methodNames
        var alreadyHasWrapMixin = false
        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if ("LootContextParamSets" !in src) continue
            val cu = ws.parse(file) ?: continue
            if ("withDefaultNamespace" in src && "WrapOperation" in src) {
                alreadyHasWrapMixin = true
            }
            val hasImport = cu.imports.any { !it.isAsterisk && it.nameAsString == "net.minecraft.world.level.storage.loot.parameters.LootContextParamSets" }
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val targets = extractMixinTargets(decl, cu)
                if ("net.minecraft.world.level.storage.loot.parameters.LootContextParamSets" !in targets &&
                    !(hasImport && "LootContextParamSets" in targets)
                ) continue
                val methods = decl.methods.filter { m ->
                    m.isStatic && m.parameters.size == 2 &&
                        m.annotations.any { a -> a.nameAsString == "Invoker" || a.nameAsString == "org.spongepowered.asm.mixin.gen.Invoker" }
                }.map { it.nameAsString }.toSet()
                if (methods.isNotEmpty()) {
                    paramSetInvokers[decl.nameAsString] = methods
                }
            }
        }
        if (alreadyHasWrapMixin) return

        var foundNamespacedRegistration = false
        var sampleFilePackage: String? = null
        for (file in ws.javaFiles) {
            val src = ws.text(file)
            if (!src.contains(":")) continue
            val cu = ws.parse(file) ?: continue
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val firstArg = call.arguments.firstOrNull() as? StringLiteralExpr ?: continue
                if (':' !in firstArg.value) continue
                val scopeName = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: continue
                val matchesInvoker = paramSetInvokers[scopeName]?.contains(call.nameAsString) == true
                val matchesDirect = scopeName == "LootContextParamSets" && call.nameAsString == "register"
                if (matchesInvoker || matchesDirect) {
                    foundNamespacedRegistration = true
                    sampleFilePackage = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    break
                }
            }
            if (foundNamespacedRegistration) break
        }
        if (!foundNamespacedRegistration) return

        // Find primary mixin config JSON
        val configs = Files.walk(resourcesDir).use { stream ->
            stream.filter { it.isRegularFile() && it.extension == "json" && it.fileName.toString().endsWith(".mixins.json") }
                .sorted()
                .toList()
        }.mapNotNull { path ->
            val obj = runCatching { Json.parseToJsonElement(path.readText()).jsonObject }.getOrNull() ?: return@mapNotNull null
            val pkg = (obj["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            Triple(path, pkg, obj)
        }
        val selected = configs.singleOrNull()
            ?: configs.firstOrNull { (_, pkg, _) ->
                val basePkg = pkg.removeSuffix(".mixin.mixins").removeSuffix(".mixins").removeSuffix(".mixin")
                sampleFilePackage?.startsWith(basePkg) == true
            } ?: configs.firstOrNull() ?: return

        val (configPath, mixinPkg, configObj) = selected
        if (!mixinPkg.matches(Regex("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*"))) return
        val mixinsArray = configObj["mixins"]?.jsonArray ?: JsonArray(emptyList())
        if (JsonPrimitive(MIXIN_NAME) in mixinsArray) return
        val mixinPath = ws.javaRoot.resolve("${mixinPkg.replace('.', '/')}/$MIXIN_NAME.java")
        if (mixinPath.exists()) return

        ws.write(
            mixinPath,
            lootContextMixinSource(mixinPkg),
            RULE_LOOT_CONTEXT_MIXIN,
            "Support namespaced LootContextParamSets IDs via LootContextParamSetsMixin"
        )
        val json = Json { prettyPrint = true }
        val updatedJson = json.encodeToString(
            JsonObject.serializer(),
            JsonObject(configObj + ("mixins" to JsonArray(mixinsArray + JsonPrimitive(MIXIN_NAME))))
        ) + "\n"
        ws.write(
            configPath,
            updatedJson,
            RULE_LOOT_CONTEXT_MIXIN,
            "Register $MIXIN_NAME in ${configPath.fileName}"
        )
    }

    private fun lootContextMixinSource(pkg: String): String = """
        // SPDX-License-Identifier: Apache-2.0
        package $pkg;

        import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
        import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;

        @Mixin(LootContextParamSets.class)
        abstract class $MIXIN_NAME {
            @WrapOperation(method = "register(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/storage/loot/parameters/LootContextParamSet;",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;"), require = 1)
            private static ResourceLocation modporterParseNamespacedParamSetId(String name, Operation<ResourceLocation> original) {
                return name.indexOf(':') >= 0 ? ResourceLocation.parse(name) : original.call(name);
            }
        }
    """.trimIndent() + "\n"
}
