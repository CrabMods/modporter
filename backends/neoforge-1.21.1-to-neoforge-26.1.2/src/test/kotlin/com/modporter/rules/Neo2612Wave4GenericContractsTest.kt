package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612Wave4GenericContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, relative: String, source: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun migrate(sources: Map<String, String>): Pair<Path, Map<String, String>> {
        val id = temp.toFile().list()?.size ?: 0
        val work = temp.resolve("case-$id")
        val api = work.resolve("api")
        apiStubs().forEach { (k, v) -> put(api, k, v) }
        val project = work.resolve("project")
        put(project, "gradle.properties", "mod_id=example\n")
        val files = sources.mapValues { (rel, text) -> put(project, "src/main/java/$rel", text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"),
            PlatformCoordinate("neoforge", "26.1.2")
        )
        val result = Neo2612ApiTypesPass(MigrationEngine.context(route, allowExperimental = true), { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        return project to files.mapValues { (_, p) -> p.readText() }
    }

    private fun apiStubs(): Map<String, String> = mapOf(
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); }",
        "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
        "net/minecraft/world/item/crafting/RecipeManager.java" to "package net.minecraft.world.item.crafting; public class RecipeManager {}",
        "net/neoforged/neoforge/event/entity/EntityTeleportEvent.java" to """
            package net.neoforged.neoforge.event.entity;
            import net.minecraft.world.entity.LivingEntity;
            public class EntityTeleportEvent {
                public static class ChorusFruit extends EntityTeleportEvent {
                    public net.minecraft.world.entity.LivingEntity getEntityLiving() { return null; }
                }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
        "net/neoforged/neoforge/client/event/RecipesUpdatedEvent.java" to """
            package net.neoforged.neoforge.client.event;
            import net.minecraft.world.item.crafting.RecipeManager;
            public class RecipesUpdatedEvent {
                public RecipeManager getRecipeManager() { return null; }
            }
        """,
        "net/neoforged/neoforge/fluids/FluidStack.java" to "package net.neoforged.neoforge.fluids; public class FluidStack {}",
        "net/neoforged/neoforge/fluids/crafting/FluidIngredient.java" to """
            package net.neoforged.neoforge.fluids.crafting;
            import java.util.Arrays;
            import net.minecraft.core.Holder;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.fluids.FluidStack;
            public abstract class FluidIngredient {
                public static FluidIngredient empty() { return null; }
                public static FluidIngredient of() { return null; }
                public static FluidIngredient single(FluidStack s) { return null; }
                public static FluidIngredient single(Fluid f) { return null; }
                public static FluidIngredient single(Holder<Fluid> h) { return null; }
                public static FluidIngredient tag(TagKey<Fluid> t) { return null; }
                public boolean isEmpty() { return false; }
                public boolean hasNoFluids() { return false; }
                public FluidStack[] getStacks() { return new FluidStack[0]; }
            }
        """,
        "net/neoforged/neoforge/fluids/crafting/SingleFluidIngredient.java" to """
            package net.neoforged.neoforge.fluids.crafting;
            import net.minecraft.core.Holder;
            import net.minecraft.world.level.material.Fluid;
            public class SingleFluidIngredient extends FluidIngredient {
                public SingleFluidIngredient(Holder<Fluid> fluid) {}
                public Holder<Fluid> fluid() { return null; }
            }
        """,
        "net/neoforged/neoforge/fluids/crafting/TagFluidIngredient.java" to """
            package net.neoforged.neoforge.fluids.crafting;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.material.Fluid;
            public class TagFluidIngredient extends FluidIngredient {
                public TagFluidIngredient(TagKey<Fluid> tag) {}
                public TagKey<Fluid> tag() { return null; }
            }
        """,
        "net/neoforged/neoforge/fluids/crafting/CompoundFluidIngredient.java" to """
            package net.neoforged.neoforge.fluids.crafting;
            import java.util.List;
            import java.util.stream.Stream;
            public class CompoundFluidIngredient extends FluidIngredient {
                public static FluidIngredient of(Stream<FluidIngredient> s) { return null; }
                public static FluidIngredient of(List<FluidIngredient> l) { return null; }
                public List<FluidIngredient> children() { return List.of(); }
            }
        """,
        "net/neoforged/neoforge/fluids/crafting/SizedFluidIngredient.java" to """
            package net.neoforged.neoforge.fluids.crafting;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.fluids.FluidStack;
            public class SizedFluidIngredient {
                public static SizedFluidIngredient of(Fluid f, int amount) { return null; }
                public static SizedFluidIngredient of(FluidStack s) { return null; }
                public static SizedFluidIngredient of(TagKey<Fluid> t, int amount) { return null; }
                public FluidStack[] getFluids() { return new FluidStack[0]; }
            }
        """
    )

    @Test
    fun `ChorusFruit teleport, RecipesUpdatedEvent, and FluidIngredient contracts migrate without reflection`() {
        val sample = """
            package example;
            import java.util.List;
            import java.util.function.BiFunction;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import java.util.stream.Stream;
            import net.minecraft.core.Holder;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.crafting.RecipeManager;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.client.event.RecipesUpdatedEvent;
            import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
            import net.neoforged.neoforge.fluids.FluidStack;
            import net.neoforged.neoforge.fluids.crafting.CompoundFluidIngredient;
            import net.neoforged.neoforge.fluids.crafting.FluidIngredient;
            import net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient;
            import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
            import net.neoforged.neoforge.fluids.crafting.TagFluidIngredient;

            public class Wave4NeoContracts {
                @interface Marker { Class<?> value(); }

                @Marker(EntityTeleportEvent.ChorusFruit.class)
                static LivingEntity onChorus(EntityTeleportEvent.ChorusFruit ev) {
                    return ev.getEntityLiving();
                }

                static void onRecipes(RecipesUpdatedEvent ev, Function<Supplier<RecipeManager>, Void> sink) {
                    RecipeManager direct = ev.getRecipeManager();
                    sink.apply(() -> ev.getRecipeManager());
                    sink.apply(ev::getRecipeManager);
                }

                static <T> T mapFluid(
                    Function<FluidStack, T> fFn,
                    BiFunction<TagKey<Fluid>, Integer, T> tFn,
                    Function<Stream<T>, T> cFn
                ) { return null; }

                static void exerciseFluids(
                    Fluid f, Holder<Fluid> h, FluidStack fs, TagKey<Fluid> tag,
                    FluidIngredient fi, SizedFluidIngredient sfi, List<FluidIngredient> list
                ) {
                    var e1 = FluidIngredient.empty();
                    var e2 = FluidIngredient.of();
                    var s1 = FluidIngredient.single(fs);
                    var s2 = FluidIngredient.single(f);
                    var s3 = FluidIngredient.single(h);
                    var t1 = FluidIngredient.tag(tag);
                    var n1 = new SingleFluidIngredient(h);
                    var n2 = new TagFluidIngredient(tag);
                    boolean b1 = fi.isEmpty();
                    boolean b2 = fi.hasNoFluids();
                    var st = fi.getStacks();
                    var compList = CompoundFluidIngredient.of(list);
                    var szNative = SizedFluidIngredient.of(f, 100);
                    var szStack = SizedFluidIngredient.of(fs);
                    var szTag = SizedFluidIngredient.of(tag, 500);
                    var szFluids = sfi.getFluids();
                    FluidIngredient r1 = mapFluid(
                        x -> FluidIngredient.single(x),
                        (tk, amt) -> FluidIngredient.tag(tk),
                        CompoundFluidIngredient::of
                    );
                    SizedFluidIngredient r2 = mapFluid(
                        x -> SizedFluidIngredient.of(x),
                        SizedFluidIngredient::of,
                        s -> null
                    );
                    String desc = switch (fi) {
                        case TagFluidIngredient tfi -> tfi.tag().toString();
                        case SingleFluidIngredient sfiCase -> sfiCase.fluid().value().toString();
                        default -> "other";
                    };
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave4NeoContracts.java" to sample))
        val out = migrated.getValue("example/Wave4NeoContracts.java")
        val fluidHelper = "com.modporter.generated.example.v2612.fluids.LegacyFluidIngredientAdapters"
        val eventHelper = "com.modporter.generated.example.v2612.client.LegacyRecipesUpdatedAdapters"

        assertContains(out, "@Marker(net.neoforged.neoforge.event.entity.EntityTeleportEvent.ItemConsumption.class)")
        assertContains(out, "onChorus(net.neoforged.neoforge.event.entity.EntityTeleportEvent.ItemConsumption ev)")
        assertFalse("EntityTeleportEvent.ChorusFruit" in out, out)

        assertContains(out, "import net.neoforged.neoforge.client.event.RecipesReceivedEvent;")
        assertContains(out, "onRecipes(RecipesReceivedEvent ev,")
        assertContains(out, "$eventHelper.getRecipeManager(ev)")
        assertContains(out, "() -> $eventHelper.getRecipeManager(ev)")
        assertFalse("RecipesUpdatedEvent" in out, out)

        assertContains(out, "$fluidHelper.empty()")
        assertContains(out, "$fluidHelper.single(fs)")
        assertContains(out, "$fluidHelper.single(f)")
        assertContains(out, "$fluidHelper.single(h)")
        assertContains(out, "$fluidHelper.tag(tag)")
        assertContains(out, "$fluidHelper.isEmpty(fi)")
        assertContains(out, "$fluidHelper.hasNoFluids(fi)")
        assertContains(out, "$fluidHelper.getStacks(fi)")
        assertContains(out, "CompoundFluidIngredient.of(list)")
        assertContains(out, "SizedFluidIngredient.of(f, 100)")
        assertContains(out, "$fluidHelper.sizedOf(fs)")
        assertContains(out, "$fluidHelper.sizedOfTag(tag, 500)")
        assertContains(out, "$fluidHelper.getFluids(sfi)")
        assertContains(out, "$fluidHelper::compoundOf")
        assertContains(out, "$fluidHelper::sizedOfTag")
        assertContains(out, "SimpleFluidIngredient tfi when tfi.fluidSet().unwrapKey().isPresent()")
        assertContains(out, "tfi.fluidSet().unwrapKey().orElseThrow()")
        assertContains(out, "SimpleFluidIngredient sfiCase when sfiCase.fluidSet().unwrapKey().isEmpty() && sfiCase.fluidSet().size() == 1")
        assertContains(out, "sfiCase.fluidSet().get(0)")
        assertFalse("SingleFluidIngredient" in out, out)
        assertFalse("TagFluidIngredient" in out, out)

        val genFluid = project.resolve("src/main/java/com/modporter/generated/example/v2612/fluids/LegacyFluidIngredientAdapters.java")
        val genEvent = project.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyRecipesUpdatedAdapters.java")
        assertTrue(genFluid.isRegularFile(), "Missing generated $genFluid")
        assertTrue(genEvent.isRegularFile(), "Missing generated $genEvent")
        assertFalse("java.lang.reflect" in genFluid.readText())
        assertFalse("java.lang.reflect" in genEvent.readText())
    }
}
