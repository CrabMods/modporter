package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.NameExpr

/** Keep local render worlds and virtual chunks compatible with 26.1.2 Level and ChunkAccess APIs. */
internal object Neo2612LegacyVirtualWorlds {
    private const val REGISTRIES = "net.minecraft.core.registries.Registries"

    fun plan(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val ancestors = runCatching { owner.resolve().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        return when {
            "net.minecraft.world.level.Level" in ancestors && matchesRenderWorld(owner) -> listOf(renderWorld(owner))
            "net.minecraft.world.level.chunk.ChunkAccess" in ancestors && matchesChunk(owner) -> listOf(chunk(unit, owner))
            "net.minecraft.world.level.chunk.LevelChunkSection" in ancestors && matchesSection(owner) -> listOf(section(unit, owner))
            else -> emptyList()
        }
    }

    private fun matchesRenderWorld(owner: ClassOrInterfaceDeclaration): Boolean {
        val parent = superCallOrNull(owner) ?: return false
        if (parent.arguments.size != 9 || !parent.getArgument(4).toString().endsWith(".getProfilerSupplier()") ||
            parent.getArgument(5).toString() != "true") return false
        val notifications = owner.getMethodsByName("playSeededSound") + owner.getMethodsByName("levelEvent")
        return notifications.size == 3 && notifications.all {
            it.parameters.isNotEmpty() && it.getParameter(0).typeAsString == "Player" && it.body.orElse(null)?.statements?.isEmpty() == true
        }
    }

    private fun matchesChunk(owner: ClassOrInterfaceDeclaration): Boolean {
        val parent = superCallOrNull(owner) ?: return false
        if (parent.arguments.size != 7 || !biomeLookup(parent.getArgument(3).toString())) return false
        val ticks = owner.getMethodsByName("getTicksForSerialization").singleOrNull() ?: return false
        return ticks.parameters.isEmpty() && ticks.typeAsString == "TicksToSave" &&
            owner.getMethodsByName("findBlocks").singleOrNull()?.parameters?.size == 2
    }

    private fun matchesSection(owner: ClassOrInterfaceDeclaration): Boolean {
        val parent = superCallOrNull(owner) ?: return false
        return parent.arguments.size == 1 && biomeLookup(parent.arguments.single().toString())
    }

    private fun renderWorld(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val ownerSimple = owner.nameAsString
        val parent = superCallOrNull(owner)!!
        val notifications = owner.getMethodsByName("playSeededSound") + owner.getMethodsByName("levelEvent")
        val mapWrites = listOf("setMapData", "getFreeMapId").mapNotNull { owner.getMethodsByName(it).singleOrNull() }
        val oldClocks = listOf("setDayTimeFraction", "setDayTimePerTick", "getDayTimeFraction", "getDayTimePerTick").mapNotNull { name ->
            val method = owner.getMethodsByName(name).singleOrNull() ?: return@mapNotNull null
            val argument = method.parameters.singleOrNull()?.nameAsString.orEmpty()
            val prefix = if (method.type.isVoidType) "" else "return "
            if (method.body.orElse(null)?.statements?.singleOrNull()?.toString() == "${prefix}this.level.$name($argument);") method else null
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
            owner.addMember(StaticJavaParser.parseBodyDeclaration("@Override public int getSeaLevel() { return 63; }"))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final net.minecraft.world.level.border.WorldBorder modporterRenderBorder =
                        new net.minecraft.world.level.border.WorldBorder() {
                            @Override public double getCenterX() {
                                return super.getCenterX() / $ownerSimple.this.dimensionType().coordinateScale();
                            }
                            @Override public double getCenterZ() {
                                return super.getCenterZ() / $ownerSimple.this.dimensionType().coordinateScale();
                            }
                        };
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
                    return this.modporterRenderBorder;
                }
            """.trimIndent()))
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
        val parent = superCallOrNull(owner)!!
        val worldPrefix = parent.getArgument(3).toString().substringBefore(".registryAccess()")
        val unsaved = owner.getMethodsByName("setUnsaved").single()
        require(unsaved.parameters.single().typeAsString == "boolean" && unsaved.body.orElseThrow().statements.isEmpty())
        val ticks = owner.getMethodsByName("getTicksForSerialization").single()
        require(ticks.body.orElseThrow().statements.single().isThrowStmt)
        val find = owner.getMethodsByName("findBlocks").single()
        return {
            parent.setArgument(3, StaticJavaParser.parseExpression("$worldPrefix.palettedContainerFactory()"))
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
        val parent = superCallOrNull(owner)!!
        val worldPrefix = parent.arguments.single().toString().substringBefore(".registryAccess()")
        return {
            parent.setArgument(0, StaticJavaParser.parseExpression("$worldPrefix.palettedContainerFactory()"))
            dropUnusedRegistries(unit)
        }
    }

    private fun superCallOrNull(owner: ClassOrInterfaceDeclaration) =
        owner.constructors.singleOrNull()?.body?.statements?.firstOrNull()?.takeIf { it.isExplicitConstructorInvocationStmt }
            ?.asExplicitConstructorInvocationStmt()

    private fun biomeLookup(argument: String) =
        argument.endsWith(".registryAccess().registryOrThrow(Registries.BIOME)") ||
            argument.endsWith(".registryAccess().lookupOrThrow(Registries.BIOME)")

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
    }

    private fun dropUnusedRegistries(unit: CompilationUnit) {
        if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "Registries" }) {
            unit.imports.removeIf { it.nameAsString == REGISTRIES && !it.isStatic && !it.isAsterisk }
        }
    }
}
