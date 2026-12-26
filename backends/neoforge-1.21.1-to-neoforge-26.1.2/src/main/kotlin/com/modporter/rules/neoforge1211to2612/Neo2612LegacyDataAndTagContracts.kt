// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Generic zero-reflection 1.21.1 -> 26.1.2 transports for:
 * 1. `CauldronInteraction.InteractionMap` -> `CauldronInteraction.Dispatcher` + live `items` mixin accessor.
 * 2. `FloatProviderType<?>` -> `com.mojang.serialization.MapCodec<? extends FloatProvider>`.
 * 3. `ItemSubPredicates` & `Item*Predicate` -> `DataComponentPredicates` & `LegacyItemPredicates.withSubPredicate`.
 * 4. `@Mixin(ServerLevel.class)` `@Inject(method = "<init>")` dropping unused `ChunkProgressListener`/`RandomSequences` params.
 * 5. Standalone `Unbreakable` -> `LegacyUnbreakable` (with `DataComponents.UNBREAKABLE` `Unit` bridging) and standalone
 *    `InteractionResultHolder` -> `LegacyInteractionResultHolder`.
 * 6. `TagManager` & `TagNetworkSerialization.TagOutput` -> `LegacyTagManager` + `ReloadableServerResources` mixin.
 */
internal class Neo2612LegacyDataAndTagContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins,
    private val detachedMixins: Neo2612DetachedMixinInterfaces = Neo2612DetachedMixinInterfaces(project, units, mixins)
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.compat" }
    private var cauldronAccessorFqn: String? = null
    private var itemPredicatesUsed = false
    private var unbreakableUsed = false
    private var holderUsed = false
    private var tagManagerUsed = false
    private var tagReloadHookCall = ""
    private val generatedExtras = linkedMapOf<Path, String>()

    private data class TagAccessBinding(val fqn: String, val simpleName: String, val methodName: String)
    private data class ReloadableAccessBinding(val oldFqn: String, val fqn: String, val methodName: String, val loaderOnly: Boolean)
    private val tagAccessBindings = mutableMapOf<String, TagAccessBinding>()
    private val tagAccessUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    private val reloadableAccessBindings = mutableMapOf<String, ReloadableAccessBinding>()
    private val reloadableAccessUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    private val tagReloadMixinUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())

    init {
        discoverTagContracts()
    }

    private fun discoverTagContracts() {
        for (unit in units) {
            for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixin = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
                val targets = mixinTargets(mixin)
                if (decl.isInterface && targets == listOf(RELOADABLE_SERVER_RESOURCES)) {
                    val accMethod = decl.methods.singleOrNull { m ->
                        m.parameters.isEmpty() && m.annotations.any { a ->
                            a.nameAsString.substringAfterLast('.') == "Accessor" && singleStringMember(a) == "tagManager"
                        }
                    }
                    if (accMethod != null && decl.methods.size == 1) {
                        val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                        val relocatedFqn = detachedMixins.register(unit, decl)
                        reloadableAccessBindings[fqn] = ReloadableAccessBinding(fqn, relocatedFqn, accMethod.nameAsString, detachedMixins.isLoaderOnlyUnit(unit))
                        reloadableAccessUnits += unit
                        tagManagerUsed = true
                    }
                } else if (decl.isInterface && targets == listOf(TAG_MANAGER)) {
                    val accMethod = decl.methods.singleOrNull { m ->
                        m.parameters.isEmpty() && m.annotations.any { a ->
                            a.nameAsString.substringAfterLast('.') == "Accessor" && singleStringMember(a) == "registryAccess"
                        }
                    }
                    if (accMethod != null && decl.methods.size == 1) {
                        val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                        tagAccessBindings[fqn] = TagAccessBinding(fqn, decl.nameAsString, accMethod.nameAsString)
                        tagAccessUnits += unit
                        tagManagerUsed = true
                    }
                } else if (!decl.isInterface && targets == listOf(TAG_MANAGER)) {
                    val modifyMethod = decl.methods.singleOrNull { m ->
                        m.body.isPresent && m.parameters.size == 1 && m.annotations.any { a ->
                            a.nameAsString.substringAfterLast('.') == "ModifyArg" &&
                                a.toString().contains("\"reload\"")
                        }
                    }
                    val allShadowFieldsOk = decl.fields.all { f ->
                        val v = f.variables.singleOrNull()?.nameAsString
                        f.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                            v in setOf("results", "registryAccess")
                    }
                    if (modifyMethod != null && decl.methods.size == 1 && allShadowFieldsOk &&
                        extractAndThenLambda(modifyMethod) != null
                    ) {
                        tagReloadMixinUnits += unit
                        tagManagerUsed = true
                    }
                }
            }
        }
    }

    private fun extractAndThenLambda(method: MethodDeclaration): Pair<String, BlockStmt>? {
        val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val call = ret.expression.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "andThen" || call.arguments.size != 1) return null
        val paramName = method.getParameter(0).nameAsString
        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != paramName) return null
        val lambda = call.getArgument(0) as? LambdaExpr ?: return null
        val body = lambda.body as? BlockStmt ?: return null
        val lambdaParam = lambda.parameters.singleOrNull()?.nameAsString ?: return null
        return lambdaParam to body
    }

    /** Runs before item-recipe late extractors (such as `LegacyIngredientTagHook`) so `TagManager` rewrites are already applied. */
    fun planEarly(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planCauldronInteractionMap(unit, actions)
        planFloatProviderType(unit, actions)
        planItemSubPredicates(unit, actions)
        planServerLevelInitMixin(unit, actions)
        planStandaloneUnbreakable(unit, actions)
        planStandaloneInteractionResultHolder(unit, actions)
        planTagManagerEarly(unit, actions)
        return actions
    }

    /** Runs after all source rewrites so extracted reload hook bodies contain migrated 26.1.2 code. */
    fun planLate(unit: CompilationUnit): List<() -> Unit> {
        val late = mutableListOf<() -> Unit>()
        planTagManagerLate(unit, late)
        return late
    }

    // 1. CauldronInteraction.InteractionMap -> CauldronInteraction.Dispatcher + LegacyCauldronDispatcherAccessor
    private fun planCauldronInteractionMap(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val mentions = unit.imports.any { it.nameAsString == CAULDRON_INTERACTION || it.nameAsString == CAULDRON_INTERACTION_MAP } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "InteractionMap" }
        if (!mentions) return

        val mapTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString == "InteractionMap" &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == CAULDRON_INTERACTION_MAP ||
                    t.scope.map { it.nameAsString == "CauldronInteraction" }.orElse(false))
        }
        val mapCalls = unit.findAll(MethodCallExpr::class.java).filter { call ->
            if (call.nameAsString != "map" || call.arguments.isNotEmpty() || !call.scope.isPresent) return@filter false
            val scope = call.scope.get()
            if (scope is FieldAccessExpr && scope.nameAsString in CAULDRON_STATIC_FIELDS) {
                val fOwner = runCatching { scope.resolve().asField().declaringType().qualifiedName }.getOrNull()
                if (fOwner == CAULDRON_INTERACTION) return@filter false
            }
            val recvType = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
            recvType == CAULDRON_INTERACTION_MAP
        }
        if (mapTypes.isEmpty() && mapCalls.isEmpty()) return

        if (mapCalls.isNotEmpty()) {
            ensureCauldronAccessor()
        }
        val accessor = cauldronAccessorFqn
        actions += {
            for (t in mapTypes) {
                if (t.findCompilationUnit().orElse(null) === unit) {
                    t.setName("Dispatcher")
                }
            }
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == CAULDRON_INTERACTION_MAP) {
                    imp.setName(CAULDRON_DISPATCHER)
                }
            }
            if (accessor != null) {
                for (call in mapCalls) {
                    if (call.findCompilationUnit().orElse(null) !== unit) continue
                    val receiver = call.scope.get().clone()
                    val cast = EnclosedExpr(
                        CastExpr(
                            StaticJavaParser.parseClassOrInterfaceType(accessor),
                            EnclosedExpr(CastExpr(StaticJavaParser.parseClassOrInterfaceType("Object"), receiver))
                        )
                    )
                    check(call.replace(MethodCallExpr(cast, "modporter\$items")))
                }
            }
        }
    }

    private fun ensureCauldronAccessor(): String {
        cauldronAccessorFqn?.let { return it }
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import net.minecraft.core.cauldron.CauldronInteraction;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import java.util.Map;

            @Mixin(CauldronInteraction.Dispatcher.class)
            public interface LegacyCauldronDispatcherAccessor {
                @Accessor("items")
                Map<Item, CauldronInteraction> modporter${'$'}items();
            }
        """.trimIndent() + "\n"
        val fqn = mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyCauldronDispatcherAccessor",
                source = source,
                target = CAULDRON_DISPATCHER,
                targetSource = "net/minecraft/core/cauldron/CauldronInteraction.java",
                targetSourceSha256 = "99cc3d17957f4b2d20e820be372ac77a1fbf9a69ffb0341f0dd00c2c9e4361a6",
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "cauldron interaction dispatcher"
            )
        )
        cauldronAccessorFqn = fqn
        return fqn
    }

    // 2. FloatProviderType<?> -> MapCodec<? extends FloatProvider>
    private fun planFloatProviderType(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == FLOAT_PROVIDER_TYPE }
        val typeRefs = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString == "FloatProviderType" &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == FLOAT_PROVIDER_TYPE ||
                    imp != null || t.toString().startsWith(FLOAT_PROVIDER_TYPE))
        }
        if (imp == null && typeRefs.isEmpty()) return
        val codecCalls = unit.findAll(MethodCallExpr::class.java).filter { c ->
            c.nameAsString == "codec" && c.arguments.isEmpty() && c.scope.isPresent &&
                runCatching { Neo2612Resolution.type(c.scope.get(), types).asReferenceType().qualifiedName }.getOrNull() == FLOAT_PROVIDER_TYPE
        }
        actions += {
            for (c in codecCalls) {
                if (c.findCompilationUnit().orElse(null) === unit) {
                    check(c.replace(c.scope.get().clone()))
                }
            }
            for (t in typeRefs) {
                if (t.findCompilationUnit().orElse(null) === unit) {
                    check(t.replace(StaticJavaParser.parseClassOrInterfaceType(
                        "com.mojang.serialization.MapCodec<? extends net.minecraft.util.valueproviders.FloatProvider>"
                    )))
                }
            }
            if (imp != null && imp.findCompilationUnit().orElse(null) === unit) {
                imp.remove()
            }
        }
    }

    // 3. ItemSubPredicates & Item*Predicate -> DataComponentPredicates & LegacyItemPredicates.withSubPredicate
    private fun planItemSubPredicates(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val matchingImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in PREDICATE_RENAMES }
        val hasWildcardPredicateImport = unit.imports.any {
            !it.isStatic && it.isAsterisk &&
                it.nameAsString in setOf("net.minecraft.advancements.critereon", "net.minecraft.advancements.criterion")
        }
        val withSubCalls = unit.findAll(MethodCallExpr::class.java).filter { c ->
            c.nameAsString == "withSubPredicate" && c.arguments.size == 2 && c.scope.isPresent &&
                runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull() in
                    setOf(ITEM_PREDICATE_BUILDER, ITEM_PREDICATE_BUILDER_NEW)
        }
        val oldSimpleNames = PREDICATE_RENAMES.keys.map { it.substringAfterLast('.') }.toSet()
        val matchingTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString in oldSimpleNames &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() in PREDICATE_RENAMES ||
                    matchingImports.any { it.nameAsString.endsWith(".${t.nameAsString}") } ||
                    (t.scope.isEmpty && hasWildcardPredicateImport))
        }
        val matchingNameScopes = unit.findAll(NameExpr::class.java).filter { n ->
            n.nameAsString in oldSimpleNames &&
                (matchingImports.any { it.nameAsString.endsWith(".${n.nameAsString}") } || hasWildcardPredicateImport)
        }
        if (matchingImports.isEmpty() && withSubCalls.isEmpty() && matchingTypes.isEmpty() && matchingNameScopes.isEmpty()) return

        if (withSubCalls.isNotEmpty()) {
            itemPredicatesUsed = true
            ensureItemPredicateBuilderAccessor()
        }
        val simpleToNew = PREDICATE_RENAMES.entries.associate { (k, v) -> k.substringAfterLast('.') to v.substringAfterLast('.') }
        val simpleToNewFqn = PREDICATE_RENAMES.entries.associate { (k, v) -> k.substringAfterLast('.') to v }
        actions += {
            for (imp in matchingImports) {
                if (imp.findCompilationUnit().orElse(null) === unit) {
                    val target = PREDICATE_RENAMES.getValue(imp.nameAsString)
                    if (unit.imports.none { it !== imp && it.nameAsString == target }) {
                        imp.setName(target)
                    } else {
                        imp.remove()
                    }
                }
            }
            val addedImports = mutableSetOf<String>()
            for (t in matchingTypes) {
                if (t.findCompilationUnit().orElse(null) === unit) {
                    val nextSimple = simpleToNew[t.nameAsString] ?: continue
                    val targetFqn = simpleToNewFqn[t.nameAsString]
                    if (t.scope.isEmpty && targetFqn != null && unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == targetFqn } && addedImports.add(targetFqn)) {
                        unit.addImport(targetFqn)
                    }
                    t.setName(nextSimple)
                    if (t.scope.isPresent && t.scope.get().toString() in setOf("net.minecraft.advancements.critereon", "net.minecraft.advancements.criterion")) {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.core.component.predicates"))
                    }
                }
            }
            for (n in matchingNameScopes) {
                if (n.findCompilationUnit().orElse(null) === unit) {
                    val nextSimple = simpleToNew[n.nameAsString] ?: continue
                    val targetFqn = simpleToNewFqn[n.nameAsString]
                    if (targetFqn != null && unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == targetFqn } && addedImports.add(targetFqn)) {
                        unit.addImport(targetFqn)
                    }
                    n.setName(nextSimple)
                }
            }
            for (call in withSubCalls) {
                if (call.findCompilationUnit().orElse(null) !== unit) continue
                val builderExpr = call.scope.get().clone()
                val typeArg = call.getArgument(0).clone()
                val predArg = call.getArgument(1).clone()
                val replacement = MethodCallExpr(
                    StaticJavaParser.parseExpression("$pkg.LegacyItemPredicates"),
                    "withSubPredicate",
                    NodeList(builderExpr, typeArg, predArg)
                )
                check(call.replace(replacement))
            }
        }
    }

    private fun ensureItemPredicateBuilderAccessor(): String {
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import net.minecraft.advancements.criterion.DataComponentMatchers;
            import net.minecraft.advancements.criterion.ItemPredicate;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(ItemPredicate.Builder.class)
            public interface LegacyItemPredicateBuilderAccessor {
                @Accessor("components")
                DataComponentMatchers modporter${'$'}components();
            }
        """.trimIndent() + "\n"
        return mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyItemPredicateBuilderAccessor",
                source = source,
                target = ITEM_PREDICATE_BUILDER_NEW,
                targetSource = "net/minecraft/advancements/criterion/ItemPredicate.java",
                targetSourceSha256 = "0af8232ed77b3b8cb49fc8c41c43cc72b7bdecd1c63cd957d4525c4b855eee65",
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "item sub predicates"
            )
        )
    }

    // 4. @Mixin(ServerLevel.class) @Inject(method = "<init>") dropping unused ChunkProgressListener & RandomSequences
    private fun planServerLevelInitMixin(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return
        val mixin = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return
        if (SERVER_LEVEL !in mixinTargets(mixin)) return
        val initInjects = decl.methods.filter { m ->
            m.body.isPresent && m.parameters.size == 13 &&
                m.annotations.any { a ->
                    a.nameAsString.substringAfterLast('.') == "Inject" &&
                        a.findAll(StringLiteralExpr::class.java).any { it.asString() == "<init>" }
                } &&
                m.getParameter(6).type.asString().substringAfterLast('.') == "ChunkProgressListener" &&
                m.getParameter(11).type.asString().substringAfterLast('.') == "RandomSequences"
        }
        if (initInjects.isEmpty()) return
        for (m in initInjects) {
            val body = m.body.orElseThrow()
            val p6 = m.getParameter(6).nameAsString
            val p11 = m.getParameter(11).nameAsString
            val used = body.findAll(NameExpr::class.java).any { it.nameAsString == p6 || it.nameAsString == p11 }
            require(!used) {
                "ServerLevel <init> mixin ${decl.nameAsString}.${m.nameAsString} reads removed ChunkProgressListener or RandomSequences parameter"
            }
        }
        actions += {
            for (m in initInjects) {
                m.parameters.removeAt(11)
                m.parameters.removeAt(6)
            }
            for (removed in listOf(CHUNK_PROGRESS_LISTENER, RANDOM_SEQUENCES)) {
                val simple = removed.substringAfterLast('.')
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple }) {
                    unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == removed }
                }
            }
        }
    }

    // 5a. Standalone Unbreakable -> LegacyUnbreakable + DataComponents.UNBREAKABLE Unit bridging
    private fun planStandaloneUnbreakable(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == UNBREAKABLE }
        val allTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString == "Unbreakable" &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == UNBREAKABLE ||
                    imp != null || t.toString() == UNBREAKABLE)
        }
        if (allTypes.isEmpty()) return

        fun isDirectItemStackSetCreation(t: ClassOrInterfaceType): Boolean {
            val creation = (t.parentNode.orElse(null) as? ObjectCreationExpr)?.takeIf { it.type === t } ?: return false
            val call = (creation.parentNode.orElse(null) as? MethodCallExpr)?.takeIf {
                it.nameAsString == "set" && it.arguments.size == 2 && it.getArgument(1) === creation
            } ?: return false
            val scope = call.scope.orElse(null) ?: return false
            val owner = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
            return owner == ITEM_STACK
        }
        val remainingTypes = allTypes.filterNot(::isDirectItemStackSetCreation)
        if (remainingTypes.isEmpty()) return

        unbreakableUsed = true
        val unbreakableCalls = unit.findAll(MethodCallExpr::class.java).filter { c ->
            c.arguments.any(::isDataComponentsUnbreakable) && !isDirectItemStackSetCall(c)
        }
        val writeArgs = mutableListOf<Expression>()
        val readCalls = mutableListOf<MethodCallExpr>()
        for (c in unbreakableCalls) {
            val valArg = c.arguments.firstOrNull { arg ->
                !isDataComponentsUnbreakable(arg) &&
                    runCatching { Neo2612Resolution.type(arg, types).asReferenceType().qualifiedName }.getOrNull() == UNBREAKABLE
            }
            if (valArg != null) {
                writeArgs += valArg
            } else {
                val parent = c.parentNode.orElse(null)
                val returnsUnbreakable = parent is ReturnStmt &&
                    parent.findAncestor(MethodDeclaration::class.java).orElse(null)?.type?.let { rt ->
                        rt is ClassOrInterfaceType && rt.nameAsString == "Unbreakable"
                    } == true
                val assignsUnbreakable = parent is VariableDeclarator &&
                    (parent.type as? ClassOrInterfaceType)?.nameAsString == "Unbreakable"
                if (returnsUnbreakable || assignsUnbreakable) {
                    readCalls += c
                }
            }
        }

        actions += {
            for (arg in writeArgs) {
                if (arg.findCompilationUnit().orElse(null) === unit) {
                    val call = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyUnbreakable"), "toUnit", NodeList(arg.clone()))
                    check(arg.replace(call))
                }
            }
            for (c in readCalls) {
                if (c.findCompilationUnit().orElse(null) === unit) {
                    val call = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyUnbreakable"), "fromUnit", NodeList(c.clone()))
                    check(c.replace(call))
                }
            }
            for (t in remainingTypes) {
                if (t.findCompilationUnit().orElse(null) === unit) {
                    t.setName("LegacyUnbreakable")
                    t.removeScope()
                }
            }
            if (imp != null && imp.findCompilationUnit().orElse(null) === unit) {
                imp.setName("$pkg.LegacyUnbreakable")
            } else if (unit.imports.none { it.nameAsString == "$pkg.LegacyUnbreakable" }) {
                unit.addImport("$pkg.LegacyUnbreakable")
            }
        }
    }

    private fun isDataComponentsUnbreakable(expr: Expression): Boolean {
        val fa = expr as? FieldAccessExpr ?: return false
        if (fa.nameAsString != "UNBREAKABLE") return false
        val owner = runCatching { fa.resolve().asField().declaringType().qualifiedName }.getOrNull()
        return owner == DATA_COMPONENTS || fa.scope.toString().endsWith("DataComponents")
    }

    private fun isDirectItemStackSetCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "set" || call.arguments.size != 2) return false
        val scope = call.scope.orElse(null) ?: return false
        val owner = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
        return owner == ITEM_STACK && isDataComponentsUnbreakable(call.getArgument(0)) && call.getArgument(1) is ObjectCreationExpr
    }

    // 5b. Standalone InteractionResultHolder -> LegacyInteractionResultHolder (units with zero Item#use / ItemStack#use interaction)
    private fun planStandaloneInteractionResultHolder(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == INTERACTION_RESULT_HOLDER }
            ?: return
        val hasItemStackHolder = unit.findAll(ClassOrInterfaceType::class.java).any { t ->
            t.nameAsString == "InteractionResultHolder" &&
                t.typeArguments.map { args -> args.any { it.asString().substringAfterLast('.') == "ItemStack" } }.orElse(false)
        }
        if (hasItemStackHolder) return
        val hasUseMethod = unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "use" }
        if (hasUseMethod) return
        val hasItemUseCall = unit.findAll(MethodCallExpr::class.java).any { c ->
            c.nameAsString == "use" && runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull() in
                setOf(ITEM, ITEM_STACK)
        }
        if (hasItemUseCall) return

        val holderTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "InteractionResultHolder" }
        val holderScopes = unit.findAll(NameExpr::class.java).filter { it.nameAsString == "InteractionResultHolder" }
        if (holderTypes.isEmpty() && holderScopes.isEmpty()) return

        val allowedMethods = setOf("getResult", "getObject", "success", "consume", "pass", "fail", "sidedSuccess")
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null) ?: continue
            val isStaticOnHolder = (scope as? NameExpr)?.nameAsString == "InteractionResultHolder"
            val isInstanceOnHolder = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull() == INTERACTION_RESULT_HOLDER
            if ((isStaticOnHolder || isInstanceOnHolder) && call.nameAsString !in allowedMethods) return
        }

        holderUsed = true
        actions += {
            for (t in holderTypes) {
                if (t.findCompilationUnit().orElse(null) === unit) {
                    t.setName("LegacyInteractionResultHolder")
                    t.removeScope()
                }
            }
            for (n in holderScopes) {
                if (n.findCompilationUnit().orElse(null) === unit) {
                    n.setName("LegacyInteractionResultHolder")
                }
            }
            if (imp.findCompilationUnit().orElse(null) === unit) {
                imp.setName("$pkg.LegacyInteractionResultHolder")
            }
        }
    }

    // 6. TagManager & TagNetworkSerialization.TagOutput -> LegacyTagManager + ReloadableServerResources mixin
    private fun planTagManagerEarly(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        // 6a. Retire pure @Mixin(ReloadableServerResources.class) @Accessor("tagManager") interface; implemented by LegacyReloadableServerResourcesTagsMixin.
        if (unit in reloadableAccessUnits) {
            val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
            val fqn = decl?.fullyQualifiedName?.orElse(null)
            if (decl != null && fqn != null && fqn in reloadableAccessBindings) {
                detachedMixins.register(unit, decl)
                tagManagerUsed = true
                ensureReloadableServerResourcesTagsMixin()
                actions += {
                    decl.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Mixin" }
                    decl.methods.forEach { m -> m.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Accessor" } }
                    unit.imports.removeIf {
                        !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(
                            "org.spongepowered.asm.mixin.Mixin",
                            "org.spongepowered.asm.mixin.gen.Accessor",
                            RELOADABLE_SERVER_RESOURCES
                        )
                    }
                }
            }
        }

        // 6b. Retire @Mixin(TagNetworkSerialization.class) @Invoker("deserializeTagsFromNetwork") interface
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            if (decl.isInterface && mixinTargets(mixin) == listOf(TAG_NETWORK_SERIALIZATION)) {
                val invokers = decl.methods.filter { m ->
                    m.isStatic && m.parameters.size == 4 && m.annotations.any { a ->
                        a.nameAsString.substringAfterLast('.') == "Invoker" && singleStringMember(a) == "deserializeTagsFromNetwork"
                    }
                }
                if (invokers.isNotEmpty() && invokers.size == decl.methods.size) {
                    detachedMixins.register(unit, decl)
                    tagManagerUsed = true
                    actions += {
                        decl.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Mixin" }
                        for (m in invokers) {
                            m.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Invoker" }
                            val args = m.parameters.joinToString(", ") { it.nameAsString }
                            m.setBody(StaticJavaParser.parseBlock("{ $pkg.LegacyTagManager.deserializeTagsFromNetwork($args); }"))
                        }
                        unit.imports.removeIf {
                            !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(
                                "org.spongepowered.asm.mixin.Mixin",
                                "org.spongepowered.asm.mixin.gen.Invoker"
                            )
                        }
                    }
                }
            }
        }

        // 6c. Retire @Mixin(TagManager.class) @Accessor("registryAccess") interface
        if (unit in tagAccessUnits) {
            val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
            val fqn = decl?.fullyQualifiedName?.orElse(null)
            if (decl != null && fqn != null && fqn in tagAccessBindings) {
                detachedMixins.register(unit, decl)
                actions += {
                    decl.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Mixin" }
                    decl.methods.forEach { m -> m.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Accessor" } }
                    unit.imports.removeIf {
                        !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(
                            "org.spongepowered.asm.mixin.Mixin",
                            "org.spongepowered.asm.mixin.gen.Accessor"
                        )
                    }
                }
            }
        }

        // 6d. Rewrite ((AccessTagManager) expr).getRegistryAccess() -> expr.modporter$registryAccess()
        if (tagAccessBindings.isNotEmpty()) {
            val bySimple = tagAccessBindings.values.associateBy { it.simpleName }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null) ?: continue
                val unwrapped = unwrapCast(scope, bySimple.keys) ?: continue
                val binding = bySimple.getValue(unwrapped.first)
                if (call.nameAsString == binding.methodName) {
                    tagManagerUsed = true
                    actions += {
                        check(call.replace(MethodCallExpr(unwrapped.second.clone(), "modporter\$registryAccess")))
                    }
                }
            }
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in tagAccessBindings) {
                    actions += { imp.remove() }
                }
            }
        }

        // 6e. General TagManager -> LegacyTagManager and TagNetworkSerialization.TagOutput -> LegacyTagManager.TagOutput
        val tagMgrImp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == TAG_MANAGER }
        val tagMgrTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString == "TagManager" &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == TAG_MANAGER ||
                    tagMgrImp != null || t.toString() == TAG_MANAGER)
        }
        val tagMgrNames = unit.findAll(NameExpr::class.java).filter { n ->
            n.nameAsString == "TagManager" && tagMgrImp != null
        }
        val tagOutputTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString == "TagOutput" &&
                (runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == "$TAG_NETWORK_SERIALIZATION.TagOutput" ||
                    t.scope.map { it.nameAsString == "TagNetworkSerialization" }.orElse(false))
        }
        if (tagMgrImp != null || tagMgrTypes.isNotEmpty() || tagOutputTypes.isNotEmpty()) {
            tagManagerUsed = true
            ensureReloadableServerResourcesTagsMixin()
            actions += {
                for (t in tagMgrTypes) {
                    if (t.findCompilationUnit().orElse(null) === unit) {
                        t.setName("LegacyTagManager")
                        t.removeScope()
                    }
                }
                for (n in tagMgrNames) {
                    if (n.findCompilationUnit().orElse(null) === unit) {
                        n.setName("LegacyTagManager")
                    }
                }
                for (t in tagOutputTypes) {
                    if (t.findCompilationUnit().orElse(null) === unit) {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyTagManager"))
                    }
                }
                if (tagMgrImp != null && tagMgrImp.findCompilationUnit().orElse(null) === unit) {
                    tagMgrImp.setName("$pkg.LegacyTagManager")
                }
            }
        }
    }

    private fun planTagManagerLate(unit: CompilationUnit, late: MutableList<() -> Unit>) {
        if (unit !in tagReloadMixinUnits) return
        val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return
        val fqn = decl.fullyQualifiedName.orElse(null) ?: return
        val method = decl.methods.singleOrNull() ?: return
        val extracted = extractAndThenLambda(method) ?: return
        mixins.retireMainRegistration(project, fqn)
        ensureReloadableServerResourcesTagsMixin()
        tagReloadHookCall = "        $pkg.LegacyTagReloadHook.run(this.registryAccess, this.results);\n"
        late += {
            val bodyClone = extracted.second.clone()
            bodyClone.findAll(FieldAccessExpr::class.java).forEach { fa ->
                if (fa.scope is ThisExpr && fa.nameAsString in setOf("results", "registryAccess")) {
                    fa.replace(NameExpr(fa.nameAsString))
                }
            }
            val retiredImports = setOf(
                "org.spongepowered.asm.mixin.Final",
                "org.spongepowered.asm.mixin.Mixin",
                "org.spongepowered.asm.mixin.Shadow",
                "org.spongepowered.asm.mixin.injection.At",
                "org.spongepowered.asm.mixin.injection.ModifyArg",
                "java.util.function.Consumer",
                TAG_MANAGER,
                "$pkg.LegacyTagManager"
            )
            val keptImports = unit.imports.filter { !it.isAsterisk && it.nameAsString !in retiredImports }
                .map { it.toString().trim() }
            val hookSource = buildString {
                appendLine("// SPDX-License-Identifier: Apache-2.0")
                appendLine("package $pkg;")
                appendLine("import net.minecraft.core.RegistryAccess;")
                appendLine("import java.util.List;")
                keptImports.forEach { appendLine(it) }
                appendLine("public final class LegacyTagReloadHook {")
                appendLine("    private LegacyTagReloadHook() {}")
                appendLine("    public static void run(RegistryAccess registryAccess, List<LegacyTagManager.LoadResult<?>> results) $bodyClone")
                appendLine("}")
            }
            generatedExtras[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyTagReloadHook.java")] = hookSource
            decl.annotations.clear()
            decl.members.clear()
            decl.addMember(StaticJavaParser.parseBodyDeclaration("private ${decl.nameAsString}() {}"))
            unit.imports.clear()
        }
    }

    private fun ensureReloadableServerResourcesTagsMixin(): String {
        val extraInterfaces = reloadableAccessBindings.values.sortedBy { it.fqn }
        val implList = (listOf("$pkg.LegacyTagManagerHolder") + extraInterfaces.map { it.fqn }).joinToString(", ")
        val extraMethods = extraInterfaces.joinToString("\n") { binding ->
            """
                @Override
                public $pkg.LegacyTagManager ${binding.methodName}() {
                    return this.modporter${'$'}getTagManager();
                }
            """.trimIndent().prependIndent("    ")
        }
        val source = buildString {
            appendLine("// SPDX-License-Identifier: Apache-2.0")
            appendLine("package @PACKAGE@;")
            appendLine()
            appendLine("import net.minecraft.core.Registry;")
            appendLine("import net.minecraft.core.RegistryAccess;")
            appendLine("import net.minecraft.server.ReloadableServerResources;")
            appendLine("import org.spongepowered.asm.mixin.Final;")
            appendLine("import org.spongepowered.asm.mixin.Mixin;")
            appendLine("import org.spongepowered.asm.mixin.Shadow;")
            appendLine("import org.spongepowered.asm.mixin.Unique;")
            appendLine("import org.spongepowered.asm.mixin.injection.At;")
            appendLine("import org.spongepowered.asm.mixin.injection.Inject;")
            appendLine("import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;")
            appendLine("import java.util.List;")
            appendLine()
            appendLine("@Mixin(ReloadableServerResources.class)")
            appendLine("public abstract class LegacyReloadableServerResourcesTagsMixin implements $implList {")
            appendLine("    @Shadow @Final private List<Registry.PendingTags<?>> postponedTags;")
            appendLine("    @Shadow @Final private RegistryAccess registryAccess;")
            appendLine("    @Unique private $pkg.LegacyTagManager modporter\$tagManager;")
            appendLine()
            appendLine("    @Override")
            appendLine("    public $pkg.LegacyTagManager modporter\$getTagManager() {")
            appendLine("        if (this.modporter\$tagManager == null) {")
            appendLine("            this.modporter\$tagManager = $pkg.LegacyTagManager.from(this.registryAccess, this.postponedTags);")
            appendLine("            this.modporter\$tagManager.runReloadHooks();")
            appendLine("        }")
            appendLine("        return this.modporter\$tagManager;")
            appendLine("    }")
            if (extraMethods.isNotEmpty()) {
                appendLine()
                appendLine(extraMethods)
            }
            appendLine()
            appendLine("    @Inject(method = \"updateComponentsAndStaticRegistryTags\", at = @At(\"HEAD\"))")
            appendLine("    private void modporter\$runLegacyTagReloadHooks(CallbackInfo ci) {")
            appendLine("        this.modporter\$getTagManager().runReloadHooks();")
            appendLine("    }")
            appendLine("}")
        }
        return mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyReloadableServerResourcesTagsMixin",
                source = source,
                target = RELOADABLE_SERVER_RESOURCES,
                targetSource = "net/minecraft/server/ReloadableServerResources.java",
                targetSourceSha256 = "3a73d4f4ca53626a4723731190ba4d891eb775ff5255eb117cf6aeb9aba4a01f",
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy tag manager",
                loaderOnly = extraInterfaces.any { it.loaderOnly }
            )
        )
    }

    fun generated(): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        val baseDir = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        if (itemPredicatesUsed) {
            val mixinPkg = mixins.packageName(project)
            out[baseDir.resolve("LegacyItemPredicates.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                import net.minecraft.advancements.criterion.DataComponentMatchers;
                import net.minecraft.advancements.criterion.ItemPredicate;
                import net.minecraft.core.component.predicates.DataComponentPredicate;
                import java.util.LinkedHashMap;
                import java.util.Map;

                public final class LegacyItemPredicates {
                    private LegacyItemPredicates() {}

                    public static <T extends DataComponentPredicate> ItemPredicate.Builder withSubPredicate(
                            ItemPredicate.Builder builder,
                            DataComponentPredicate.Type<T> type,
                            T predicate) {
                        DataComponentMatchers current = (($mixinPkg.LegacyItemPredicateBuilderAccessor) (Object) builder).modporter${'$'}components();
                        Map<DataComponentPredicate.Type<?>, DataComponentPredicate> merged = new LinkedHashMap<>(current.partial());
                        merged.put(type, predicate);
                        return builder.withComponents(new DataComponentMatchers(current.exact(), Map.copyOf(merged)));
                    }
                }
            """.trimIndent() + "\n"
        }
        if (unbreakableUsed) {
            out[baseDir.resolve("LegacyUnbreakable.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                import net.minecraft.util.Unit;

                public record LegacyUnbreakable(boolean showInTooltip) {
                    public LegacyUnbreakable withTooltip(boolean showInTooltip) {
                        return new LegacyUnbreakable(showInTooltip);
                    }

                    public static LegacyUnbreakable fromUnit(Unit unit) {
                        return unit == null ? null : new LegacyUnbreakable(true);
                    }

                    public static Unit toUnit(LegacyUnbreakable value) {
                        return value == null ? null : Unit.INSTANCE;
                    }
                }
            """.trimIndent() + "\n"
        }
        if (holderUsed) {
            out[baseDir.resolve("LegacyInteractionResultHolder.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                import net.minecraft.world.InteractionResult;

                public final class LegacyInteractionResultHolder<T> {
                    private final InteractionResult result;
                    private final T object;

                    public LegacyInteractionResultHolder(InteractionResult result, T object) {
                        this.result = result;
                        this.object = object;
                    }

                    public InteractionResult getResult() {
                        return this.result;
                    }

                    public T getObject() {
                        return this.object;
                    }

                    public static <T> LegacyInteractionResultHolder<T> success(T object) {
                        return new LegacyInteractionResultHolder<>(InteractionResult.SUCCESS, object);
                    }

                    public static <T> LegacyInteractionResultHolder<T> consume(T object) {
                        return new LegacyInteractionResultHolder<>(InteractionResult.CONSUME, object);
                    }

                    public static <T> LegacyInteractionResultHolder<T> pass(T object) {
                        return new LegacyInteractionResultHolder<>(InteractionResult.PASS, object);
                    }

                    public static <T> LegacyInteractionResultHolder<T> fail(T object) {
                        return new LegacyInteractionResultHolder<>(InteractionResult.FAIL, object);
                    }

                    public static <T> LegacyInteractionResultHolder<T> sidedSuccess(T object, boolean isClientSide) {
                        return isClientSide ? success(object) : consume(object);
                    }
                }
            """.trimIndent() + "\n"
        }
        if (tagManagerUsed) {
            out[baseDir.resolve("LegacyTagManagerHolder.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                public interface LegacyTagManagerHolder {
                    LegacyTagManager modporter${'$'}getTagManager();
                }
            """.trimIndent() + "\n"
            out[baseDir.resolve("LegacyTagManager.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $pkg;

                import net.minecraft.core.Holder;
                import net.minecraft.core.Registry;
                import net.minecraft.core.RegistryAccess;
                import net.minecraft.resources.Identifier;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.tags.TagKey;
                import net.minecraft.tags.TagLoader;
                import net.minecraft.tags.TagNetworkSerialization;
                import java.util.ArrayList;
                import java.util.Collection;
                import java.util.HashMap;
                import java.util.HashSet;
                import java.util.List;
                import java.util.Map;
                import java.util.Set;

                public final class LegacyTagManager {
                    public record LoadResult<T>(ResourceKey<? extends Registry<T>> key, Map<Identifier, Collection<Holder<T>>> tags) {}

                    @FunctionalInterface
                    public interface TagOutput<T> {
                        void accept(TagKey<T> key, List<Holder<T>> holders);
                    }

                    private final RegistryAccess registryAccess;
                    private final List<LoadResult<?>> results;
                    private boolean reloadHooksRan;

                    public LegacyTagManager(RegistryAccess registryAccess, List<LoadResult<?>> results) {
                        this.registryAccess = registryAccess;
                        this.results = results;
                    }

                    public List<LoadResult<?>> getResult() {
                        return this.results;
                    }

                    public RegistryAccess modporter${'$'}registryAccess() {
                        return this.registryAccess;
                    }

                    public void runReloadHooks() {
                        if (this.reloadHooksRan) {
                            return;
                        }
                        this.reloadHooksRan = true;
                $tagReloadHookCall    }

                    @SuppressWarnings({"unchecked", "rawtypes"})
                    public static LegacyTagManager from(RegistryAccess registryAccess, List<Registry.PendingTags<?>> postponedTags) {
                        List<LoadResult<?>> results = new ArrayList<>();
                        Set<ResourceKey<?>> seen = new HashSet<>();
                        if (postponedTags != null) {
                            for (Registry.PendingTags<?> pending : postponedTags) {
                                ResourceKey key = pending.key();
                                seen.add(key);
                                Map<Identifier, Collection<Holder<Object>>> map = new HashMap<>();
                                pending.contents().forEach((tagKey, holders) -> {
                                    List<Holder<Object>> list = new ArrayList<>();
                                    for (Holder<?> h : holders) {
                                        list.add((Holder<Object>) (Object) h);
                                    }
                                    map.put(tagKey.location(), list);
                                });
                                results.add(new LoadResult(key, map));
                            }
                        }
                        if (registryAccess != null) {
                            registryAccess.registries().forEach(entry -> {
                                if (seen.contains(entry.key())) {
                                    return;
                                }
                                Map<Identifier, Collection<Holder<Object>>> map = new HashMap<>();
                                entry.value().listTags().forEach(named -> {
                                    if (!named.isBound()) {
                                        return;
                                    }
                                    List<Holder<Object>> list = new ArrayList<>();
                                    named.forEach(h -> list.add((Holder<Object>) (Object) h));
                                    map.put(named.key().location(), list);
                                });
                                results.add(new LoadResult(entry.key(), map));
                            });
                        }
                        return new LegacyTagManager(registryAccess, results);
                    }

                    public static <T> void deserializeTagsFromNetwork(
                            ResourceKey<? extends Registry<T>> key,
                            Registry<T> registry,
                            TagNetworkSerialization.NetworkPayload payload,
                            TagOutput<T> output) {
                        Map<TagKey<T>, List<Holder<T>>> loaded = TagLoader.loadTagsFromNetwork(payload, registry);
                        loaded.forEach(output::accept);
                    }
                }
            """.trimIndent() + "\n"
        }
        out.putAll(generatedExtras)
        return out
    }

    private fun unwrapCast(expr: Expression, targetSimpleNames: Set<String>): Pair<String, Expression>? {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        val cast = cur as? CastExpr ?: return null
        val targetName = (cast.type as? ClassOrInterfaceType)?.nameAsString ?: return null
        if (targetName !in targetSimpleNames) return null
        var inner = cast.expression
        while (inner is EnclosedExpr) inner = inner.inner
        if (inner is CastExpr && (inner.type as? ClassOrInterfaceType)?.nameAsString == "Object") {
            inner = inner.expression
            while (inner is EnclosedExpr) inner = inner.inner
        }
        return targetName to inner
    }

    private fun mixinTargets(mixin: AnnotationExpr): List<String> =
        mixin.findAll(ClassExpr::class.java).mapNotNull { ce ->
            runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: ce.type.asString()
        }

    private fun singleStringMember(ann: AnnotationExpr): String? =
        ann.findAll(StringLiteralExpr::class.java).singleOrNull()?.asString()

    companion object {
        private const val CAULDRON_INTERACTION = "net.minecraft.core.cauldron.CauldronInteraction"
        private const val CAULDRON_INTERACTION_MAP = "$CAULDRON_INTERACTION.InteractionMap"
        private const val CAULDRON_DISPATCHER = "$CAULDRON_INTERACTION.Dispatcher"
        private val CAULDRON_STATIC_FIELDS = setOf("EMPTY", "WATER", "LAVA", "POWDER_SNOW")
        private const val FLOAT_PROVIDER_TYPE = "net.minecraft.util.valueproviders.FloatProviderType"
        private const val ITEM_PREDICATE_BUILDER = "net.minecraft.advancements.critereon.ItemPredicate.Builder"
        private const val ITEM_PREDICATE_BUILDER_NEW = "net.minecraft.advancements.criterion.ItemPredicate.Builder"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val CHUNK_PROGRESS_LISTENER = "net.minecraft.server.level.progress.ChunkProgressListener"
        private const val RANDOM_SEQUENCES = "net.minecraft.world.RandomSequences"
        private const val UNBREAKABLE = "net.minecraft.world.item.component.Unbreakable"
        private const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val INTERACTION_RESULT_HOLDER = "net.minecraft.world.InteractionResultHolder"
        private const val TAG_MANAGER = "net.minecraft.tags.TagManager"
        private const val RELOADABLE_SERVER_RESOURCES = "net.minecraft.server.ReloadableServerResources"
        private const val TAG_NETWORK_SERIALIZATION = "net.minecraft.tags.TagNetworkSerialization"

        private val PREDICATE_RENAMES = mapOf(
            "net.minecraft.advancements.critereon.ItemSubPredicates" to "net.minecraft.core.component.predicates.DataComponentPredicates",
            "net.minecraft.advancements.critereon.ItemDamagePredicate" to "net.minecraft.core.component.predicates.DamagePredicate",
            "net.minecraft.advancements.critereon.ItemEnchantmentsPredicate" to "net.minecraft.core.component.predicates.EnchantmentsPredicate",
            "net.minecraft.advancements.critereon.ItemCustomDataPredicate" to "net.minecraft.core.component.predicates.CustomDataPredicate",
            "net.minecraft.advancements.critereon.ItemPotionsPredicate" to "net.minecraft.core.component.predicates.PotionsPredicate",
            "net.minecraft.advancements.criterion.ItemSubPredicates" to "net.minecraft.core.component.predicates.DataComponentPredicates",
            "net.minecraft.advancements.criterion.ItemDamagePredicate" to "net.minecraft.core.component.predicates.DamagePredicate",
            "net.minecraft.advancements.criterion.ItemEnchantmentsPredicate" to "net.minecraft.core.component.predicates.EnchantmentsPredicate",
            "net.minecraft.advancements.criterion.ItemCustomDataPredicate" to "net.minecraft.core.component.predicates.CustomDataPredicate",
            "net.minecraft.advancements.criterion.ItemPotionsPredicate" to "net.minecraft.core.component.predicates.PotionsPredicate"
        )

        val names = listOf(
            CAULDRON_INTERACTION,
            FLOAT_PROVIDER_TYPE,
            "net.minecraft.advancements.critereon.ItemSubPredicates",
            "net.minecraft.advancements.critereon.ItemDamagePredicate",
            "net.minecraft.advancements.critereon.ItemEnchantmentsPredicate",
            "net.minecraft.advancements.critereon.ItemCustomDataPredicate",
            "net.minecraft.advancements.critereon.ItemPotionsPredicate",
            UNBREAKABLE,
            TAG_MANAGER,
            TAG_NETWORK_SERIALIZATION,
            "net.minecraft.world.level.BlockAndTintGetter"
        )
    }
}
