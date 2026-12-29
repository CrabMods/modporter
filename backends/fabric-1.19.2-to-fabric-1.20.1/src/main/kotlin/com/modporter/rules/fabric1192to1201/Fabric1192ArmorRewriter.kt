package com.modporter.rules.fabric1192to1201

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SwitchExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** The armor enum has a different order from the equipment slots. Keep indexing by the original slot. */
internal object Fabric1192ArmorRewriter {
    private const val RULE = "fabric1192.armor-type"
    private const val ITEM = "net.minecraft.item.ArmorItem"
    private const val MATERIAL = "net.minecraft.item.ArmorMaterial"
    private const val SLOT = "net.minecraft.entity.EquipmentSlot"
    private const val TYPE = "net.minecraft.item.ArmorItem\$Type"
    private const val SLOT_DESC = "Lnet/minecraft/entity/EquipmentSlot;"
    private const val TYPE_DESC = "Lnet/minecraft/item/ArmorItem\$Type;"
    private val slots = mapOf("HEAD" to "HELMET", "CHEST" to "CHESTPLATE", "LEGS" to "LEGGINGS", "FEET" to "BOOTS")
    private val overrides = mapOf("getDurability" to "getDurability", "getProtectionAmount" to "getProtection")

    private fun verifiedPair(sdk: Fabric1192SdkContext): Boolean {
        val old = sdk.sourceIndex ?: return false
        val new = sdk.targetIndex ?: return false
        fun constructor(type: String) = "(Lnet/minecraft/item/ArmorMaterial;${type}Lnet/minecraft/item/Item\$Settings;)V"
        return constructor(SLOT_DESC) in old.getConstructorSignatures(ITEM) &&
            constructor(TYPE_DESC) in new.getConstructorSignatures(ITEM) &&
            new.hasMethod(TYPE, "getEquipmentSlot", "()$SLOT_DESC") &&
            old.hasMethod(SLOT, "getEntitySlotId", "()I") && new.hasMethod(SLOT, "getEntitySlotId", "()I") &&
            overrides.all { (from, to) ->
                old.hasMethod(MATERIAL, from, "($SLOT_DESC)I") && new.hasMethod(MATERIAL, to, "($TYPE_DESC)I")
            } && slots.all { (slot, type) ->
                old.getFieldDescriptor(SLOT, slot) == SLOT_DESC && new.getFieldDescriptor(TYPE, type) == TYPE_DESC
            }
    }

    fun rewriteProject(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        solver: TypeSolver?,
        sdk: Fabric1192SdkContext,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        modified: MutableSet<Path>,
    ) {
        val resolvers = parsed.mapValues { (_, cu) ->
            Fabric1192AstResolver(cu, allTypes, typeSolver = solver, symbolSolverActive = solver != null)
        }
        val edits = mutableListOf<() -> Unit>()
        val forwarding = mutableMapOf<String, Pair<Path, Node>>()
        val materials = mutableSetOf<String>()
        val instantiated = mutableSetOf<String>()
        val initialRefusals = refusals.size
        val verified by lazy { verifiedPair(sdk) }
        fun reject(file: Path, node: Node, reason: String) {
            refusals.add(RuleRefusal(RULE, file, node.begin.map { it.line }.orElse(1), "[NON_LOSSLESS_FEATURE] $reason"))
        }
        fun stage(file: Path, node: Node, description: String, edit: () -> Unit) {
            if (!verified) {
                reject(file, node, "Cannot verify armor slot and type signatures in the paired SDKs.")
                return
            }
            edits.add {
                val before = node.toString()
                edit()
                modified.add(file)
                changes.add(Change(file, node.begin.map { it.line }.orElse(1), description, before, node.toString(), Confidence.HIGH, RULE))
                accepted.add(RULE)
            }
        }

        // Resolve each edge in its declaring compilation unit. An ancestor's imports
        // need not be visible in the consumer or in an overriding subclass.
        val parents = mutableMapOf<String, Set<String>>()
        for ((file, cu) in parsed) {
            val resolver = resolvers.getValue(file)
            for (decl in cu.findAll(TypeDeclaration::class.java)) {
                val bases = when (decl) {
                    is ClassOrInterfaceDeclaration -> decl.extendedTypes + decl.implementedTypes
                    is EnumDeclaration -> decl.implementedTypes
                    is RecordDeclaration -> decl.implementedTypes
                    else -> continue
                }
                parents[resolver.typeDeclFqn(decl)] = bases.mapNotNull(resolver::resolveTypeFqn).toSet()
            }
        }
        val external = mutableMapOf<String, Boolean>()
        fun materialBase(name: String): Boolean = name == MATERIAL || name in materials ||
            name !in parents && external.getOrPut(name) { sdk.sourceIndex?.isStrictSubtype(name, MATERIAL) == true }
        do {
            val grew = materials.addAll(parents.filterValues { it.any(::materialBase) }.keys)
        } while (grew)

        for ((file, cu) in parsed) {
            val resolver = resolvers.getValue(file)
            for (expr in cu.findAll(ObjectCreationExpr::class.java)) {
                if (expr.anonymousClassBody.isPresent && resolver.resolveTypeFqn(expr.type)?.let(::materialBase) == true) {
                    reject(file, expr, "Anonymous ArmorMaterial implementations require independent override verification.")
                }
            }
            for (decl in cu.findAll(TypeDeclaration::class.java)) {
                val owner = resolver.typeDeclFqn(decl)
                if (owner in materials && (decl !is ClassOrInterfaceDeclaration || decl.isInterface ||
                        decl.extendedTypes.isNotEmpty() || decl.implementedTypes.size != 1 ||
                        resolver.resolveTypeFqn(decl.implementedTypes.single()) != MATERIAL)) {
                    reject(file, decl, "Only direct, named ArmorMaterial classes with local overrides are supported.")
                    continue
                }
                if (decl !is ClassOrInterfaceDeclaration) continue
                if (owner in materials) {
                    for ((oldName, newName) in overrides) {
                        val methods = decl.getMethodsByName(oldName)
                        if (methods.isEmpty()) {
                            val migrated = decl.getMethodsByName(newName).singleOrNull()
                            val parameter = migrated?.parameters?.singleOrNull()
                            if (parameter == null || resolver.resolveTypeFqn(parameter.type) != "$ITEM.Type") {
                                reject(file, decl, "Missing local ArmorMaterial.$oldName override.")
                            }
                            continue
                        }
                        val method = methods.singleOrNull()
                        if (method == null) {
                            reject(file, decl, "Ambiguous ArmorMaterial.$oldName overloads.")
                            continue
                        }
                        val param = method.parameters.singleOrNull()
                        if (param != null && resolver.resolveTypeFqn(param.type) == "$ITEM.Type") continue
                        val body = method.body.orElse(null)
                        if (param == null || resolver.resolveTypeFqn(param.type) != SLOT || param.isVarArgs ||
                            !method.isPublic || method.isStatic || method.type.asString() != "int" || body == null ||
                            newName != oldName && decl.getMethodsByName(newName).isNotEmpty()
                        ) {
                            reject(file, method, "Unproven or conflicting ArmorMaterial.$oldName signature.")
                            continue
                        }
                        val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }
                        val proven = uses.all { use ->
                            resolver.findEnclosingType(use) === decl && when (val parent = use.parentNode.orElse(null)) {
                                is MethodCallExpr -> parent.scope.orElse(null) === use &&
                                    parent.nameAsString == "getEntitySlotId" && parent.arguments.isEmpty()
                                is SwitchExpr -> parent.selector === use
                                is SwitchStmt -> parent.selector === use
                                else -> false
                            }
                        }
                        if (!proven || body.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) {
                            reject(file, method, "Only direct EquipmentSlot indexing or switch selectors are supported.")
                            continue
                        }
                        stage(file, method, "Migrate ArmorMaterial.$oldName preserving the equipment slot") {
                            method.setName(newName)
                            param.setType(resolver.buildQualifiedType("$ITEM.Type", param.type.asClassOrInterfaceType()))
                            uses.forEach { it.replace(MethodCallExpr(it.clone(), "getEquipmentSlot")) }
                        }
                    }
                }
                if (decl.extendedTypes.none { resolver.resolveTypeFqn(it) == ITEM }) continue
                val ctor = decl.constructors.singleOrNull()
                val params = ctor?.parameters
                val call = ctor?.body?.statements?.singleOrNull() as? ExplicitConstructorInvocationStmt
                if (params?.size == 3 && resolver.resolveTypeFqn(params[1].type) == "$ITEM.Type") continue
                if (ctor == null || params == null || params.size != 3 || params.any { it.isVarArgs } ||
                    resolver.resolveTypeFqn(params[0].type) != MATERIAL || resolver.resolveTypeFqn(params[1].type) != SLOT ||
                    resolver.resolveTypeFqn(params[2].type) != "net.minecraft.item.Item.Settings" ||
                    call == null || call.isThis || call.arguments.size != 3 ||
                    call.arguments.indices.any { (call.arguments[it] as? NameExpr)?.nameAsString != params[it].nameAsString }
                ) {
                    reject(file, decl, "ArmorItem subclass needs a single, direct slot-forwarding constructor.")
                    continue
                }
                forwarding[resolver.typeDeclFqn(decl)] = file to ctor
                stage(file, params[1], "Forward ArmorItem.Type to the armor constructor") {
                    params[1].setType(resolver.buildQualifiedType("$ITEM.Type", params[1].type.asClassOrInterfaceType()))
                }
            }
        }

        for ((file, cu) in parsed) {
            val resolver = resolvers.getValue(file)
            fun materialOwner(owner: String?) = owner == MATERIAL || owner in materials
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in overrides || call.arguments.size != 1) continue
                val receiver = call.scope.orElse(null)
                val owner = if (receiver != null) resolver.resolveExprType(receiver)
                    else resolver.findEnclosingType(call)?.let(resolver::typeDeclFqn)
                if (materialOwner(owner) && resolver.resolveExprType(call.arguments[0]) != "$ITEM.Type") {
                    reject(file, call, "Direct armor material calls require independent argument verification.")
                }
            }
            for (expr in cu.findAll(ObjectCreationExpr::class.java)) {
                val owner = resolver.resolveTypeFqn(expr.type) ?: continue
                if (owner != ITEM && owner !in forwarding) continue
                val arg = expr.arguments.getOrNull(1) as? FieldAccessExpr
                val scope = arg?.let { resolver.resolveStaticTypeExpr(it.scope) }
                if (scope == "$ITEM.Type") continue
                val mapped = arg?.let { slots[it.nameAsString] }
                if (expr.arguments.size != 3 || arg == null || scope != SLOT || mapped == null ||
                    arg.comment.isPresent || arg.allContainedComments.isNotEmpty() ||
                    arg.tokenRange.map { tokens -> tokens.any { it.category.isComment } }.orElse(false) ||
                    resolver.hasLocalOrParamNamed(arg, "net") || resolver.resolveUnqualifiedType("net", arg) != null
                ) {
                    reject(file, expr, "Armor construction requires a verified, literal armor EquipmentSlot constant.")
                    continue
                }
                instantiated.add(owner)
                stage(file, expr, "Map EquipmentSlot.${arg.nameAsString} to ArmorItem.Type.$mapped") {
                    expr.setArgument(1, resolver.buildQualifiedExpr("$ITEM.Type.$mapped"))
                }
            }
            for (ref in cu.findAll(MethodReferenceExpr::class.java)) {
                val owner = resolver.resolveStaticTypeExpr(ref.scope)
                if (ref.identifier == "new" && (owner == ITEM || owner in forwarding)) {
                    reject(file, ref, "Cannot prove the slot passed by an armor constructor reference.")
                }
                if (ref.identifier in overrides && materialOwner(owner ?: resolver.resolveExprType(ref.scope))) {
                    reject(file, ref, "An armor material method reference needs a verified target type.")
                }
            }
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (decl.extendedTypes.any { resolver.resolveTypeFqn(it) in forwarding }) {
                    reject(file, decl, "Indirect armor subclass constructors need independent verification.")
                }
            }
        }
        for ((owner, site) in forwarding) {
            if (owner !in instantiated) reject(site.first, site.second, "No proven armor construction site for $owner.")
        }
        if (refusals.size == initialRefusals) edits.forEach { it() }
    }
}
