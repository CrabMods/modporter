package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/** Registry resource keys only. The dimension and stem fields intentionally
 * have equal locations on both releases but different generic contracts.
 * Never infer either one from a string, or retarget a runtime ID. */
internal object Forge1192WorldRegistryKeys {
    const val ID = "forge1192-world-registry-key"
    private const val MODERN = "net.minecraft.core.registries.Registries"
    private const val TARGET = "net.minecraft.core.Registry"
    private const val KEY = "net.minecraft.resources.ResourceKey"
    private const val LOCATION = "net.minecraft.resources.ResourceLocation"
    private const val HOLDER = "net.minecraft.core.Holder"
    private const val ACCESS = "net.minecraft.core.RegistryAccess"
    private const val WORLD = "net.minecraft.server.level.ServerLevel"
    private const val SERVER = "net.minecraft.server.MinecraftServer"
    const val LIVE = "forge1192-live-level-stem-owner"
    const val WORLD_DATA = "net.minecraft.world.level.storage.WorldData"
    const val WORLD_GEN = "net.minecraft.world.level.levelgen.WorldGenSettings"
    private const val BIOMES = "net.minecraft.world.level.biome.Biomes"
    private const val PALETTE = "net.minecraft.world.level.chunk.PalettedContainer"
    val paletteOwners = setOf(BIOMES, PALETTE, "net.minecraft.core.IdMap", "java.util.Optional")
    private const val SAVED = "net.minecraft.world.level.saveddata.SavedData"
    private val elements = mapOf(
        "DIMENSION" to "net.minecraft.world.level.Level",
        "DIMENSION_TYPE" to "net.minecraft.world.level.dimension.DimensionType",
        "LEVEL_STEM" to "net.minecraft.world.level.dimension.LevelStem",
        "BIOME" to "net.minecraft.world.level.biome.Biome",
    )
    val owners = elements.values.toSet() + setOf(MODERN, TARGET, KEY, LOCATION, HOLDER, ACCESS, WORLD, SERVER, SAVED, "java.lang.AutoCloseable")
    private val names = owners.map { it.substringAfterLast('.') }.toSet() + setOf("net", "AutoCloseable")

    data class Plan(val text: String, val changes: List<Change>, val reason: String? = null, val line: Int = 1,
                    val mixed: Boolean = false, val palette: Boolean = false)

    fun handles(field: String) = field in elements

    // Annotation names are JavaParser Names, not type or expression nodes.
    // A single-type Registry import also captures @Registry.Nested.
    fun annotationUsesRegistry(unit: CompilationUnit): Boolean =
        unit.findAll(AnnotationExpr::class.java).any { it.nameAsString.substringBefore('.') == "Registry" }

    fun staticCreation(unit: CompilationUnit, field: NameExpr): Boolean {
        val role = elements[field.nameAsString] ?: return false
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return call.arguments.firstOrNull() === field && Scope(unit).creates(call, role)
    }

    private class Scope(val unit: CompilationUnit) {
        fun imported(fqn: String): Boolean {
            val decl = unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == fqn.substringAfterLast('.') }
            return decl != null && !decl.isStatic && decl.nameAsString == fqn
        }

        fun exact(type: Type?, owner: String, arg: String? = null): Boolean {
            val declared = type as? ClassOrInterfaceType ?: return false
            if (declared.nameWithScope != owner.substringAfterLast('.') || !imported(owner)) return false
            if (arg == null) return !declared.typeArguments.isPresent
            return exact(declared.typeArguments.orElse(null)?.singleOrNull(), arg)
        }

        // Only read method parameters and preceding, directly enclosing block
        // declarations. Duplicate names in sibling branches remain unproved.
        fun binding(at: NameExpr): Type? {
            val m = at.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            val name = at.nameAsString
            val params = m.findAll(Parameter::class.java).filter { it.nameAsString == name }
            val locals = m.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
            if (params.size + locals.size != 1 || m.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
            val param = params.singleOrNull()
            if (param != null) return param.type.takeIf { !param.isVarArgs && param.parentNode.orElse(null) === m }
            val local = locals.single()
            val expr = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
            val stmt = expr.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return null
            if (!block.isAncestorOf(at) || !stmt.end.orElseThrow().isBefore(at.begin.orElseThrow())) return null
            return local.type
        }

        fun enclosed(field: FieldAccessExpr): Boolean {
            var at: Node? = field
            while (at != null && at !== unit) {
                when (at) {
                    is ClassOrInterfaceDeclaration -> {
                        if (at.isInterface || at.typeParameters.isNotEmpty()) return false
                        if (at.extendedTypes.isNotEmpty() && !exact(at.extendedTypes.singleOrNull(), SAVED)) return false
                        if (at.implementedTypes.isNotEmpty()) {
                            val base = at.implementedTypes.singleOrNull() ?: return false
                            if (base.nameWithScope != "AutoCloseable" || base.typeArguments.isPresent ||
                                unit.imports.any { it.name.identifier == "AutoCloseable" }) return false
                        }
                    }
                    is ObjectCreationExpr -> if (at.anonymousClassBody.isPresent) return false
                    is TypeDeclaration<*> -> return false
                }
                at = at.parentNode.orElse(null)
            }
            return at === unit
        }

        private fun resultType(call: MethodCallExpr): Type? {
            var value: Expression = call
            val conditional = call.parentNode.orElse(null) as? ConditionalExpr
            if (conditional != null && (conditional.thenExpr === call || conditional.elseExpr === call)) value = conditional
            return when (val parent = value.parentNode.orElse(null)) {
                is VariableDeclarator -> parent.type.takeIf { parent.initializer.orElse(null) === value }
                is AssignExpr -> {
                    val dest = parent.target as? NameExpr ?: return null
                    if (parent.operator == AssignExpr.Operator.ASSIGN && parent.value === value) binding(dest) else null
                }
                else -> null
            }
        }

        private fun simpleCall(call: MethodCallExpr, name: String, arity: Int) =
            call.nameAsString == name && call.arguments.size == arity && !call.typeArguments.isPresent

        private fun location(argument: Expression): Boolean = when (argument) {
            is NameExpr -> exact(binding(argument), LOCATION)
            is ObjectCreationExpr -> !argument.anonymousClassBody.isPresent && argument.arguments.size in 1..2 &&
                !argument.scope.isPresent && exact(argument.type, LOCATION)
            is MethodCallExpr -> {
                val dim = argument.scope.orElse(null) as? MethodCallExpr
                val receiver = dim?.scope?.orElse(null) as? NameExpr
                simpleCall(argument, "location", 0) && dim != null && simpleCall(dim, "dimension", 0) &&
                    receiver != null && exact(binding(receiver), WORLD)
            }
            else -> false
        }

        private fun nativeRegistry(scope: Expression): Boolean {
            if (scope is NameExpr) return exact(binding(scope), ACCESS)
            if (scope !is MethodCallExpr || !simpleCall(scope, "registryAccess", 0)) return false
            val receiver = scope.scope.orElse(null) as? NameExpr ?: return false
            val type = binding(receiver)
            return exact(type, WORLD) || exact(type, SERVER)
        }

        // 1.19.2 keeps the active level stems in WorldGenSettings. The
        // server's RegistryAccess has the dimension type and biome registries
        // but no level-stem registry. A bare RegistryAccess may belong to an
        // unrelated data pack or a server; never invent a server for it.
        fun liveStem(call: MethodCallExpr): MethodCallExpr? {
            if (!simpleCall(call, "registryOrThrow", 1)) return null
            val access = call.scope.orElse(null) as? MethodCallExpr ?: return null
            if (!simpleCall(access, "registryAccess", 0)) return null
            val receiver = access.scope.orElse(null) as? NameExpr ?: return null
            val type = binding(receiver)
            val server: Expression = when {
                exact(type, WORLD) -> MethodCallExpr(receiver.clone(), "getServer")
                exact(type, SERVER) -> receiver.clone()
                else -> return null
            }
            if (call.comment.isPresent || call.allContainedComments.isNotEmpty() ||
                call.tokenRange.orElseThrow().any { it.category.isComment }) return null
            val data = MethodCallExpr(server, "getWorldData")
            return MethodCallExpr(MethodCallExpr(data, "worldGenSettings"), "dimensions")
        }

        // Registry#getHolderOrThrow returns Holder.Reference<T> on the source,
        // Holder<T> on the target. Do not cast the result, consult a second
        // registry or catch a failed lookup. Only widen a local whose complete
        // set of consumers has been proved to require no Reference operations.
        private fun local(method: MethodDeclaration, v: VariableDeclarator): Boolean {
            val decl = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
            val stmt = decl.parentNode.orElse(null) as? ExpressionStmt ?: return false
            return decl.annotations.isEmpty() && decl.variables.singleOrNull() === v && stmt.parentNode.orElse(null) === method.body.orElse(null)
        }

        private fun baseSink(method: MethodDeclaration, value: VariableDeclarator, role: String): Boolean {
            val use = method.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == value.nameAsString }
                ?: return false
            if (binding(use) !== value.type) return false
            // JavaParser can parse a bare or dotted method-reference receiver
            // as a type. Do not mistake that second use for an absent NameExpr.
            if (method.findAll(MethodReferenceExpr::class.java).any { ref ->
                    val scope = ref.scope as? TypeExpr ?: return@any false
                    var root = scope.type as? ClassOrInterfaceType ?: return@any false
                    while (root.scope.isPresent) root = root.scope.get()
                    root.nameAsString == value.nameAsString
                }) return false
            return when (val parent = use.parentNode.orElse(null)) {
                is ReturnStmt -> parent.parentNode.orElse(null) === method.body.orElse(null) &&
                    parent.expression.orElse(null) === use && exact(method.type, HOLDER, role)
                is VariableDeclarator -> local(method, parent) && parent.initializer.orElse(null) === use &&
                    exact(parent.type, HOLDER, role)
                else -> false
            }
        }

        // A palette uses its default at three base-Holder consumers. The
        // constructor type is fixed by IdMap<Holder<Biome>> AND its target;
        // the conditional is assigned to Holder<Biome>. Optional.orElse
        // changes its erased checkcast on the target, but both arms remain
        // the same native results. Never synthesize or reorder a lookup.
        val paletteKeys = mutableListOf<FieldAccessExpr>()

        private fun paletteConsumers(
            method: MethodDeclaration, registry: VariableDeclarator, value: VariableDeclarator,
            lookup: MethodCallExpr, fields: List<FieldAccessExpr>,
        ): Boolean {
            val biome = elements.getValue("BIOME")
            if (fields.any { it.nameAsString != "BIOME" } || !imported(PALETTE) || !imported(KEY)) return false
            val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            if (host.parentNode.orElse(null) !== unit || host.isInterface || host.extendedTypes.isNotEmpty() ||
                host.implementedTypes.isNotEmpty() || host.typeParameters.isNotEmpty()) return false
            val names = setOf("Biomes", "PalettedContainer")
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
                unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
                unit.findAll(Parameter::class.java).any { it.nameAsString in names } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
                unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in names }) return false

            // Require every occurrence to be accounted for, even a name
            // parsed as a type scope in a method reference.
            val ids = method.findAll(SimpleName::class.java)
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == value.nameAsString }
            if (uses.size != 3 || uses.any { binding(it) !== value.type } ||
                ids.count { it.identifier == value.nameAsString } != 4 ||
                ids.count { it.identifier == registry.nameAsString } != 4) return false
            fun readsRegistry(call: MethodCallExpr): Boolean {
                val receiver = call.scope.orElse(null) as? NameExpr ?: return false
                return binding(receiver) === registry.type
            }
            when (val key = lookup.arguments.single()) {
                is NameExpr -> if (!exact(binding(key), KEY, biome)) return false
                is FieldAccessExpr -> if (!imported(BIOMES) || key.nameAsString != "PLAINS" ||
                    (key.scope as? NameExpr)?.nameAsString != "Biomes" || key.typeArguments.isPresent) return false
                else -> return false
            }

            val seed = uses.singleOrNull { it.parentNode.orElse(null) is ObjectCreationExpr } ?: return false
            val create = seed.parentNode.orElseThrow() as ObjectCreationExpr
            if (create.arguments.size != 3 || create.arguments[1] !== seed || create.scope.isPresent ||
                create.typeArguments.isPresent || create.anonymousClassBody.isPresent ||
                create.type.nameWithScope != "PalettedContainer" || create.type.typeArguments.orElse(null)?.isEmpty() != true) return false
            val map = create.arguments[0] as? MethodCallExpr ?: return false
            if (!simpleCall(map, "asHolderIdMap", 0) || !readsRegistry(map)) return false
            val strategy = create.arguments[2] as? FieldAccessExpr ?: return false
            val owner = strategy.scope as? FieldAccessExpr ?: return false
            if (strategy.nameAsString != "SECTION_BIOMES" || owner.nameAsString != "Strategy" ||
                (owner.scope as? NameExpr)?.nameAsString != "PalettedContainer" ||
                strategy.typeArguments.isPresent || owner.typeArguments.isPresent) return false
            val palette = create.parentNode.orElse(null) as? VariableDeclarator ?: return false
            val target = palette.type as? ClassOrInterfaceType ?: return false
            if (!local(method, palette) || palette.initializer.orElse(null) !== create ||
                target.nameWithScope != "PalettedContainer" ||
                !exact(target.typeArguments.orElse(null)?.singleOrNull(), HOLDER, biome)) return false

            val direct = uses.singleOrNull { it.parentNode.orElse(null) is ConditionalExpr } ?: return false
            val conditional = direct.parentNode.orElseThrow() as ConditionalExpr
            val sink = conditional.parentNode.orElse(null) as? VariableDeclarator ?: return false
            if (!local(method, sink) || sink.initializer.orElse(null) !== conditional ||
                !exact(sink.type, HOLDER, biome)) return false
            val opposite = when {
                conditional.thenExpr === direct -> conditional.elseExpr
                conditional.elseExpr === direct -> conditional.thenExpr
                else -> return false
            }
            val fallback = opposite as? MethodCallExpr ?: return false
            if (!simpleCall(fallback, "orElse", 1) || uses.none { it === fallback.arguments[0] }) return false
            val read = fallback.scope.orElse(null) as? MethodCallExpr ?: return false
            if (!simpleCall(read, "getHolder", 1) || !readsRegistry(read)) return false
            val key = read.arguments[0] as? MethodCallExpr ?: return false
            if (!simpleCall(key, "create", 2) || (key.scope.orElse(null) as? NameExpr)?.nameAsString != "ResourceKey" ||
                !location(key.arguments[1])) return false
            val field = fields.singleOrNull { it === key.arguments[0] } ?: return false
            if (!enclosed(field)) return false
            paletteKeys += field
            return true
        }

        fun holderLocals(fields: List<FieldAccessExpr>): List<ClassOrInterfaceType>? {
            val reads = fields.mapNotNull { field ->
                val owner = field.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                if (!simpleCall(owner, "registryOrThrow", 1)) return@mapNotNull null
                owner to elements.getValue(field.nameAsString)
            }
            if (reads.isEmpty()) return emptyList()
            val edits = mutableListOf<ClassOrInterfaceType>()
            for (lookup in unit.findAll(MethodCallExpr::class.java)) {
                if (lookup.nameAsString != "getHolderOrThrow") continue
                val method = lookup.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val same = reads.filter { it.first.findAncestor(MethodDeclaration::class.java).orElse(null) === method }
                if (same.isEmpty() || same.any { exact(resultType(lookup), HOLDER, it.second) }) continue
                if (!simpleCall(lookup, "getHolderOrThrow", 1)) return null
                val receiver = lookup.scope.orElse(null) as? NameExpr ?: return null
                val registry = binding(receiver)?.parentNode?.orElse(null) as? VariableDeclarator ?: return null
                val role = same.singleOrNull { it.first === registry.initializer.orElse(null) }?.second ?: return null
                val key = lookup.arguments.single()
                val value = lookup.parentNode.orElse(null) as? VariableDeclarator ?: return null
                val type = value.type as? ClassOrInterfaceType ?: return null
                if (!local(method, registry) || !exact(registry.type, TARGET, role) ||
                    !local(method, value) || value.initializer.orElse(null) !== lookup ||
                    type.nameAsString != "Reference" || !exact(type.scope.orElse(null), HOLDER) ||
                    !exact(type.typeArguments.orElse(null)?.singleOrNull(), role) ||
                    type.tokenRange.orElseThrow().toString() != "Holder.Reference<${role.substringAfterLast('.')}>") return null
                val single = key is NameExpr && exact(binding(key), KEY, role) &&
                    method.findAll(NameExpr::class.java).count { it.nameAsString == registry.nameAsString } == 1 &&
                    baseSink(method, value, role)
                if (!single && !paletteConsumers(method, registry, value, lookup, fields)) return null
                edits += type
            }
            return edits
        }

        // Only a direct method-body return can use the enclosing method's
        // declared result. A nested lambda can have a different target type.
        private fun createResult(call: MethodCallExpr): Type? {
            val statement = call.parentNode.orElse(null) as? ReturnStmt ?: return resultType(call)
            if (statement.expression.orElse(null) !== call) return null
            val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
            val method = block.parentNode.orElse(null) as? MethodDeclaration ?: return null
            if (method.body.orElse(null) !== block || method.typeParameters.isNotEmpty()) return null
            return method.type
        }

        fun creates(call: MethodCallExpr, role: String): Boolean =
            simpleCall(call, "create", 2) && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "ResourceKey" &&
                imported(KEY) && exact(createResult(call), KEY, role) && location(call.arguments[1])

        fun prove(field: FieldAccessExpr): Boolean {
            val role = elements[field.nameAsString] ?: return false
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (!enclosed(field) || call.arguments.firstOrNull() !== field) return false
            val scope = call.scope.orElse(null) ?: return false
            if (call.nameAsString == "create") return creates(call, role)
            if (field.nameAsString == "DIMENSION" || !simpleCall(call, "registryOrThrow", 1) ||
                !nativeRegistry(scope)) return false
            if (field.nameAsString == "LEVEL_STEM" && liveStem(call) == null) return false
            if (exact(resultType(call), TARGET, role)) return true
            val lookup = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (lookup.scope.orElse(null) !== call) return false
            if (simpleCall(lookup, "getHolderOrThrow", 1)) return exact(resultType(lookup), HOLDER, role)
            val key = lookup.arguments.singleOrNull() as? NameExpr ?: return false
            return simpleCall(lookup, "get", 1) && exact(binding(key), KEY, role)
        }
    }

    fun stage(
        unit: CompilationUnit, file: Path, before: String,
        proveBiomeFields: (Int) -> Boolean = { false },
    ): Plan? {
        val scope = Scope(unit)
        val simple = scope.imported(MODERN)
        val fields = unit.findAll(FieldAccessExpr::class.java).filter {
            (simple && it.scope is NameExpr && it.scope.toString() == "Registries") ||
                it.scope.toString() == MODERN
        }
        val first = fields.firstOrNull { it.nameAsString in elements } ?: return null
        fun hold(why: String, at: FieldAccessExpr = first, mixed: Boolean = false) =
            Plan(before, emptyList(), why, at.begin.map { it.line }.orElse(1), mixed)
        if ("\\u" in before || unit.imports.any { it.isStatic || it.isAsterisk ||
                it.name.identifier in names && it.nameAsString !in owners } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in names })
            return hold("World key owner is shadowed, mixed into, escaped or ambiguously imported")
        val brief = fields.count { it.scope is NameExpr }
        val preserveName = brief != 0 && !scope.imported(TARGET) && annotationUsesRegistry(unit)
        if (unit.findAll(NameExpr::class.java).count { it.nameAsString == "Registries" } != brief ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Registries" } ||
            !scope.imported(TARGET) && brief != 0 && (unit.findAll(NameExpr::class.java).any { it.nameAsString == "Registry" } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Registry" }))
            return hold("Unaccounted registry binding in a world-key consumer")
        val other = fields.firstOrNull { it.nameAsString !in elements }
        if (other != null) return hold("Other registry consumers share this world-key unit; keep the file intact", other, true)
        // TagKey.create has a different result contract from ResourceKey.create.
        // Only a complete, independently bound set of biome tag fields can
        // use it; it cannot excuse an unrelated lookup in the same unit.
        val biomeFields = !preserveName && brief == fields.size && fields.all { field ->
            val call = field.parentNode.orElse(null) as? MethodCallExpr
            field.nameAsString == "BIOME" && scope.enclosed(field) && call?.nameAsString == "create" &&
                (call.scope.orElse(null) as? NameExpr)?.nameAsString == "TagKey" &&
                call.arguments.firstOrNull() === field
        } && proveBiomeFields(fields.size)
        val holders = scope.holderLocals(fields)
        for (field in fields) if (!biomeFields && !scope.prove(field) && scope.paletteKeys.none { it === field })
            return hold("World key requires its exact typed create or native registry lookup context", field)
        if (holders == null)
            return hold("World holder result requires a closed native lookup and a proven base Holder consumer")
        LexicalPreservingPrinter.setup(unit)
        val localChanges = holders.map { type ->
            val line = type.begin.orElseThrow().line
            val old = type.toString()
            val base = ClassOrInterfaceType(null, "Holder")
            base.setTypeArguments(type.typeArguments.orElseThrow().single().clone())
            if (!type.replace(base)) return hold("Detached holder type")
            Change(file, line, "Keep the native holder lookup at its existing Holder consumer type",
                old, base.toString(), Confidence.HIGH, ID)
        }
        val changes = fields.map { field ->
            val call = field.parentNode.orElseThrow() as MethodCallExpr
            if (field.nameAsString == "LEVEL_STEM" && call.nameAsString == "registryOrThrow") {
                val replacement = scope.liveStem(call) ?: return hold("Unproved live level-stem owner", field)
                val line = call.begin.orElseThrow().line
                val old = call.toString()
                if (!call.replace(replacement)) return hold("Detached level-stem query", field)
                return@map Change(file, line, "Read the active dimension registry from native world-generation settings",
                    old, replacement.toString(), Confidence.HIGH, LIVE)
            }
            val old = field.toString()
            val line = field.begin.orElseThrow().line
            val targetScope: Expression = if (field.scope is NameExpr && !preserveName) NameExpr("Registry")
                else FieldAccessExpr(FieldAccessExpr(NameExpr("net"), "minecraft"), "core").let { FieldAccessExpr(it, "Registry") }
            field.setScope(targetScope)
            field.setName(field.nameAsString + "_REGISTRY")
            Change(file, line, "Preserve the typed native world registry key", old, field.toString(), Confidence.HIGH, ID)
        }
        if (simple) {
            val old = unit.imports.single { it.nameAsString == MODERN }
            if (brief == 0 || preserveName || scope.imported(TARGET) || changes.none { it.ruleId == ID && it.before.startsWith("Registries.") })
                old.remove() else old.setName(TARGET)
        }
        val output = LexicalPreservingPrinter.print(unit)
        if (localChanges.isNotEmpty()) {
            // A local declarator and its containing statement can retain
            // different lexical type tokens. Check the actual printed tree.
            val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
                .parse(output)
            if (!parsed.isSuccessful || parsed.result.orElse(null) != unit)
                return hold("Could not preserve the exact world holder declaration")
        }
        return Plan(output, changes + localChanges, palette = scope.paletteKeys.isNotEmpty())
    }

    // Mixins and local overrides can independently change either dispatch
    // path. A selector assembled at runtime is not evidence of disjointness.
    fun liveConflict(unit: CompilationUnit): Boolean {
        val slots = setOf("registryAccess", "getServer", "getWorldData", "worldGenSettings", "dimensions",
            "registryOrThrow", "m_7654_", "m_129910_", "m_5961_", "m_204655_", "m_175515_", "m_206579_", "m_5962_")
        if (unit.findAll(MethodDeclaration::class.java).any {
                it.nameAsString.substringAfterLast('$') in slots && it.parameters.size <= 1
            }) return true
        if (unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "Mixin" }) return false
        val exact = Regex("""(?:L[A-Za-z0-9_$/]+;)?([A-Za-z_$][A-Za-z0-9_$]*)(?:\([^)]*\).+)?""")
        return unit.findAll(MemberValuePair::class.java).any { pair ->
            if (pair.nameAsString in setOf("aliases", "prefix")) return@any true
            if (pair.nameAsString !in setOf("method", "target")) return@any false
            val selector = (pair.value as? StringLiteralExpr)?.asString() ?: return@any true
            val member = exact.matchEntire(selector)?.groupValues?.get(1) ?: return@any true
            member in slots || member.startsWith("m_")
        }
    }
}
