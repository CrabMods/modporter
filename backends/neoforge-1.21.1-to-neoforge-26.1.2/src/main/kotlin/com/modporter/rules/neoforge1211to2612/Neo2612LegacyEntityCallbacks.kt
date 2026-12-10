package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import java.nio.file.Path

/** Source callbacks whose entities use target movement, interpolation, and typed entity-data entry points. */
internal class Neo2612LegacyEntityCallbacks(private val project: Path) {
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) }
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private val handler get() = "$pkg.LegacyEntityInterpolation"
    private var interpolationUsed = false

    fun sourceLerp(unit: CompilationUnit): MethodDeclaration? {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val method = owner.getMethodsByName("lerpTo").singleOrNull() ?: return null
        if (method.parameters.map { it.typeAsString } != listOf("double", "double", "double", "float", "float", "int") ||
            method.annotations.none { it.toString() == "@OnlyIn(Dist.CLIENT)" }) return null
        val statements = method.body.orElse(null)?.statements?.map(Any::toString) ?: return null
        val isEmptyLerp = statements.isEmpty()
        val isOffsetBlueprintLerp = statements.size == 2 &&
            statements[0].contains("BlockPos.containing(") &&
            statements[1].startsWith("this.setPos(")
        return if (isEmptyLerp || isOffsetBlueprintLerp) method else null
    }

    fun plan(unit: CompilationUnit, sourceLerp: MethodDeclaration?): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()

        // LivingEntity travel() using legacy lerpX/lerpY/lerpZ/lerpSteps fields -> InterpolationHandler.
        if (modId != null) {
            planEntityInterpolation(owner)?.let { actions += it }
        }
        // Entity tick() with removed walkDistO = walkDist assignment.
        owner.getMethodsByName("tick").singleOrNull()?.body?.orElse(null)?.statements
            ?.singleOrNull { it.toString() == "walkDistO = walkDist;" }
            ?.let { oldDistance -> actions += { check(oldDistance.remove()) } }

        // Hanging/blueprint entity lerp + ServerLevel dropItem + HangingEntity predicate.
        if (sourceLerp != null) {
            val stmts = sourceLerp.body.orElseThrow().statements
            if (stmts.isNotEmpty() && owner.getMethodsByName("dropItem").any { it.parameters.map { p -> p.typeAsString } == listOf("Entity") }) {
                actions += planBlueprintEntity(unit, owner, sourceLerp)
            } else if (stmts.isEmpty() && owner.getMethodsByName("getInterpolation").isEmpty()) {
                actions += contraptionPosition(unit, owner, sourceLerp)
            }
        }

        // EntityType.updateCustomEntityTag(..., entity, CustomData.of(compound)) -> TypedEntityData.
        for (update in unit.findAll(MethodCallExpr::class.java)) {
            if (update.nameAsString == "updateCustomEntityTag" &&
                update.scope.orElse(null)?.toString() == "EntityType" &&
                update.arguments.size == 4 &&
                update.getArgument(3).toString().startsWith("CustomData.of(")) {
                val entityArg = update.getArgument(2).clone()
                val nbtArg = update.getArgument(3).asMethodCallExpr().getArgument(0).clone()
                actions += {
                    update.setArgument(3, expression("net.minecraft.world.item.component.TypedEntityData.of($entityArg.getType(), $nbtArg)"))
                }
            }
        }

        // writeAdditional calling unscoped newDoubleList(motionBeforeStall.x, ...).
        owner.getMethodsByName("writeAdditional").singleOrNull()?.let { save ->
            save.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "newDoubleList" && it.scope.isEmpty &&
                    it.arguments.map(Any::toString) == listOf("motionBeforeStall.x", "motionBeforeStall.y", "motionBeforeStall.z")
            }?.let { list ->
                actions += {
                    list.setName("modporterCachedMotion")
                    member(owner, """
                        private static net.minecraft.nbt.ListTag modporterCachedMotion(double x, double y, double z) {
                            var list = new net.minecraft.nbt.ListTag(3);
                            list.add(net.minecraft.nbt.DoubleTag.valueOf(x));
                            list.add(net.minecraft.nbt.DoubleTag.valueOf(y));
                            list.add(net.minecraft.nbt.DoubleTag.valueOf(z));
                            return list;
                        }
                    """.trimIndent())
                }
            }
        }

        // Chest slot instanceof ElytraItem -> DataComponents.GLIDER.
        val elytraTests = unit.findAll(InstanceOfExpr::class.java).filter { test ->
            test.type.asString() == "ElytraItem" &&
                runCatching { test.type.resolve().describe() == "net.minecraft.world.item.ElytraItem" }.getOrDefault(false) &&
                test.pattern.isEmpty &&
                test.expression.toString().endsWith("getItemBySlot(EquipmentSlot.CHEST).getItem()")
        }
        if (elytraTests.isNotEmpty()) {
            val elytraImport = unit.imports.singleOrNull { it.nameAsString == "net.minecraft.world.item.ElytraItem" }
            actions += {
                for (test in elytraTests) {
                    val stackExpr = test.expression.toString().removeSuffix(".getItem()")
                    check(test.replace(expression("$stackExpr.has(net.minecraft.core.component.DataComponents.GLIDER)")))
                }
                elytraImport?.let {
                    if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == "ElytraItem" }) {
                        check(it.remove())
                    }
                }
            }
        }

        return actions
    }

    fun generated(): Map<Path, String> = if (interpolationUsed) mapOf(
        project.resolve("src/main/java/${handler.replace('.', '/')}.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEntityInterpolation.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun planEntityInterpolation(owner: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val travel = owner.getMethodsByName("travel").singleOrNull() ?: return null
        val target = travel.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "Vec3" && it.arguments.map(Any::toString) == listOf("lerpX", "lerpY", "lerpZ")
        } ?: return null
        val next = travel.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "lerpTo" && it.scope.isEmpty && it.arguments.map(Any::toString) ==
                listOf("clientPos.x", "clientPos.y", "clientPos.z", "getYRot()", "getXRot()", "lerpSteps == 0 ? 3 : lerpSteps")
        } ?: return null
        val reads = travel.findAll(NameExpr::class.java).filter { it.nameAsString == "lerpSteps" }
        if (reads.size != 3 || owner.getMethodsByName("getInterpolation").isNotEmpty() ||
            owner.getMethodsByName("aiStep").isNotEmpty()) return null
        val inFlight = reads.single { !next.isAncestorOf(it) }
        interpolationUsed = true
        return {
            check(target.replace(expression("modporterLegacyMotion.position()")))
            check(next.replace(expression("modporterLegacyMotion.schedule(clientPos, getYRot(), getXRot(), " +
                "modporterLegacyMotion.remainingSteps() == 0 ? 3 : modporterLegacyMotion.remainingSteps())")))
            check(inFlight.replace(expression("modporterLegacyMotion.remainingSteps()")))
            member(owner, "private final $handler modporterLegacyMotion = new $handler(this, this::lerpPositionAndRotationStep);")
            member(owner, """
                @Override public net.minecraft.world.entity.InterpolationHandler getInterpolation() {
                    return modporterLegacyMotion == null ? super.getInterpolation() : modporterLegacyMotion;
                }
            """.trimIndent())
            member(owner, """
                @Override public void aiStep() {
                    if (isLocalInstanceAuthoritative()) {
                        modporterLegacyMotion.cancel();
                        syncPacketPositionCodec(getX(), getY(), getZ());
                    }
                    super.aiStep();
                }
            """.trimIndent())
        }
    }

    private fun planBlueprintEntity(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, motion: MethodDeclaration): () -> Unit {
        val collision = owner.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "getEntities" && it.arguments.size == 3 && it.getArgument(2).toString() == "HANGING_ENTITY"
        }
        val typeName = owner.nameAsString
        return {
            collision?.setArgument(2, expression("candidate -> candidate instanceof net.minecraft.world.entity.decoration.HangingEntity"))
            check(motion.remove())
            unit.imports.removeIf {
                it.nameAsString in setOf("net.neoforged.api.distmarker.OnlyIn", "net.neoforged.api.distmarker.Dist")
            }
            member(owner, """
                private final net.minecraft.world.entity.InterpolationHandler modporterLegacyPosMotion =
                    new net.minecraft.world.entity.InterpolationHandler(this) {
                        @Override public void interpolateTo($VEC target, float yaw, float pitch) {
                            $typeName entity = $typeName.this;
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) {
                                entity.setPos(target.x, target.y, target.z);
                                entity.setRot(yaw, pitch);
                                return;
                            }
                            BlockPos blockpos = entity.pos.offset(BlockPos.containing(
                                target.x - entity.getX(), target.y - entity.getY(), target.z - entity.getZ()));
                            entity.setPos((double) blockpos.getX(), (double) blockpos.getY(), (double) blockpos.getZ());
                        }
                    };
            """.trimIndent())
            member(owner, """
                @Override public net.minecraft.world.entity.InterpolationHandler getInterpolation() {
                    return modporterLegacyPosMotion;
                }
            """.trimIndent())
        }
    }

    private fun contraptionPosition(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, old: MethodDeclaration): () -> Unit {
        val type = owner.nameAsString
        return {
            check(old.remove())
            member(owner, """
                private final net.minecraft.world.entity.InterpolationHandler modporterContraptionMotion =
                    new net.minecraft.world.entity.InterpolationHandler(this) {
                        @Override public void interpolateTo($VEC target, float yaw, float pitch) {
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() == net.neoforged.api.distmarker.Dist.CLIENT)
                                return;
                            $type.this.setPos(target.x, target.y, target.z);
                            $type.this.setRot(yaw, pitch);
                        }
                    };
            """.trimIndent())
            member(owner, """
                @Override public net.minecraft.world.entity.InterpolationHandler getInterpolation() {
                    return modporterContraptionMotion;
                }
            """.trimIndent())
            val clientMarkers = setOf("net.neoforged.api.distmarker.OnlyIn", "net.neoforged.api.distmarker.Dist")
            unit.imports.removeIf { imported ->
                imported.nameAsString in clientMarkers && unit.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                    .none { it.identifier == imported.nameAsString.substringAfterLast('.') }
            }
        }
    }

    private fun member(owner: ClassOrInterfaceDeclaration, source: String) {
        owner.addMember(StaticJavaParser.parseBodyDeclaration(source))
    }

    private fun expression(source: String): Expression = StaticJavaParser.parseExpression(source)

    private companion object {
        const val VEC = "net.minecraft.world.phys.Vec3"
    }
}
