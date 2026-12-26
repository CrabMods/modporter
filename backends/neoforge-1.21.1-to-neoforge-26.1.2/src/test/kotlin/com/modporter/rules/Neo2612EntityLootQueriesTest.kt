// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612EntityLootQueries
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612EntityLootQueriesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private data class Fixture(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver)
    private fun fixture(name: String, source: String = QUERIES, extra: Map<String, String> = emptyMap()): Fixture {
        val root = temp.resolve(name).createDirectories(); val api = root.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/resources/ResourceKey.java" to """
                package net.minecraft.resources;
                public class ResourceKey<T> {
                    public ResourceLocation location() { return null; }
                    public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> registry, ResourceLocation id) { return null; }
                }
            """,
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.level.storage.loot.LootTable>> LOOT_TABLE; }",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> { public net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getDefaultLootTable() { return null; } }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity { public net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getLootTable() {return null;} }",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity { protected net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getDefaultLootTable() {return null;} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/Container.java" to "package net.minecraft.world; public interface Container {}",
            "net/minecraft/world/level/storage/loot/LootParams.java" to "package net.minecraft.world.level.storage.loot; public class LootParams {}",
            "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable { public void getRandomItems(LootParams p, java.util.function.Consumer<net.minecraft.world.item.ItemStack> out) {} public void fill(net.minecraft.world.Container c, LootParams p, long seed) {} }",
            "net/minecraft/server/ReloadableServerRegistries.java" to "package net.minecraft.server; public class ReloadableServerRegistries { public static class Holder { public net.minecraft.world.level.storage.loot.LootTable getLootTable(net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> key) {return null;} } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String method(); }"
        ).forEach { (path, text) -> put(api, path, text) }
        val sources = mapOf("probe/Use.java" to source) + extra
        sources.forEach { (path, text) -> put(root.resolve("src/main/java"), path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        return Fixture(root, sources.map { (path, text) -> LexicalPreservingPrinter.setup(parser.parse(text.trimIndent()).result.orElseThrow().setStorage(root.resolve("src/main/java").resolve(path))) }, solver)
    }

    @Test fun `closed key capture and both immediate rolls retain nodes comments and parsed source`() {
        val f = fixture("closed"); val unit = f.units.single()
        val capture = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getLootTable" && it.arguments.isEmpty() && it.scope.orElseThrow().toString() == "entity" }
        val receiver = capture.scope.orElseThrow()
        val lookups = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getLootTable" && it.arguments.size == 1 }
        val scopes = lookups.map { it.scope.orElseThrow() }; val keys = lookups.map { it.getArgument(0) }
        val mixins = Neo2612GeneratedMixins(); val rule = Neo2612EntityLootQueries(f.root, f.units, f.solver, mixins)
        assertEquals(3, rule.plan(unit).size)
        rule.plan(unit).forEach { it() }
        assertSame(receiver, capture.getArgument(0))
        lookups.indices.forEach { i -> assertSame(scopes[i], lookups[i].getArgument(0)); assertSame(keys[i], lookups[i].getArgument(1)) }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), parser).first
        Neo2612PrintedSource.verify(unit, printed, parser)
        assertContains(printed, "// Capture remains before the caller's branches")
        assertContains(printed, "unrelated.getLootTable()")
        assertEquals(3, mixins.registered(f.root).size)
        assertEquals("55e74f515a477a1af9a2023dee2c045e8ab5f14f1988ba90d8ade2767e6ca7a1", mixins.registered(f.root).single { it.name == "LegacyEntityLootTableMixin" }.targetSourceSha256)
        val generated = rule.generated()
        assertEquals(4, generated.size)
        for (source in generated.values + mixins.registered(f.root).map { it.source.replace("@PACKAGE@", "probe.mixin") }) {
            assertTrue(source.startsWith("// SPDX-License-Identifier: Apache-2.0"))
            val result = parser.parse(source)
            assertTrue(result.isSuccessful, result.problems.joinToString("\n"))
        }
        val replay = Neo2612EntityLootQueries(f.root, f.units, f.solver, Neo2612GeneratedMixins())
        assertTrue(replay.plan(unit).isEmpty()); assertTrue(replay.generated().isEmpty())
        EntityLootExecution.verify(temp.resolve("execution"), generated.mapKeys { f.root.resolve("src/main/java").relativize(it.key).toString().replace('\\', '/') }, mixins.registered(f.root).associate { it.name to it.source })
    }

    @Test fun `escaping or deferred keys tables overrides and hook collisions refuse before edits`() {
        val cases = listOf(
            Triple("return-key", QUERIES.replace("ResourceLocation id = entity.getLootTable().location();", "ResourceLocation id = entity.getLootTable().location(); System.out.println(id);"), emptyMap()),
            Triple("escaped-table", QUERIES.replace("tables.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)).getRandomItems(params, out);", "System.out.println(tables.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)));"), emptyMap()),
            Triple("deferred", QUERIES.replace("if (twice)", "Runnable deferred = () -> { System.out.println(id); }; if (twice)"), emptyMap()),
            Triple("assignment", QUERIES.replace("if (twice)", "id = null; if (twice)"), emptyMap()),
            Triple("shadowed-package", QUERIES.replace("boolean twice)", "boolean twice, Object com)"), emptyMap()),
            Triple("override", QUERIES, mapOf("probe/Custom.java" to "package probe; class Custom extends net.minecraft.world.entity.LivingEntity { @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getLootTable() {return null;} }")),
            Triple("reference", QUERIES, mapOf("probe/Ref.java" to "package probe; class Ref { java.util.function.Supplier<net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable>> x(net.minecraft.world.entity.LivingEntity e) {return e::getLootTable;} }")),
            Triple("hook", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(targets=\"net.minecraft.world.entity.Mob\") class Hook { @org.spongepowered.asm.mixin.injection.Inject(method=\"getLootTable\") void hook() {} }")),
            Triple("shadow-field", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.Mob.class) class Hook { @org.spongepowered.asm.mixin.Shadow private net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> lootTable; }")),
            Triple("inferred-accessor", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.level.storage.loot.LootTable.class) abstract class Hook { @org.spongepowered.asm.mixin.gen.Accessor abstract java.util.List<net.minecraft.world.level.storage.loot.LootPool> getPools(); }")),
            Triple("binary-holder-hook", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(targets=\"net.minecraft.server.ReloadableServerRegistries\$Holder\") class Hook { @org.spongepowered.asm.mixin.injection.Inject(method=\"Lnet/minecraft/server/ReloadableServerRegistries\$Holder;getLootTable(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/level/storage/loot/LootTable;\") void hook() {} }")),
            Triple("constant-hook", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.Mob.class) class Hook { static final String METHOD=\"getLootTable\"; @org.spongepowered.asm.mixin.injection.Inject(method=METHOD) void hook() {} }")),
            Triple("shadow-prefix", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.Mob.class) abstract class Hook { @org.spongepowered.asm.mixin.Shadow(prefix=\"shadow\$\") public abstract net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> shadow\$getLootTable(); }")),
            Triple("constant-invocation", QUERIES, mapOf("probe/Hook.java" to "package probe; @org.spongepowered.asm.mixin.Mixin(probe.Use.class) class Hook { static final String TARGET=\"Lnet/minecraft/world/entity/LivingEntity;getLootTable()Lnet/minecraft/resources/ResourceKey;\"; @org.spongepowered.asm.mixin.injection.Inject(method=\"query\", at=@org.spongepowered.asm.mixin.injection.At(value=\"INVOKE\",target=TARGET)) void hook() {} }"))
        )
        for ((name, source, extra) in cases) {
            val f = fixture(name, source, extra); val before = f.units.map(LexicalPreservingPrinter::print)
            assertFailsWith<IllegalArgumentException>(name) { Neo2612EntityLootQueries(f.root, f.units, f.solver, Neo2612GeneratedMixins()) }
            assertEquals(before, f.units.map(LexicalPreservingPrinter::print))
        }
        for (path in listOf("src/main/resources/data/minecraft/loot_table/entities/sheep.json", "src/main/java/com/modporter/generated/example/v2612/entityloot/LegacyEntityLoot.java")) {
            val f = fixture("collision-${path.hashCode()}"); put(f.root, path, "// user owned")
            assertFailsWith<IllegalArgumentException> { Neo2612EntityLootQueries(f.root, f.units, f.solver, Neo2612GeneratedMixins()) }
        }
    }

    @Test fun `registrate block callback inference is ignored but possible entity inference refuses`() {
        fun sources(name: String, base: String, loot: String) = mapOf(
            "com/tterrag/registrate/builders/Builder.java" to """
                package com.tterrag.registrate.builders;
                import com.tterrag.registrate.providers.DataGenContext;
                import com.tterrag.registrate.util.nullness.NonNullBiConsumer;
                public interface Builder<R, T extends R> {
                    <D> void setData(ProviderType<? extends D> type, NonNullBiConsumer<DataGenContext<R, T>, D> callback);
                }
            """,
            "com/tterrag/registrate/util/nullness/NonNullBiConsumer.java" to """
                package com.tterrag.registrate.util.nullness;
                public interface NonNullBiConsumer<A, B> { void accept(A first, B second); }
            """,
            "com/tterrag/registrate/providers/DataGenContext.java" to """
                package com.tterrag.registrate.providers;
                public final class DataGenContext<R, E extends R> { public E getEntry() { return null; } }
            """,
            "com/tterrag/registrate/builders/Block.java" to """
                package com.tterrag.registrate.builders;
                public class Block { public Object getLootTable() { return null; } }
            """,
            "com/tterrag/registrate/builders/ProviderType.java" to """
                package com.tterrag.registrate.builders;
                public class ProviderType<D> { public static final ProviderType<LootProvider> LOOT = null; }
            """,
            "com/tterrag/registrate/builders/LootProvider.java" to """
                package com.tterrag.registrate.builders;
                public class LootProvider {
                    public <L extends LootTables> void addLootAction(LootType<L> type, Consumer<L> action) {}
                }
            """,
            "com/tterrag/registrate/builders/Consumer.java" to """
                package com.tterrag.registrate.builders;
                public interface Consumer<V> { void accept(V value); }
            """,
            "com/tterrag/registrate/builders/LootType.java" to """
                package com.tterrag.registrate.builders;
                public class LootType<L extends LootTables> {
                    public static final LootType<BlockLootTables> BLOCK = null;
                }
            """,
            "com/tterrag/registrate/builders/LootTables.java" to """
                package com.tterrag.registrate.builders;
                public class LootTables {}
            """,
            "com/tterrag/registrate/builders/BlockLootTables.java" to """
                package com.tterrag.registrate.builders;
                public class BlockLootTables extends LootTables {}
            """,
            "com/tterrag/registrate/builders/$name.java" to """
                package com.tterrag.registrate.builders;
                import net.minecraft.world.entity.LivingEntity;
                public class $name<T extends $base> implements Builder<$base, T> {
                    public void loot() {
                        setData(ProviderType.LOOT, (ctx, prov) -> prov.addLootAction(LootType.BLOCK, table -> {
                            if ($loot) System.out.println(table);
                        }));
                    }
                }
            """
        )

        val block = fixture("registrate-block", "package probe; class Use {}",
            sources("BlockBuilder", "Block", "ctx.getEntry().getLootTable() != null"))
        val before = block.units.map(LexicalPreservingPrinter::print)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityLootQueries(block.root, block.units, block.solver, mixins)
        assertTrue(block.units.flatMap(rule::plan).isEmpty())
        assertTrue(rule.generated().isEmpty())
        assertTrue(mixins.registered(block.root).isEmpty())
        assertEquals(before, block.units.map(LexicalPreservingPrinter::print))

        val entity = fixture("registrate-entity", "package probe; class Use {}",
            sources("EntityBuilder", "LivingEntity", "ctx.getEntry().getLootTable() != null"))
        val entityBefore = entity.units.map(LexicalPreservingPrinter::print)
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityLootQueries(entity.root, entity.units, entity.solver, Neo2612GeneratedMixins())
        }
        assertContains(failure.message.orEmpty().lowercase(), "entity loot")
        assertEquals(entityBefore, entity.units.map(LexicalPreservingPrinter::print))
    }

    @Test fun `unrelated native mixin hook does not claim the entity loot query`() {
        val f = fixture("other-hook", extra = mapOf("probe/Hook.java" to
            "package probe; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.LivingEntity.class) class Hook { @org.spongepowered.asm.mixin.injection.Inject(method=\"heal\") void hook() {} }"))
        val rule = Neo2612EntityLootQueries(f.root, f.units, f.solver, Neo2612GeneratedMixins())
        assertEquals(3, rule.plan(f.units.first()).size)
        assertTrue(rule.plan(f.units.last()).isEmpty())
    }

    @Test fun `direct getLootTable stored in a closed local table and project helper succeeds while external escape fails`() {
        val okSource = """
            package probe;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.server.ReloadableServerRegistries;
            import net.minecraft.world.level.storage.loot.LootParams;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.item.ItemStack;
            import java.util.function.Consumer;
            public interface Use {
                static void save(LivingEntity boss, ReloadableServerRegistries.Holder tables, LootParams params, Consumer<ItemStack> out, Use helper) {
                    LootTable table = tables.getLootTable(boss.getLootTable());
                    table.getRandomItems(params, out);
                    helper.fill(params, table, out);
                    helper.fillContainer(params, table, container, 7L);
                }
                static net.minecraft.world.Container container;
                default void fill(LootParams params, LootTable table, Consumer<ItemStack> out) {
                    table.getRandomItems(params, out);
                }
                default void fillContainer(LootParams params, LootTable table, net.minecraft.world.Container c, long seed) {
                    table.fill(c, params, seed);
                }
            }
        """
        val f = fixture("direct-closed", source = okSource)
        val rule = Neo2612EntityLootQueries(f.root, f.units, f.solver, Neo2612GeneratedMixins())
        val unit = f.units.single()
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "LegacyEntityLoot.getLootTable(tables, com.modporter.generated.example.v2612.entityloot.LegacyEntityLoot.getLootTable(boss))")

        val bad = fixture("direct-escaped", source = okSource.replace("helper.fill(params, table, out);", "System.out.println(table);"))
        assertFailsWith<IllegalArgumentException> {
            Neo2612EntityLootQueries(bad.root, bad.units, bad.solver, Neo2612GeneratedMixins())
        }
    }

    @Test fun `Mob getDefaultLootTable overrides and EntityType getDefaultLootTable calls transport cleanly`() {
        val mobSource = """
            package probe;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.level.storage.loot.LootTable;
            public class CustomMob extends Mob {
                boolean clone;
                @Override public ResourceKey<LootTable> getDefaultLootTable() {
                    return !clone ? super.getDefaultLootTable() : null;
                }
                static ResourceKey<LootTable> keyOf(EntityType<?> type) {
                    return type.getDefaultLootTable();
                }
            }
        """
        val mixins = Neo2612GeneratedMixins()
        val f = fixture("mob-default-loot", source = mobSource)
        val rule = Neo2612EntityLootQueries(f.root, f.units, f.solver, mixins)
        val unit = f.units.single()
        (rule.plan(unit) + rule.lateActions(unit)).forEach { it() }
        val printed = rule.printed(unit, LexicalPreservingPrinter.print(unit))
        assertContains(printed, "LegacyEntityLootMobAccess.DefaultOwner")
        assertContains(printed, "this.getType().getDefaultLootTable().orElse(null)")
        assertContains(printed, "type.getDefaultLootTable().orElse(null)")
        assertContains(printed, "defaultLootTable()")
        assertTrue(rule.generated().keys.any { it.fileName.toString() == "LegacyEntityLootMobAccess.java" })
        assertTrue(mixins.registered(f.root).any { it.name == "LegacyEntityLootDefaultMobMixin" })
    }

    @Test fun `direct return of LivingEntity getLootTable location unwraps Optional with BuiltInLootTables EMPTY`() {
        val wrapper = """
            package probe;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.LivingEntity;
            public class ExpandLivingEntity {
                public static ResourceLocation getLootTable(LivingEntity internal) {
                    return internal.getLootTable().location();
                }
            }
        """
        val mixins = Neo2612GeneratedMixins()
        val f = fixture("direct-return-loot-id", source = wrapper)
        val rule = Neo2612EntityLootQueries(f.root, f.units, f.solver, mixins)
        val unit = f.units.single()
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "return internal.getLootTable().map(net.minecraft.resources.ResourceKey::identifier).orElse(net.minecraft.resources.Identifier.withDefaultNamespace(\"empty\"));")
        assertTrue(rule.generated().isEmpty())
        assertTrue(mixins.registered(f.root).isEmpty())
    }

    companion object {
        private val QUERIES = """
            package probe;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.server.ReloadableServerRegistries;
            import net.minecraft.world.level.storage.loot.LootParams;
            import net.minecraft.world.item.ItemStack;
            import java.util.function.Consumer;
            public class Use {
                public static void query(LivingEntity entity, ReloadableServerRegistries.Holder tables, LootParams params, Consumer<ItemStack> out, boolean twice) {
                    // Capture remains before the caller's branches
                    ResourceLocation id = entity.getLootTable().location();
                    tables.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)).getRandomItems(params, out);
                    if (twice) tables.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)).getRandomItems(params, out);
                }
                public static void other(Unrelated unrelated) { unrelated.getLootTable(); }
            }
            class Unrelated { String getLootTable() { return "other"; } }
        """.trimIndent()
    }
}
