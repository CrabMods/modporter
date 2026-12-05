package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.expr.SimpleName
import com.modporter.core.pipeline.ReportNote

/**
 * Project mixin injectors into vanilla methods whose descriptors or invocation targets changed. Mixin binds an `@Inject`
 * handler by the target's parameter list (the handler repeats it, then takes the callback info), so a handler written
 * for the 1.21.1 descriptor no longer applies (`InvalidInjectionException: Invalid descriptor`) and the mod fails to load.
 *
 * Each method in [CHANGES] is the same method in both versions: same owner, same name, one declaration of that name, and
 * the 26.1.2 parameter list is the 1.21.1 one with parameters inserted (cited from both sources). A name-only `@Inject`
 * into it keeps its injection point and body and only takes the inserted parameters, unused, at their positions; what
 * the vanilla body itself does differently in 26.1.2 is platform behaviour and is reported per handler. A target with an
 * explicit descriptor, any other injector, an invoker, accessor or shadow of such a method fails closed.
 */
class Neo2612MixinTargetMethods {
    class Change(val owner: String, val name: String, val from: List<String>, val to: List<String>, val evidence: String)
    private class CreativeRedirect(val owner: String, val selector: String, val descriptor: String,
                                   val originalReceiver: String, val targetReceiver: String,
                                   val originalValue: (String) -> String, val evidence: String) {
        fun invokes(name: String) = name == selector || name.startsWith("$selector(")
        val sourceCheck get() = "L${originalReceiver.replace('.', '/')};isCreative()Z"
        val targetCheck get() = "L${targetReceiver.replace('.', '/')};hasInfiniteMaterials()Z"
    }

    companion object {
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        private const val REDIRECT = "org.spongepowered.asm.mixin.injection.Redirect"
        private const val AT = "org.spongepowered.asm.mixin.injection.At"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val LIVING_DESCRIPTOR = "Lnet/minecraft/world/entity/LivingEntity;"
        private const val DAMAGE_SOURCE = "Lnet/minecraft/world/damagesource/DamageSource;"
        private const val TRAVEL_VECTOR = "(Lnet/minecraft/world/phys/Vec3;)V"
        private const val LIVING_SOURCE_SHA = "bdbca87d4e5d1eabf45597214c4027de319973d0b08e8d2041d147b36ac1bc26"
        private const val LIVING_TARGET_SHA = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
        private const val FLOWING_FLUID = "net.minecraft.world.level.material.FlowingFluid"
        private const val FLOWING_FLUID_CAN_PASS_THROUGH_SOURCE =
            "canPassThrough(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/level/material/Fluid;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Z"
        private const val FLOWING_FLUID_CAN_MAYBE_PASS_THROUGH_TARGET =
            "canMaybePassThrough(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Z"
        private val FLOWING_FLUID_SOURCE_PARAMS = listOf(
            "net.minecraft.world.level.BlockGetter",
            "net.minecraft.world.level.material.Fluid",
            "net.minecraft.core.BlockPos",
            "net.minecraft.world.level.block.state.BlockState",
            "net.minecraft.core.Direction",
            "net.minecraft.core.BlockPos",
            "net.minecraft.world.level.block.state.BlockState",
            "net.minecraft.world.level.material.FluidState"
        )
        private const val FLOWING_FLUID_EVIDENCE =
            "1.21.1 FlowingFluid#canPassThrough (called from getSpread); " +
                "26.1.2 net/minecraft/world/level/material/FlowingFluid.java:319-373 " +
                "(sha256 18b08c235f8f84909ed72ed3db31fb9b5a5cb0561099c91f8efe885779e8d6e0) " +
                "calls 7-arg canMaybePassThrough directly from getSpread without a Fluid parameter"
        private val CREATIVE_REDIRECTS = listOf(
            CreativeRedirect("net.minecraft.server.network.ServerGamePacketListenerImpl", "handleSetCreativeModeSlot",
                "(Lnet/minecraft/network/protocol/game/ServerboundSetCreativeModeSlotPacket;)V",
                "net.minecraft.server.level.ServerPlayerGameMode", "net.minecraft.server.level.ServerPlayer",
                { player -> "$player.gameMode" },
                "1.21.1 ServerGamePacketListenerImpl.java:1782 (sha256 92f36789407af5aa6aeef459bd52423d41f965ef9561c8a72df925249395f3f1). " +
                    "26.1.2 same file:2040 (sha256 0c89a1084080739cee7c53b4d03fbf30bb5439c5febd500e4c1833c2cd430ced). " +
                    "The original receiver is the server player's public gameMode"),
            CreativeRedirect("net.minecraft.client.multiplayer.MultiPlayerGameMode", "handleCreativeModeItemAdd",
                "(Lnet/minecraft/world/item/ItemStack;I)V", "net.minecraft.world.level.GameType", "net.minecraft.client.player.LocalPlayer",
                { "((net.minecraft.client.multiplayer.MultiPlayerGameMode)(Object)this).getPlayerMode()" },
                "1.21.1 MultiPlayerGameMode.java:509 (sha256 6e7a584dcc0632d36f4896bb8bf46f98290b2e7737bf307677cb1e30404cfc0e). " +
                    "26.1.2 same file:527 (sha256 012e0c6368940bb52ccd2d2170c1c707bb3b41819a5f6a3f77fc00cdc2cb7abf). " +
                    "getPlayerMode() returns the original localPlayerMode field"))
        private val CALLBACKS = setOf("org.spongepowered.asm.mixin.injection.callback.CallbackInfo",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable")
        private val CHANGES = listOf(
            Change("net.minecraft.world.entity.npc.Villager", "wantsToPickUp", listOf("net.minecraft.world.item.ItemStack"),
                listOf("net.minecraft.server.level.ServerLevel", "net.minecraft.world.item.ItemStack"),
                "1.21.1 net/minecraft/world/entity/npc/Villager.java:834 wantsToPickUp(ItemStack) (sha256 ce495932860572aa22555108cb83895cca2fad926659434c22f85b3c74e5f02a); " +
                    "26.1.2 net/minecraft/world/entity/npc/villager/Villager.java:784 wantsToPickUp(ServerLevel, ItemStack) " +
                    "(sha256 ca25ad43659e4e967e1c3b93e0afcae828f8e1f22468d0d0675793b6acd2dd0e); its 26.1.2 body reads the #villager_picks_up " +
                    "item tag where 1.21.1 read WANTED_ITEMS and no longer names #villager_plantable_seeds"),
            Change("net.minecraft.world.level.block.SweetBerryBushBlock", "entityInside",
                listOf("net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.level.Level", "net.minecraft.core.BlockPos", "net.minecraft.world.entity.Entity"),
                listOf("net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.level.Level", "net.minecraft.core.BlockPos", "net.minecraft.world.entity.Entity",
                    "net.minecraft.world.entity.InsideBlockEffectApplier", "boolean"),
                "1.21.1 net/minecraft/world/level/block/SweetBerryBushBlock.java:79 entityInside(BlockState, Level, BlockPos, Entity) " +
                    "(sha256 1edd6f2c2229c3eaccb4c2d193fdbc0ce82af8006b81c44313747d50bdd1735d); 26.1.2 same source:83 adds " +
                    "InsideBlockEffectApplier and boolean after Entity (sha256 981402b0c9b1ea9a9ab224cbf2c41d951445acd89cc14eecdf516c7f89af1102)"))
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(MIXIN)
    }

    /** One note per handler, however often the pass binds the project. */
    private val notes = linkedSetOf<ReportNote>()

    fun notes(): List<ReportNote> = notes.toList()

    private fun qualified(annotation: AnnotationExpr): String? = runCatching { annotation.resolve().qualifiedName }.getOrNull()

    private fun member(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
    }

    private fun values(expression: Expression?): List<Expression> = when (expression) {
        null -> emptyList()
        is ArrayInitializerExpr -> expression.values.toList()
        else -> listOf(expression)
    }

    /** Preserve the source invocation within the server damage and lava travel bodies. */
    private fun livingEntityInvocation(method: MethodDeclaration, annotation: AnnotationExpr, targets: List<String>): (() -> Unit)? {
        val selector = member(annotation, "method") as? StringLiteralExpr ?: return null
        val at = member(annotation, "at") as? NormalAnnotationExpr ?: return null
        val invocation = (member(at, "target") as? StringLiteralExpr)?.asString() ?: return null
        val lava = selector.asString() == "travel$TRAVEL_VECTOR" && invocation == "${LIVING_DESCRIPTOR}getFluidJumpThreshold()D"
        val damage = selector.asString() == "hurt(${DAMAGE_SOURCE}F)Z" && invocation == "${LIVING_DESCRIPTOR}knockback(DDD)V"
        if (!lava && !damage) return null
        require(targets == listOf(LIVING_ENTITY) && qualified(at) == AT &&
            (member(at, "value") as? StringLiteralExpr)?.asString() == "INVOKE") {
            "${method.nameAsString} needs one proven LivingEntity invocation target"
        }
        val replacement = if (lava) {
            require(qualified(annotation) == INJECT && method.type.isVoidType && !method.isStatic &&
                at.pairs.map { it.nameAsString }.toSet() == setOf("value", "target", "shift") &&
                member(at, "shift")?.toString() in setOf("At.Shift.AFTER", "$AT.Shift.AFTER")) {
                "${method.nameAsString} must inject immediately after the legacy lava threshold"
            }
            "travelInFluid$TRAVEL_VECTOR"
        } else {
            require(qualified(annotation) in setOf("com.llamalad7.mixinextras.injector.WrapWithCondition", "com.llamalad7.mixinextras.injector.v2.WrapWithCondition") &&
                method.type.asString() == "boolean" && !method.isStatic &&
                at.pairs.map { it.nameAsString }.toSet() == setOf("value", "target")) {
                "${method.nameAsString} must guard the unique LivingEntity damage knockback invocation"
            }
            "hurtServer(Lnet/minecraft/server/level/ServerLevel;${DAMAGE_SOURCE}F)Z"
        }
        val site = if (lava) "source 2266 → target 2588 (lava, before the vehicle check at 2612)" else "source 1253 → target 1289"
        notes += ReportNote("Mixin handler retargeted", "${method.nameAsString}: $site in LivingEntity.java. Source SHA-256 $LIVING_SOURCE_SHA. Target SHA-256 $LIVING_TARGET_SHA.")
        return {
            selector.setValue(replacement)
            if (lava) at.addPair("ordinal", IntegerLiteralExpr("0"))
        }
    }

    /** Keep the original redirect body and adapt the receiver of the creative check's single invocation. */
    private fun creativeRedirect(method: MethodDeclaration, annotation: AnnotationExpr, targets: List<String>): (() -> Unit)? {
        val selectors = values(member(annotation, "method")).mapNotNull { (it as? StringLiteralExpr)?.asString() }
        val at = member(annotation, "at") as? NormalAnnotationExpr ?: return null
        val target = member(at, "target") as? StringLiteralExpr ?: return null
        val change = CREATIVE_REDIRECTS.singleOrNull { it.owner in targets && it.sourceCheck == target.asString() && selectors.any(it::invokes) }
            ?: return null
        val parameter = method.parameters.singleOrNull()
        val body = method.body.orElse(null)
        val where = "${method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().nameAsString}#${method.nameAsString}"
        require(targets == listOf(change.owner) && selectors.singleOrNull() in setOf(change.selector, change.selector + change.descriptor) &&
            qualified(annotation) == REDIRECT && qualified(at) == AT && at.pairs.map { it.nameAsString }.toSet() == setOf("value", "target") &&
            (member(at, "value") as? StringLiteralExpr)?.asString() == "INVOKE" &&
            parameter != null && !parameter.isVarArgs && parameter.annotations.isEmpty() &&
            runCatching { parameter.type.resolve().describe() }.getOrNull() == change.originalReceiver &&
            !method.isStatic && method.type.asString() == "boolean" && body != null) {
            "Creative-slot redirect $where needs a single boolean handler of the source game-mode invocation"
        }
        val oldName = parameter.nameAsString
        val used = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
        var playerName = "modporter${change.targetReceiver.substringAfterLast('.')}"
        while (playerName in used) playerName += "_"
        val modifier = if (parameter.isFinal) "final " else ""
        notes += ReportNote("Mixin handler retargeted", "$where: ${change.selector} invokes ${change.targetCheck} in 26.1.2. " +
            "The source redirect retains its original receiver and logic. Evidence: ${change.evidence}.")
        return {
            target.setValue(change.targetCheck)
            parameter.setType(StaticJavaParser.parseType(change.targetReceiver))
            parameter.setName(playerName)
            body.addStatement(0, StaticJavaParser.parseStatement("$modifier${change.originalReceiver} $oldName = ${change.originalValue(playerName)};"))
        }
    }

    private fun flowingFluidCanPassThrough(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, method: MethodDeclaration,
                                           annotation: AnnotationExpr, targets: List<String>): (() -> Unit)? {
        val references = values(member(annotation, "method")) + values(member(annotation, "value"))
        val stringLiterals = references.mapNotNull { it as? StringLiteralExpr }
        val names = stringLiterals.map { it.asString() }
        val matched = names.any { it == "canPassThrough" || it.startsWith("canPassThrough(") } ||
            (annotation.nameAsString == "Shadow" && method.nameAsString == "canPassThrough")
        if (!matched) return null
        val where = "${type.nameAsString}#${method.nameAsString}"
        require(targets == listOf(FLOWING_FLUID) && qualified(annotation) == INJECT &&
            references.size == 1 && stringLiterals.size == 1 &&
            names.single() in setOf("canPassThrough", FLOWING_FLUID_CAN_PASS_THROUGH_SOURCE) &&
            (member(annotation, "cancellable") as? BooleanLiteralExpr)?.value == true &&
            member(annotation, "locals") == null) {
            "@${annotation.nameAsString} $where names FlowingFluid#canPassThrough; only a cancellable @Inject at HEAD vetoing horizontal spread has a proven 26.1.2 transport to canMaybePassThrough"
        }
        val at = member(annotation, "at")
        val atHead = when (at) {
            is SingleMemberAnnotationExpr -> (at.memberValue as? StringLiteralExpr)?.asString() == "HEAD" && qualified(at) == AT
            is NormalAnnotationExpr -> at.pairs.size == 1 && at.pairs.single().nameAsString == "value" &&
                (at.pairs.single().value as? StringLiteralExpr)?.asString() == "HEAD" && qualified(at) == AT
            else -> false
        }
        require(atHead) { "@Inject $where on FlowingFluid#canPassThrough must target @At(\"HEAD\") to retarget safely to canMaybePassThrough" }
        val body = method.body.orElse(null)
        val paramTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
        require(!method.isStatic && method.type.isVoidType && body != null &&
            method.parameters.size == 9 && paramTypes.take(8) == FLOWING_FLUID_SOURCE_PARAMS &&
            paramTypes[8]?.substringBefore('<') == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable") {
            "@Inject $where does not match FlowingFluid#canPassThrough(BlockGetter, Fluid, BlockPos, BlockState, Direction, BlockPos, BlockState, FluidState) with CallbackInfoReturnable"
        }
        val fluidParam = method.parameters[1]
        val cirParam = method.parameters[8]
        require(body.findAll(SimpleName::class.java).none { it.identifier == fluidParam.nameAsString }) {
            "@Inject $where reads its Fluid parameter `${fluidParam.nameAsString}`, so it cannot be retargeted to Fluid-less canMaybePassThrough"
        }
        val cirReads = body.findAll(NameExpr::class.java).filter { it.nameAsString == cirParam.nameAsString }
        val allFalseVetoes = cirReads.isNotEmpty() && cirReads.all { expr ->
            val call = expr.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            call.scope.orElse(null) === expr && call.nameAsString == "setReturnValue" &&
                call.arguments.size == 1 && (call.getArgument(0) as? BooleanLiteralExpr)?.value == false
        }
        require(allFalseVetoes) {
            "@Inject $where uses callback `${cirParam.nameAsString}` outside `setReturnValue(false)`; only pure false vetoes map identically to canMaybePassThrough"
        }
        val methodLiteral = stringLiterals.single()
        notes += ReportNote("Mixin handler retargeted", "$where: FlowingFluid#canPassThrough retargets to 7-arg canMaybePassThrough(...)Z with unused Fluid parameter removed. Evidence: $FLOWING_FLUID_EVIDENCE.")
        return {
            methodLiteral.setValue(FLOWING_FLUID_CAN_MAYBE_PASS_THROUGH_TARGET)
            fluidParam.remove()
            val types = unit.types.toList()
            val fluidUsedOutsideImports = types.any { t ->
                t.findAll(SimpleName::class.java).any { it.identifier == "Fluid" }
            }
            if (!fluidUsedOutsideImports) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.level.material.Fluid" }
                    .toList().forEach { it.remove() }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN } ?: continue
            val targets = values(member(mixin, "value")).mapNotNull { (it as? ClassExpr)?.type?.let { t -> runCatching { t.resolve().describe() }.getOrNull() } } +
                values(member(mixin, "targets")).mapNotNull { (it as? StringLiteralExpr)?.asString()?.replace('/', '.')?.replace('$', '.') }
            val changes = CHANGES.filter { it.owner in targets }
            val creative = CREATIVE_REDIRECTS.any { it.owner in targets }
            val flowingFluid = FLOWING_FLUID in targets
            val living = LIVING_ENTITY in targets
            if (changes.isEmpty() && !creative && !flowingFluid && !living) continue
            for (method in type.methods) {
                for (annotation in method.annotations) {
                    if (living) livingEntityInvocation(method, annotation, targets)?.let(actions::add)
                    if (creative && annotation.nameAsString.substringAfterLast('.') == "Redirect") {
                        creativeRedirect(method, annotation, targets)?.let(actions::add)
                    }
                    if (flowingFluid) {
                        flowingFluidCanPassThrough(unit, type, method, annotation, targets)?.let(actions::add)
                    }
                    val references = values(member(annotation, "method")) + values(member(annotation, "value"))
                    val names = references.mapNotNull { (it as? StringLiteralExpr)?.asString() }
                    val hits = changes.filter { change -> names.any { it == change.name || it.startsWith(change.name + "(") } } +
                        changes.filter { change -> annotation.nameAsString == "Shadow" && method.nameAsString == change.name }
                    if (hits.isEmpty()) continue
                    val change = hits.single()
                    val where = "${type.nameAsString}#${method.nameAsString}"
                    require(qualified(annotation) == INJECT && names.size == 1 && names.single() == change.name) {
                        "@${annotation.nameAsString} $where names ${change.owner.substringAfterLast('.')}#${change.name}, whose 26.1.2 descriptor " +
                            "${change.to} differs from 1.21.1 ${change.from}; only a name-only @Inject has a proven transport"
                    }
                    val parameters = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
                    val sourceShape = parameters.size > change.from.size && parameters.take(change.from.size) == change.from &&
                        parameters[change.from.size]?.substringBefore('<') in CALLBACKS
                    val targetShape = parameters.size > change.to.size && parameters.take(change.to.size) == change.to &&
                        parameters[change.to.size]?.substringBefore('<') in CALLBACKS
                    require(sourceShape || targetShape) {
                        "@Inject $where takes neither the 1.21.1 parameters ${change.from} nor the 26.1.2 parameters ${change.to} followed by its callback info"
                    }
                    if (targetShape) continue
                    // The 1.21.1 parameters keep their order inside the 26.1.2 list; the others are inserted, unused.
                    var cursor = 0
                    val inserted = mutableListOf<Pair<Int, String>>()
                    for ((index, target) in change.to.withIndex()) {
                        if (cursor < change.from.size && change.from[cursor] == target) cursor++ else inserted += index to target
                    }
                    check(cursor == change.from.size) { "Mixin target change ${change.owner}#${change.name} is not an insertion" }
                    val used = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
                    val insertedNames = inserted.associate { (index, _) ->
                        var candidate = "modporterArg$index"
                        while (candidate in used) candidate += "_"
                        used += candidate
                        index to candidate
                    }
                    notes += ReportNote("Mixin handler retargeted", "$where: @Inject into ${change.owner}#${change.name} takes the inserted 26.1.2 " +
                        "parameters ${inserted.map { it.second }} unused; injection point and body unchanged. Evidence: ${change.evidence}")
                    actions += {
                        for ((index, target) in inserted) method.parameters.add(index, Parameter(StaticJavaParser.parseType(target), insertedNames.getValue(index)))
                    }
                }
            }
        }
        return actions
    }
}
