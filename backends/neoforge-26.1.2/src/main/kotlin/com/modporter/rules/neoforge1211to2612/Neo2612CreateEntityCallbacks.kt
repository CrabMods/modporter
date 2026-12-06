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

/** Source callbacks whose named Create entities use the target movement and entity-interaction entry points. */
internal class Neo2612CreateEntityCallbacks(private val project: Path, private val enabled: Boolean) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private val handler get() = "$pkg.LegacyPackageInterpolation"

    fun sourceLerp(unit: CompilationUnit): MethodDeclaration? {
        if (!enabled) return null
        val owner = unit.primaryType.orElse(null) ?: return null
        val qualified = owner.fullyQualifiedName.orElse("")
        if (qualified != BLUEPRINT && qualified !in CONTRAPTION_POSITIONS) return null
        val method = owner.getMethodsByName("lerpTo").single()
        require(method.parameters.map { it.typeAsString } == listOf("double", "double", "double", "float", "float", "int") &&
            method.annotations.any { it.toString() == "@OnlyIn(Dist.CLIENT)" }) {
            "Create position callback signature changed: $qualified"
        }
        val statements = method.body.orElseThrow().statements.map(Any::toString)
        require(statements == if (qualified == BLUEPRINT) listOf(
                "BlockPos blockpos = this.pos.offset(BlockPos.containing(p_180426_1_ - this.getX(), p_180426_3_ - this.getY(), p_180426_5_ - this.getZ()));",
                "this.setPos((double) blockpos.getX(), (double) blockpos.getY(), (double) blockpos.getZ());"
            ) else emptyList()) { "Create position callback body changed: $qualified" }
        return method
    }

    fun plan(unit: CompilationUnit, sourceLerp: MethodDeclaration?): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (owner.fullyQualifiedName.orElse("")) {
            PACKAGE -> listOf(packageMotion(owner), interaction(owner, forward = true))
            GLUE -> listOf(glueTick(owner), interaction(owner, forward = false))
            BLUEPRINT -> listOf(blueprint(unit, owner, requireNotNull(sourceLerp)))
            BLUEPRINT_ITEM -> listOf(typedEntityData(unit, "hangingentity"))
            GLUE_HANDLER -> listOf(typedEntityData(unit, "entity"))
            in CONTRAPTION_POSITIONS -> listOf(contraptionPosition(unit, owner, requireNotNull(sourceLerp)))
            ORIENTED -> listOf(cachedMotion(owner))
            EJECTOR -> listOf(glider(unit, owner))
            else -> emptyList()
        }
    }

    fun generated(): Map<Path, String> = if (enabled) mapOf(
        project.resolve("src/main/java/${handler.replace('.', '/')}.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyPackageInterpolation.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun interaction(owner: ClassOrInterfaceDeclaration, forward: Boolean): () -> Unit {
        val method = owner.getMethodsByName("interact").single()
        require(method.parameters.map { it.typeAsString } == listOf("Player", "InteractionHand"))
        val inherited = if (forward) method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "interact" && it.scope.orElse(null)?.isSuperExpr == true && it.arguments.size == 2
        } else null
        return {
            method.addParameter(VEC, "modporterLocation")
            inherited?.addArgument(NameExpr("modporterLocation"))
        }
    }

    private fun glueTick(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val tick = owner.getMethodsByName("tick").single().body.orElseThrow()
        val oldDistance = tick.statements.single { it.toString() == "walkDistO = walkDist;" }
        return { check(oldDistance.remove()) }
    }

    private fun packageMotion(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val travel = owner.getMethodsByName("travel").single()
        val target = travel.findAll(ObjectCreationExpr::class.java).single {
            it.type.nameAsString == "Vec3" && it.arguments.map(Any::toString) == listOf("lerpX", "lerpY", "lerpZ")
        }
        val next = travel.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "lerpTo" && it.scope.isEmpty && it.arguments.map(Any::toString) ==
                listOf("clientPos.x", "clientPos.y", "clientPos.z", "getYRot()", "getXRot()", "lerpSteps == 0 ? 3 : lerpSteps")
        }
        val reads = travel.findAll(NameExpr::class.java).filter { it.nameAsString == "lerpSteps" }
        require(reads.size == 3 && owner.getMethodsByName("getInterpolation").isEmpty() && owner.getMethodsByName("aiStep").isEmpty())
        val inFlight = reads.single { !next.isAncestorOf(it) }
        return {
            check(target.replace(expression("modporterPackageMotion.position()")))
            check(next.replace(expression("modporterPackageMotion.schedule(clientPos, getYRot(), getXRot(), " +
                "modporterPackageMotion.remainingSteps() == 0 ? 3 : modporterPackageMotion.remainingSteps())")))
            check(inFlight.replace(expression("modporterPackageMotion.remainingSteps()")))
            member(owner, "private final $handler modporterPackageMotion = new $handler(this, this::lerpPositionAndRotationStep);")
            member(owner, """
                @Override public net.minecraft.world.entity.InterpolationHandler getInterpolation() {
                    return modporterPackageMotion == null ? super.getInterpolation() : modporterPackageMotion;
                }
            """.trimIndent())
            member(owner, """
                @Override public void aiStep() {
                    if (isLocalInstanceAuthoritative()) {
                        modporterPackageMotion.cancel();
                        syncPacketPositionCodec(getX(), getY(), getZ());
                    }
                    super.aiStep();
                }
            """.trimIndent())
        }
    }

    private fun blueprint(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, motion: MethodDeclaration): () -> Unit {
        val collision = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getEntities" && it.arguments.size == 3 && it.getArgument(2).toString() == "HANGING_ENTITY"
        }
        val drop = owner.getMethodsByName("dropItem").single()
        require(drop.parameters.map { it.typeAsString } == listOf("Entity"))
        val interact = owner.getMethodsByName("interactAt").single()
        require(interact.parameters.map { it.typeAsString } == listOf("Player", "Vec3", "InteractionHand"))
        return {
            collision.setArgument(2, expression("candidate -> candidate instanceof net.minecraft.world.entity.decoration.HangingEntity"))
            drop.parameters.addFirst(StaticJavaParser.parseParameter("net.minecraft.server.level.ServerLevel modporterServerLevel"))
            val hit = interact.parameters.removeAt(1)
            interact.parameters.add(hit)
            interact.setName("interact")
            check(motion.remove())
            unit.imports.removeIf {
                it.nameAsString in setOf("net.neoforged.api.distmarker.OnlyIn", "net.neoforged.api.distmarker.Dist")
            }
            member(owner, """
                private final net.minecraft.world.entity.InterpolationHandler modporterBlueprintMotion =
                    new net.minecraft.world.entity.InterpolationHandler(this) {
                        @Override public void interpolateTo($VEC target, float yaw, float pitch) {
                            BlueprintEntity blueprint = BlueprintEntity.this;
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) {
                                blueprint.setPos(target.x, target.y, target.z);
                                blueprint.setRot(yaw, pitch);
                                return;
                            }
                            BlockPos blockpos = blueprint.pos.offset(BlockPos.containing(
                                target.x - blueprint.getX(), target.y - blueprint.getY(), target.z - blueprint.getZ()));
                            blueprint.setPos((double) blockpos.getX(), (double) blockpos.getY(), (double) blockpos.getZ());
                        }
                    };
            """.trimIndent())
            member(owner, """
                @Override public net.minecraft.world.entity.InterpolationHandler getInterpolation() {
                    return modporterBlueprintMotion;
                }
            """.trimIndent())
        }
    }

    private fun contraptionPosition(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, old: MethodDeclaration): () -> Unit {
        require(owner.getMethodsByName("getInterpolation").isEmpty())
        val type = owner.nameAsString
        return {
            check(old.remove())
            // These client-side contraptions are driven by their own movement. The old dedicated-server
            // fallback was Entity#lerpTo, which set the coordinates and rotation immediately.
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

    private fun cachedMotion(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val save = owner.getMethodsByName("writeAdditional").single()
        val list = save.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "newDoubleList" && it.scope.isEmpty &&
                it.arguments.map(Any::toString) == listOf("motionBeforeStall.x", "motionBeforeStall.y", "motionBeforeStall.z")
        }
        return {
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

    private fun glider(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val test = owner.findAll(InstanceOfExpr::class.java).single { it.type.asString() == "ElytraItem" }
        require(test.type.resolve().describe() == "net.minecraft.world.item.ElytraItem" && test.pattern.isEmpty &&
            test.expression.toString() == "playerEntity.getItemBySlot(EquipmentSlot.CHEST).getItem()")
        val imported = unit.imports.single { it.nameAsString == "net.minecraft.world.item.ElytraItem" }
        return {
            check(test.replace(expression("playerEntity.getItemBySlot(EquipmentSlot.CHEST).has(net.minecraft.core.component.DataComponents.GLIDER)")))
            check(imported.remove())
        }
    }

    private fun typedEntityData(unit: CompilationUnit, entity: String): () -> Unit {
        val update = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "updateCustomEntityTag" && it.scope.orElse(null)?.toString() == "EntityType"
        }
        require(update.arguments.size == 4 && update.getArgument(2).toString() == entity &&
            update.getArgument(3).toString() == "CustomData.of(compoundnbt)")
        return {
            update.setArgument(3, expression(
                "net.minecraft.world.item.component.TypedEntityData.of($entity.getType(), compoundnbt)"))
        }
    }

    private fun member(owner: ClassOrInterfaceDeclaration, source: String) {
        owner.addMember(StaticJavaParser.parseBodyDeclaration(source))
    }

    private fun expression(source: String): Expression = StaticJavaParser.parseExpression(source)

    private companion object {
        const val VEC = "net.minecraft.world.phys.Vec3"
        const val PACKAGE = "com.simibubi.create.content.logistics.box.PackageEntity"
        const val BLUEPRINT = "com.simibubi.create.content.equipment.blueprint.BlueprintEntity"
        const val BLUEPRINT_ITEM = "com.simibubi.create.content.equipment.blueprint.BlueprintItem"
        const val GLUE_HANDLER = "com.simibubi.create.content.contraptions.glue.SuperGlueHandler"
        const val GLUE = "com.simibubi.create.content.contraptions.glue.SuperGlueEntity"
        const val ORIENTED = "com.simibubi.create.content.contraptions.OrientedContraptionEntity"
        const val EJECTOR = "com.simibubi.create.content.logistics.depot.EjectorBlockEntity"
        val CONTRAPTION_POSITIONS = setOf(
            "com.simibubi.create.content.contraptions.ControlledContraptionEntity",
            "com.simibubi.create.content.contraptions.gantry.GantryContraptionEntity"
        )
    }
}
