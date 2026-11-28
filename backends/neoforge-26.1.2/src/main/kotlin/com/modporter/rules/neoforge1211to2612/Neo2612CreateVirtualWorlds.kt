package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.NameExpr

/** Keep Create's local render chunks and expose the backing world's 26.1.2 read capabilities. */
internal object Neo2612CreateVirtualWorlds {
    private const val PACKAGE = "com.simibubi.create.foundation.virtualWorld"
    private const val REGISTRIES = "net.minecraft.core.registries.Registries"

    fun plan(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> =
        when (owner.fullyQualifiedName.orElse(null)) {
            "$PACKAGE.VirtualRenderWorld" -> listOf(renderWorld(owner))
            "$PACKAGE.VirtualChunk" -> listOf(chunk(unit, owner))
            "$PACKAGE.VirtualChunkSection" -> listOf(section(unit, owner))
            else -> emptyList()
        }

    private fun renderWorld(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val parent = superCall(owner)
        require(parent.arguments.size == 9 && parent.getArgument(4).toString() == "level.getProfilerSupplier()" &&
            parent.getArgument(5).toString() == "true") { "The virtual world no longer constructs a client-side Level: $parent" }
        val notifications = owner.getMethodsByName("playSeededSound") + owner.getMethodsByName("levelEvent")
        require(notifications.size == 3 && notifications.all {
            it.getParameter(0).typeAsString == "Player" && it.body.orElseThrow().statements.isEmpty()
        }) { "The virtual world's empty sound/event callbacks changed" }
        val mapWrites = listOf("setMapData", "getFreeMapId").map { owner.getMethodsByName(it).single() }
        val oldClocks = listOf("setDayTimeFraction", "setDayTimePerTick", "getDayTimeFraction", "getDayTimePerTick").map { name ->
            val method = owner.getMethodsByName(name).single()
            val argument = method.parameters.singleOrNull()?.nameAsString.orEmpty()
            val prefix = if (method.type.isVoidType) "" else "return "
            require(method.body.orElseThrow().statements.single().toString() == "${prefix}this.level.$name($argument);") {
                "The virtual world's source clock is not a direct delegation: $method"
            }
            method
        }
        val delegates = mapOf(
            "recipeAccess" to "net.minecraft.world.item.crafting.RecipeAccess",
            "clockManager" to "net.minecraft.world.clock.ClockManager",
            "environmentAttributes" to "net.minecraft.world.attribute.EnvironmentAttributeSystem",
            "fuelValues" to "net.minecraft.world.level.block.entity.FuelValues",
            "getRespawnData" to "net.minecraft.world.level.storage.LevelData.RespawnData"
        )
        return {
            parent.arguments.removeAt(4)
            notifications.forEach { it.getParameter(0).setType("net.minecraft.world.entity.Entity") }
            mapWrites.forEach(::removeOverride)
            oldClocks.forEach { check(it.remove()) }
            for ((name, type) in delegates) {
                owner.addMember(StaticJavaParser.parseBodyDeclaration("@Override public $type $name() { return this.level.$name(); }"))
            }
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public void setRespawnData(net.minecraft.world.level.storage.LevelData.RespawnData data) {}
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public java.util.Collection<? extends net.neoforged.neoforge.entity.PartEntity<?>> dragonParts() {
                    return java.util.List.of();
                }
            """.trimIndent()))
            // The old base Level returned 63; this virtual subclass did not override that value.
            owner.addMember(StaticJavaParser.parseBodyDeclaration("@Override public int getSeaLevel() { return 63; }"))
            // Like the source Level, this render world owns its border and scales its local center.
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final net.minecraft.world.level.border.WorldBorder modporterRenderBorder =
                        new net.minecraft.world.level.border.WorldBorder() {
                            @Override public double getCenterX() {
                                return super.getCenterX() / VirtualRenderWorld.this.dimensionType().coordinateScale();
                            }
                            @Override public double getCenterZ() {
                                return super.getCenterZ() / VirtualRenderWorld.this.dimensionType().coordinateScale();
                            }
                        };
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
                    return this.modporterRenderBorder;
                }
            """.trimIndent()))
            // Native 26.1.2 ClientLevel has an empty explosion hook. This render world also stays client-side.
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public void explode(net.minecraft.world.entity.Entity source,
                        net.minecraft.world.damagesource.DamageSource damageSource,
                        net.minecraft.world.level.ExplosionDamageCalculator damageCalculator,
                        double x, double y, double z, float radius, boolean fire,
                        net.minecraft.world.level.Level.ExplosionInteraction interaction,
                        net.minecraft.core.particles.ParticleOptions small,
                        net.minecraft.core.particles.ParticleOptions large,
                        net.minecraft.util.random.WeightedList<net.minecraft.core.particles.ExplosionParticleInfo> particles,
                        net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound) {}
            """.trimIndent()))
        }
    }

    private fun chunk(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val parent = superCall(owner)
        require(parent.arguments.size == 7 && biomeLookup(parent.getArgument(3).toString(), "world"))
        val unsaved = owner.getMethodsByName("setUnsaved").single()
        require(unsaved.parameters.single().typeAsString == "boolean" && unsaved.body.orElseThrow().statements.isEmpty())
        val ticks = owner.getMethodsByName("getTicksForSerialization").single()
        require(ticks.parameters.isEmpty() && ticks.typeAsString == "TicksToSave" &&
            ticks.body.orElseThrow().statements.single().isThrowStmt)
        val find = owner.getMethodsByName("findBlocks").single()
        require(find.parameters.map { it.nameAsString } == listOf("predicate", "consumer") &&
            find.body.orElseThrow().statements.single().toString().startsWith("world.blockStates.forEach("))
        return {
            parent.setArgument(3, StaticJavaParser.parseExpression("world.palettedContainerFactory()"))
            dropUnusedRegistries(unit)
            unsaved.setName("markUnsaved").parameters.clear()
            ticks.setType("PackedTicks").addParameter("long", "currentTick")
            removeOverride(find)
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public void findBlocks(java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> coarseFilter,
                        java.util.function.BiPredicate<net.minecraft.world.level.block.state.BlockState, net.minecraft.core.BlockPos> predicate,
                        java.util.function.BiConsumer<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> consumer) {
                    this.findBlocks((state, pos) -> coarseFilter.test(state) && predicate.test(state, pos), consumer);
                }
            """.trimIndent()))
        }
    }

    private fun section(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val parent = superCall(owner)
        require(biomeLookup(parent.arguments.single().toString(), "owner.world"))
        return {
            parent.setArgument(0, StaticJavaParser.parseExpression("owner.world.palettedContainerFactory()"))
            dropUnusedRegistries(unit)
        }
    }

    private fun superCall(owner: ClassOrInterfaceDeclaration) =
        owner.constructors.single().body.statements.first().asExplicitConstructorInvocationStmt()

    private fun biomeLookup(argument: String, world: String) =
        argument == "$world.registryAccess().registryOrThrow(Registries.BIOME)" ||
            argument == "$world.registryAccess().lookupOrThrow(Registries.BIOME)"

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
    }

    private fun dropUnusedRegistries(unit: CompilationUnit) {
        if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "Registries" }) {
            unit.imports.removeIf { it.nameAsString == REGISTRIES && !it.isStatic && !it.isAsterisk }
        }
    }
}
