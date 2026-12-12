package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.modporter.core.pipeline.ReportNote

/**
 * The legacy attack-local sprint write moves into a shared helper. Return an origin scope for the single attack
 * INVOKE; claim it at helper entry and mask every reentrant helper by default. Do not wrap unrelated spear attacks.
 */
internal class Neo2612PlayerAttackSprint {
    data class Plan(val apply: () -> Unit, val note: ReportNote)

    fun plan(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, mixin: AnnotationExpr): Plan? {
        val candidates = type.methods.flatMap { method -> method.annotations.mapNotNull { annotation ->
            if (runCatching { annotation.resolve().qualifiedName }.getOrNull() != OLD_WRAPPER) return@mapNotNull null
            val at = member(annotation, "at") as? NormalAnnotationExpr ?: return@mapNotNull null
            val invoke = string(member(at, "target"))
            if (invoke != SPRINT) return@mapNotNull null
            method to annotation
        } }
        if (candidates.isEmpty()) return null
        val fqn = type.fullyQualifiedName.orElseThrow()
        fun demand(ok: Boolean, why: String) = require(ok) { "$fqn Player attack sprint decision: $why" }
        demand(candidates.size == 1 && unit.types.singleOrNull() === type && !type.isInterface,
            "multiple sprint wrappers or top-level types need explicit ordering")
        val mixinOwner = member(mixin, "value") as? ClassExpr
        demand(runCatching { mixinOwner?.type?.resolve()?.describe() }.getOrNull() == PLAYER &&
            member(mixin, "targets") == null && (mixin !is NormalAnnotationExpr || mixin.pairs.all { it.nameAsString == "value" }),
            "only a single default-priority Player target is supported")
        val (method, annotation) = candidates.single()
        val at = requireNotNull(member(annotation, "at") as? NormalAnnotationExpr)
        val settings = (annotation as? NormalAnnotationExpr)?.pairs.orEmpty()
        val sourceTarget = string(member(annotation, "method"))?.removePrefix("L${PLAYER.replace('.', '/')};")
        demand(settings.map { it.nameAsString }.toSet() == setOf("method", "at") &&
            at.pairs.map { it.nameAsString }.toSet() == setOf("value", "target") && string(member(at, "value")) == "INVOKE" &&
            sourceTarget in setOf("attack", "attack$ATTACK_DESC"), "ambiguous wrapper or another call-site scope")
        demand(method.annotations.singleOrNull() === annotation && !method.isStatic && method.body.isPresent &&
            method.type.asString() == "boolean" && method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() &&
            method.parameters.size == 2 && runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == PLAYER &&
            method.getParameter(1).type.asString() == "boolean", "expected the original receiver and boolean predicate")
        val names = type.members.flatMap { it.findAll(SimpleName::class.java) }.map { it.identifier }.toSet()
        demand(names.none { it.startsWith("modporter${'$'}attackSprint") }, "generated handler or thread-local name already exists")
        fun present(owner: String, name: String, descriptor: String) = Neo2612AccessTransformers.targetMembers('M', owner, name)
            .any { it.descriptor == descriptor && it.access == "public" }
        demand(present(PLAYER, "attack", ATTACK_DESC) && present(PLAYER, "stabAttack", STAB_DESC) &&
            present(PLAYER, "causeExtraKnockback", KNOCKBACK_DESC) && present(LIVING, "setSprinting", "(Z)V"),
            "exact .126 call graph signatures differ")
        // NeoForge 26.1.2.126 Player.java, SHA-256 b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef.
        // Stock bytecode: Player#attack @276 and #stabAttack @176 share #causeExtraKnockback; #setSprinting @114 is inside it.
        // Every helper starts a fresh active frame (including when nested under a prior attack). The one-use pending token
        // is matched by receiver AND actual helper args, scoped to the selected invocation. No scope enters via stab.
        val code = """
            @org.spongepowered.asm.mixin.Unique
            private static final ThreadLocal<java.util.ArrayDeque<Object[]>> modporter${'$'}attackSprintFrames = new ThreadLocal<>();

            @org.spongepowered.asm.mixin.Unique
            private static Object[] modporter${'$'}attackSprintPush(Object[] frame) {
                var stack = modporter${'$'}attackSprintFrames.get();
                if (stack == null) {
                    stack = new java.util.ArrayDeque<>();
                    modporter${'$'}attackSprintFrames.set(stack);
                }
                stack.push(frame);
                return frame;
            }

            @org.spongepowered.asm.mixin.Unique
            private static void modporter${'$'}attackSprintPop(Object[] frame) {
                var stack = modporter${'$'}attackSprintFrames.get();
                if (stack == null || stack.peek() != frame)
                    throw new IllegalStateException("Unbalanced ModPorter attack sprint origin scope");
                stack.pop();
                if (stack.isEmpty()) modporter${'$'}attackSprintFrames.remove();
            }

            @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(
              method = "attack$ATTACK_DESC",
              at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "$KNOCKBACK"),
              require = 1, allow = 1)
            private void modporter${'$'}attackSprintOrigin($PLAYER player, net.minecraft.world.entity.Entity target,
                    float power, net.minecraft.world.phys.Vec3 delta,
                    com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
                var pending = modporter${'$'}attackSprintPush(new Object[]{player, target, power, delta, true, false});
                try {
                    original.call(player, target, power, delta);
                } finally {
                    modporter${'$'}attackSprintPop(pending);
                }
            }

            @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "causeExtraKnockback$KNOCKBACK_DESC", require = 1)
            private void modporter${'$'}attackSprintScope(net.minecraft.world.entity.Entity target,
                    float power, net.minecraft.world.phys.Vec3 delta,
                    com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
                var stack = modporter${'$'}attackSprintFrames.get();
                var pending = stack == null ? null : stack.peek();
                boolean attack = pending != null && pending[0] == (Object) this && pending[1] == target &&
                    pending[3] == delta && pending[4] == Boolean.TRUE &&
                    Float.floatToRawIntBits((Float) pending[2]) == Float.floatToRawIntBits(power);
                if (attack) pending[4] = false;
                var active = modporter${'$'}attackSprintPush(new Object[]{this, null, null, null, false, attack});
                try {
                    original.call(target, power, delta);
                } finally {
                    modporter${'$'}attackSprintPop(active);
                }
            }

            @com.llamalad7.mixinextras.injector.v2.WrapWithCondition(
              method = "causeExtraKnockback$KNOCKBACK_DESC",
              at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "$SPRINT"),
              require = 1, allow = 1)
            private boolean modporter${'$'}attackSprintApply($PLAYER player, boolean sprint) {
                var stack = modporter${'$'}attackSprintFrames.get();
                var active = stack == null ? null : stack.peek();
                if (active == null || active[0] != player || active[5] != Boolean.TRUE) return true;
                return this.${method.nameAsString}(player, sprint);
            }
        """.trimIndent()
        val members = StaticJavaParser.parse("final class Transport { $code }").types.single().members.map { it.toString() }
        return Plan({
            check(annotation.remove()) { "Cannot remove obsolete Player attack instruction selector" }
            method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
            for (member in members) type.addMember(StaticJavaParser.parseBodyDeclaration(member))
            if (unit.findAll(AnnotationExpr::class.java).none { it.nameAsString == "WrapWithCondition" }) {
                unit.imports.removeIf { !it.isStatic && it.nameAsString == OLD_WRAPPER }
            }
        }, ReportNote("Attack-local sprint condition retargeted",
            "$fqn: only the attack(Entity) path seeds the shared knockback helper scope; stab/spear and reentrant direct helper calls " +
                "do not run the original sprint condition. The stock write and original receiver/boolean predicate are retained."))
    }

    private fun member(a: AnnotationExpr, name: String): Expression? = when (a) {
        is SingleMemberAnnotationExpr -> if (name == "value") a.memberValue else null
        is NormalAnnotationExpr -> a.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
    }
    private fun string(e: Expression?) = (e as? StringLiteralExpr)?.asString()

    companion object {
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val LIVING = "net.minecraft.world.entity.LivingEntity"
        private const val OLD_WRAPPER = "com.llamalad7.mixinextras.injector.v2.WrapWithCondition"
        private const val ATTACK_DESC = "(Lnet/minecraft/world/entity/Entity;)V"
        private const val STAB_DESC = "(Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/entity/Entity;FZZZ)Z"
        private const val KNOCKBACK_DESC = "(Lnet/minecraft/world/entity/Entity;FLnet/minecraft/world/phys/Vec3;)V"
        private const val KNOCKBACK = "Lnet/minecraft/world/entity/player/Player;causeExtraKnockback$KNOCKBACK_DESC"
        private const val SPRINT = "Lnet/minecraft/world/entity/player/Player;setSprinting(Z)V"
    }
}
