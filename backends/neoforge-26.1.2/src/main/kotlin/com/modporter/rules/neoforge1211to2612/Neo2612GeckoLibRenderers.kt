package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Retarget GeckoLib's entity renderer base and resource lookups that do not read a live entity. */
internal object Neo2612GeckoLibRenderers {
    private const val RENDERER = "software.bernie.geckolib.renderer.GeoEntityRenderer"
    private const val MODEL = "software.bernie.geckolib.model.GeoModel"
    private const val ENTITY_STATE = "net.minecraft.client.renderer.entity.state.EntityRenderState"
    private const val GEO_STATE = "com.geckolib.renderer.base.GeoRenderState"
    private const val BASE_RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
    private const val OFFSET = "getRenderOffset"
    private const val VEC3 = "net.minecraft.world.phys.Vec3"

    fun plan(unit: CompilationUnit, legacyMovement: Map<String, String> = emptyMap()): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val base = owner.extendedTypes.singleOrNull()
            if (base?.nameAsString == "GeoEntityRenderer" && qualifiedName(base) == RENDERER &&
                base.typeArguments.orElse(null)?.size == 1) {
                val entityType = base.typeArguments.orElseThrow().single().asString()
                renderOffset(owner, entityType)?.let(actions::add)
                legacyMovement[owner.fullyQualifiedName.orElse("")]?.let { actor ->
                    actions += { Neo2612GeckoLibMovement.capture(owner, entityType, actor) }
                }
                actions += {
                    val entity = base.typeArguments.orElseThrow().single()
                    check(base.replace(StaticJavaParser.parseClassOrInterfaceType(
                        "com.geckolib.renderer.GeoEntityRenderer<$entity, $ENTITY_STATE>"
                    )))
                }
            }
            val modelMethods = owner.methods.filter { it.nameAsString in setOf("getModelResource", "getTextureResource", "getAnimationResource") }
            if (modelMethods.isEmpty()) continue
            val modelArgument = runCatching {
                owner.resolve().allAncestors.singleOrNull { it.qualifiedName == MODEL }?.typeParametersValues()?.singleOrNull()
            }.getOrNull() ?: continue
            modelMethods.mapNotNullTo(actions) { method -> resourceMethod(method, modelArgument.describe()) }
        }
        if (actions.isEmpty()) return actions
        actions += {
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope == "GeoEntityRenderer" }) {
                unit.imports.removeIf { it.nameAsString == RENDERER && !it.isStatic && !it.isAsterisk }
            }
        }
        return actions
    }

    private fun renderOffset(owner: ClassOrInterfaceDeclaration, entity: String): (() -> Unit)? {
        val method = owner.getMethodsByName(OFFSET).singleOrNull() ?: return null
        if (method.isStatic || method.parameters.map { it.typeAsString } != listOf(entity, "float") ||
            qualifiedName(method.type as? ClassOrInterfaceType) != VEC3 ||
            method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") }) return null
        val body = method.body.orElse(null) ?: return null
        val superCalls = body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == OFFSET }
        val originalArgs = method.parameters.map { it.nameAsString }
        require(superCalls.all { call ->
            val scope = call.scope.orElse(null)
            scope is SuperExpr && scope.typeName.isEmpty && call.arguments.map(Any::toString) == originalArgs &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == BASE_RENDERER
        }) { "Cannot retain the legacy renderer's offset delegation: ${method.declarationAsString}" }
        val legacy = "modporterLegacyRenderOffset"
        val ticket = "MODPORTER_LEGACY_RENDER_OFFSET"
        require(owner.methods.none { it.nameAsString in setOf("extractRenderState", legacy) } &&
            owner.fields.none { field -> field.variables.any { it.nameAsString == ticket } }) {
            "The render offset needs an available render-state extraction hook: ${owner.nameAsString}"
        }
        val key = owner.fullyQualifiedName.orElseThrow() + ".legacy_render_offset"
        val dataTicket = "com.geckolib.constant.dataticket.DataTicket"
        return {
            // The 1.21.1 EntityRenderer default returned ZERO, while the target default supplies passenger offsets.
            superCalls.forEach { check(it.replace(StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("$VEC3.ZERO"))) }
            method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
            method.setName(legacy)
            owner.addMember(StaticJavaParser.parseBodyDeclaration(
                """private static final $dataTicket<$VEC3> $ticket = $dataTicket.create("$key", $VEC3.class);"""
            ))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public void extractRenderState($entity entity, $ENTITY_STATE state, float partialTick) {
                    super.extractRenderState(entity, state, partialTick);
                    (($GEO_STATE) state).addGeckolibData($ticket, $legacy(entity, partialTick));
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public $VEC3 $OFFSET($ENTITY_STATE state) {
                    return (($GEO_STATE) state).getOrDefaultGeckolibData($ticket, $VEC3.ZERO);
                }
            """.trimIndent()))
        }
    }

    private fun resourceMethod(method: MethodDeclaration, modelArgument: String): (() -> Unit)? {
        if (method.isStatic || !method.isPublic || method.typeParameters.isNotEmpty() ||
            method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") } ||
            qualifiedName(method.type as? ClassOrInterfaceType) != "net.minecraft.resources.ResourceLocation") return null
        val param = method.parameters.singleOrNull() ?: return null
        if (runCatching { param.type.resolve().describe() }.getOrNull() != modelArgument) return null
        val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        if (ret.expression.isEmpty) return null
        val animation = method.nameAsString == "getAnimationResource"
        if (!animation && ret.findAll(NameExpr::class.java).any { it.nameAsString == param.nameAsString }) return null
        return {
            if (!animation) param.setType(GEO_STATE)
            when (method.nameAsString) {
                "getModelResource" -> migratePath(ret, "geo/", ".geo.json", param.nameAsString)
                "getAnimationResource" -> migratePath(ret, "animations/", ".animation.json", param.nameAsString)
                else -> Unit
            }
        }
    }

    private fun migratePath(ret: ReturnStmt, prefix: String, suffix: String, parameter: String) {
        val name = if (parameter == "modporterPath") "modporterPathValue" else "modporterPath"
        // GeckoLib 5 indexes model and animation assets by the path relative to its folder, without the JSON suffix.
        val strip = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
            "$name -> $name.startsWith(\"$prefix\") && $name.endsWith(\"$suffix\") " +
                "? $name.substring(\"$prefix\".length(), $name.length() - \"$suffix\".length()) : $name"
        )
        ret.setExpression(MethodCallExpr(ret.expression.orElseThrow().clone(), "withPath").addArgument(strip))
    }

    private fun qualifiedName(type: ClassOrInterfaceType?): String? =
        runCatching { type?.resolve()?.asReferenceType()?.qualifiedName }.getOrNull()
}
