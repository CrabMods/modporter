// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.IdentityHashMap

/** Bind procedural GeoModel overrides to the audited GeckoLib 5 entity renderer bone callback. */
internal class Neo2612GeckoLibPoses(private val project: Path, units: Collection<CompilationUnit>) {
    private val packageName by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gecko" }
    private val modelType get() = "$packageName.LegacyGeckoEntityModel"
    private val typeClaims = IdentityHashMap<ClassOrInterfaceType, String>()
    private val entityReads = IdentityHashMap<MethodCallExpr, Boolean>()
    private val edits = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    init {
        val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val directModels = classes.mapNotNull { owner ->
            val base = owner.extendedTypes.singleOrNull()?.takeIf { qualifiedName(it) == MODEL } ?: return@mapNotNull null
            val arguments = base.typeArguments.orElse(null) ?: return@mapNotNull null
            val actor = arguments.singleOrNull()?.asString() ?: return@mapNotNull null
            val override = owner.getMethodsByName(POSE).singleOrNull()?.takeIf(::isPoseMethod) ?: return@mapNotNull null
            val bounds = owner.typeParameters.singleOrNull { it.nameAsString == actor }?.typeBound ?: return@mapNotNull null
            val living = bounds.any { bound ->
                runCatching { bound.resolve().asReferenceType().let { type ->
                    type.qualifiedName == LIVING || type.allAncestors.any { it.qualifiedName == LIVING }
                } }.getOrDefault(false)
            }
            if (!living || override.getParameter(0).typeAsString != actor) return@mapNotNull null
            owner to base
        }
        for ((model, base) in directModels) {
            val name = model.fullyQualifiedName.orElseThrow()
            val family = classes.filter { it === model || runCatching {
                it.resolve().allAncestors.any { ancestor -> ancestor.qualifiedName == name }
            }.getOrDefault(false) }
            val familyNames = family.mapNotNullTo(hashSetOf()) { it.fullyQualifiedName.orElse(null) }
            val renderers = classes.filter { renderedModels(it).any { modelName -> modelName in familyNames } }
            if (renderers.isEmpty()) continue
            require(renderers.all { it.methods.none { method -> method.nameAsString == "adjustModelBonesForRender" } }) {
                "Procedural GeckoLib model $name needs an available post-animation bone hook"
            }
            claim(base, "$modelType<${base.typeArguments.orElseThrow().single()}>")
            for (member in family) planModel(member)
            for (renderer in renderers) edit(renderer.findCompilationUnit().orElseThrow()) {
                // GeckoLib injects GeoRenderState into EntityRenderState at runtime, after compilation.
                renderer.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override
                    public void adjustModelBonesForRender(com.geckolib.renderer.base.RenderPassInfo pass,
                            com.geckolib.renderer.base.BoneSnapshots bones) {
                        super.adjustModelBonesForRender(pass, bones);
                        (($modelType<?>) getGeoModel()).modporterAnimate(pass.renderState(), bones);
                    }
                """.trimIndent()))
            }
        }
    }

    private fun renderedModels(renderer: ClassOrInterfaceDeclaration): Set<String> {
        if (qualifiedName(renderer.extendedTypes.singleOrNull()) != RENDERER) return emptySet()
        return renderer.constructors.mapNotNullTo(linkedSetOf()) { constructor ->
            val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (invocation == null || invocation.isThis || invocation.arguments.size != 2) return@mapNotNullTo null
            val model = invocation.getArgument(1) as? ObjectCreationExpr ?: return@mapNotNullTo null
            qualifiedName(model.type)
        }
    }

    private fun isPoseMethod(method: MethodDeclaration): Boolean =
        !method.isStatic && method.parameters.size == 3 && method.getParameter(1).typeAsString == "long" &&
            qualifiedName(method.getParameter(2).type as? ClassOrInterfaceType) == ANIMATION_STATE

    private fun planModel(owner: ClassOrInterfaceDeclaration) {
        val unit = owner.findCompilationUnit().orElseThrow()
        for (method in owner.methods.filter(::isPoseMethod)) {
            val entity = method.getParameter(0)
            val state = method.getParameter(2)
            val body = method.body.orElseThrow()
            require(entity.type is ClassOrInterfaceType && state.type is ClassOrInterfaceType) {
                "Procedural GeckoLib callback needs typed entity and animation parameters: ${method.declarationAsString}"
            }
            val methods = owner.resolve().allMethods.map { it.declaration }
                .filter { declaration ->
                    declaration.numberOfParams == 3 && declaration.getParam(1).type.describe() == "long" &&
                        declaration.getParam(2).type.erasure().describe() == ANIMATION_STATE
                }.mapTo(hashSetOf()) { it.name }
            methods += POSE
            for (reference in body.findAll(NameExpr::class.java)) {
                val name = reference.nameAsString
                if (name != entity.nameAsString && name != state.nameAsString) continue
                val call = reference.parentNode.orElse(null) as? MethodCallExpr
                require(call != null) { "Procedural GeckoLib state escapes its render callback: $reference" }
                if (call.scope.orElse(null) !== reference) {
                    val position = if (name == entity.nameAsString) 0 else 2
                    require(call.arguments.size == 3 && call.getArgument(position) === reference && call.nameAsString in methods) {
                        "Procedural GeckoLib state escapes through an unbound invocation: $call"
                    }
                } else if (name == entity.nameAsString) {
                    val partial = call.arguments.singleOrNull() as? MethodCallExpr
                    require(call.arguments.isEmpty() && call.nameAsString in setOf("onGround", "isInWaterOrBubble") ||
                        call.nameAsString == "getViewXRot" && partial?.nameAsString == "getPartialTick" &&
                        partial.scope.orElse(null)?.toString() == state.nameAsString && partial.arguments.isEmpty()) {
                        "Procedural GeckoLib entity read is unavailable in the render snapshot: $call"
                    }
                    if (call.nameAsString == "isInWaterOrBubble") require(
                        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ENTITY
                    ) { "The procedural water check does not use the legacy Entity predicate: $call" }
                    entityReads[call] = true
                } else {
                    val ticket = call.arguments.singleOrNull() as? FieldAccessExpr
                    if (call.nameAsString == "getData" && ticket?.nameAsString == "ENTITY_MODEL_DATA" &&
                        runCatching { ticket.resolve().asField().declaringType().qualifiedName }.getOrNull() == DATA_TICKETS) {
                        edit(unit) {
                            call.setName("entityModelData")
                            call.arguments.clear()
                        }
                    } else require(call.nameAsString == "getPartialTick" && call.arguments.isEmpty()) {
                        "Procedural GeckoLib animation read is unavailable in the render snapshot: $call"
                    }
                }
            }
            claim(entity.type.asClassOrInterfaceType(), "$modelType.Frame")
            claim(state.type.asClassOrInterfaceType(), "$modelType.Frame")
        }
        for (type in owner.findAll(ClassOrInterfaceType::class.java)) {
            if (type.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== owner) continue
            when (qualifiedName(type)) {
                BONE -> {
                    require(type.findAncestor(FieldDeclaration::class.java).isEmpty) {
                        "Procedural GeckoLib bone state cannot be saved outside its bone pass: $type"
                    }
                    claim(type, "$modelType.Bone")
                }
                ENTITY_MODEL_DATA -> claim(type, "$modelType.EntityModelData")
            }
        }
    }

    private fun claim(node: ClassOrInterfaceType, target: String) {
        require(typeClaims.put(node, target) == null) { "GeckoLib pose type bound more than once: $node" }
        edit(node.findCompilationUnit().orElseThrow()) {
            check(node.replace(StaticJavaParser.parseClassOrInterfaceType(target))) { "Cannot rewrite GeckoLib pose type: $node" }
        }
    }

    private fun edit(unit: CompilationUnit, action: () -> Unit) {
        edits.getOrPut(unit) { mutableListOf() } += action
    }

    fun ownsType(node: ClassOrInterfaceType): Boolean = node in typeClaims
    fun ownsEntityRead(call: MethodCallExpr): Boolean = call in entityReads

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val changes = edits[unit] ?: return emptyList()
        return changes + {
            val candidates = setOf(MODEL, "com.geckolib.model.GeoModel", BONE, "com.geckolib.cache.model.GeoBone",
                ANIMATION_STATE, ENTITY_MODEL_DATA, DATA_TICKETS)
            unit.imports.removeIf { imported ->
                val simple = imported.nameAsString.substringAfterLast('.')
                !imported.isStatic && !imported.isAsterisk && imported.nameAsString in candidates &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple && it.scope.isEmpty } &&
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (edits.isEmpty()) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGeckoEntityModel.java.template"))
            .bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${modelType.replace('.', '/')}.java") to template.replace("@PACKAGE@", packageName))
    }

    companion object {
        private const val MODEL = "software.bernie.geckolib.model.GeoModel"
        private const val RENDERER = "software.bernie.geckolib.renderer.GeoEntityRenderer"
        private const val BONE = "software.bernie.geckolib.cache.object.GeoBone"
        private const val ENTITY_MODEL_DATA = "software.bernie.geckolib.model.data.EntityModelData"
        private const val ANIMATION_STATE = "software.bernie.geckolib.animation.AnimationState"
        private const val DATA_TICKETS = "software.bernie.geckolib.constant.DataTickets"
        private const val POSE = "setCustomAnimations"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING = "net.minecraft.world.entity.LivingEntity"

        private fun qualifiedName(type: ClassOrInterfaceType?): String? =
            runCatching { type?.resolve()?.asReferenceType()?.qualifiedName }.getOrNull()
    }
}
