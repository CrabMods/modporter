package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.TypeExpr

/**
 * GeckoLib 4's entity renderer at 6304958 records horizontal velocity above the renderer's motion threshold
 * AND a nonzero interpolated walk speed. At 9770647 GeckoLib 5 checks current walk speed against the threshold.
 * Capture the old result on the registered renderer before the animation tests read the 26.1.2 render state.
 */
internal object Neo2612GeckoLibMovement {
    private const val SOURCE_RENDERER = "software.bernie.geckolib.renderer.GeoEntityRenderer"
    private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
    private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
    private const val RENDERER_REGISTRATION = "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers"
    private const val VANILLA_RENDERER_REGISTRATION = "net.minecraft.client.renderer.entity.EntityRenderers"
    private const val CAPTURE = "captureDefaultRenderState"
    private const val STATE = "net.minecraft.client.renderer.entity.state.EntityRenderState"
    private const val GEO_STATE = "com.geckolib.renderer.base.GeoRenderState"
    private const val TICKET = "com.geckolib.constant.dataticket.DataTicket"
    private const val FIELD = "MODPORTER_LEGACY_MOVING"

    /** Renderer class name to the actor with a legacy motion predicate that the renderer actually renders. */
    fun registeredRenderers(units: Collection<CompilationUnit>): Map<String, String> {
        val actors = units.flatMapTo(linkedSetOf(), Neo2612GeckoLibControllers::movementActors)
        if (actors.isEmpty()) return emptyMap()
        val rendererTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .mapNotNull { type -> type.fullyQualifiedName.orElse(null)?.let { it to type } }.toMap()
        val registrations = linkedMapOf<String, MutableList<String?>>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.size != 2 || call.nameAsString !in setOf("registerEntityRenderer", "register")) continue
            val actor = runCatching {
                val type = call.getArgument(0).calculateResolvedType().asReferenceType()
                if (type.qualifiedName == ENTITY_TYPE) {
                    type.typeParametersValues().singleOrNull()?.asReferenceType()?.qualifiedName
                } else null
            }.getOrNull() ?: continue
            if (actor !in actors) continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            if (owner !in setOf(RENDERER_REGISTRATION, VANILLA_RENDERER_REGISTRATION)) continue
            val constructor = call.getArgument(1) as? MethodReferenceExpr
            val renderer = if (constructor?.identifier == "new") {
                (constructor.scope as? TypeExpr)?.let {
                    runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                }
            } else null
            registrations.getOrPut(actor) { mutableListOf() } += renderer
        }
        val bound = registrations.mapNotNull { (actor, names) ->
            val name = names.distinct().singleOrNull() ?: return@mapNotNull null
            val renderer = rendererTypes[name] ?: return@mapNotNull null
            val declaration = rendererTypes[actor] ?: return@mapNotNull null
            val samePackage = renderer.findCompilationUnit().orElseThrow().packageDeclaration ==
                declaration.findCompilationUnit().orElseThrow().packageDeclaration
            if (!declaration.isPublic && !samePackage ||
                declaration.fields.any { field -> field.variables.any { it.nameAsString == FIELD } }) return@mapNotNull null
            val base = renderer.extendedTypes.singleOrNull() ?: return@mapNotNull null
            if (renderer.methods.any { it.nameAsString in setOf(CAPTURE, "getMotionAnimThreshold") } ||
                base.typeArguments.orElse(null)?.size != 1 ||
                runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() != SOURCE_RENDERER) {
                return@mapNotNull null
            }
            name to actor
        }
        return bound.groupBy({ it.first }, { it.second })
            .mapNotNull { (renderer, types) -> types.singleOrNull()?.let { renderer to it } }.toMap()
    }

    fun declareTicket(actor: ClassOrInterfaceDeclaration, name: String) {
        actor.addMember(StaticJavaParser.parseBodyDeclaration("""
            public static final $TICKET<java.lang.Boolean> $FIELD =
                $TICKET.create("modporter:$name.legacy_moving", java.lang.Boolean.class);
        """.trimIndent()))
    }

    fun ticketExpr(actor: String): Expression = StaticJavaParser.parseExpression("$actor.$FIELD")

    fun capture(owner: ClassOrInterfaceDeclaration, entity: String, actor: String) {
        owner.addMember(StaticJavaParser.parseBodyDeclaration("""
            @Override
            public void $CAPTURE($entity entity, java.lang.Void context, $STATE state, float partialTick) {
                super.$CAPTURE(entity, context, state, partialTick);
                $GEO_STATE geckoState = ($GEO_STATE) state;
                boolean sitting = entity.isPassenger() && entity.getVehicle() != null;
                float walkSpeed = !sitting && entity.isAlive() && $LIVING_ENTITY.class.isInstance(entity)
                    ? $LIVING_ENTITY.class.cast(entity).walkAnimation.speed(partialTick) : 0.0F;
                var velocity = geckoState.getGeckolibData(com.geckolib.constant.DataTickets.VELOCITY);
                float horizontalMotion = (float) ((Math.abs(velocity.x) + Math.abs(velocity.z)) / 2.0);
                geckoState.addGeckolibData($actor.$FIELD, horizontalMotion >= 0.015F && walkSpeed != 0.0F);
            }
        """.trimIndent()))
    }
}
