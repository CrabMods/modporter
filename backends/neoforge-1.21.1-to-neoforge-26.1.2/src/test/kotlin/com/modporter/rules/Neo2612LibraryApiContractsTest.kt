package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Villager professions, two-argument registry lookups, JSON reload listeners and global render state helpers (MMLib round). */
class Neo2612LibraryApiContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { interface Reference<T> extends Holder<T> { T value(); } }",
            "net/minecraft/core/HolderGetter.java" to """
                package net.minecraft.core;
                import java.util.Optional;
                import net.minecraft.resources.ResourceKey;
                public interface HolderGetter<T> {
                    Optional<Holder.Reference<T>> get(ResourceKey<T> key);
                    interface Provider {
                        <T> Optional<HolderGetter<T>> lookup(ResourceKey<? extends Registry<? extends T>> key);
                        default <T> Optional<Holder.Reference<T>> get(ResourceKey<? extends Registry<? extends T>> registry, ResourceKey<T> key) { return null; }
                    }
                }""".trimIndent(),
            "net/minecraft/world/entity/npc/VillagerProfession.java" to """
                package net.minecraft.world.entity.npc;
                public record VillagerProfession(String name) {
                    public static final VillagerProfession NONE = new VillagerProfession("none");
                    public static final VillagerProfession FARMER = new VillagerProfession("farmer");
                    public java.util.Set<String> requestedItems() { return null; }
                }""".trimIndent(),
            "net/minecraft/world/entity/npc/VillagerData.java" to """
                package net.minecraft.world.entity.npc;
                public class VillagerData { public VillagerProfession getProfession() { return null; } }""".trimIndent(),
            "net/minecraft/world/entity/npc/VillagerHolder.java" to """
                package net.minecraft.world.entity.npc;
                public interface VillagerHolder { VillagerData getVillagerData(); }""".trimIndent(),
            "com/google/gson/JsonElement.java" to "package com.google.gson; public abstract class JsonElement {}",
            "com/google/gson/Gson.java" to "package com.google.gson; public class Gson {}",
            "net/minecraft/server/packs/resources/ResourceManager.java" to "package net.minecraft.server.packs.resources; public interface ResourceManager {}",
            "net/minecraft/util/profiling/ProfilerFiller.java" to "package net.minecraft.util.profiling; public interface ProfilerFiller {}",
            "net/minecraft/server/packs/resources/SimplePreparableReloadListener.java" to """
                package net.minecraft.server.packs.resources;
                public abstract class SimplePreparableReloadListener<T> {
                    protected abstract T prepare(ResourceManager manager, net.minecraft.util.profiling.ProfilerFiller profiler);
                    protected abstract void apply(T value, ResourceManager manager, net.minecraft.util.profiling.ProfilerFiller profiler);
                }""".trimIndent(),
            "net/minecraft/server/packs/resources/SimpleJsonResourceReloadListener.java" to """
                package net.minecraft.server.packs.resources;
                import java.util.Map;
                import com.google.gson.*;
                import net.minecraft.resources.ResourceLocation;
                public abstract class SimpleJsonResourceReloadListener extends SimplePreparableReloadListener<Map<ResourceLocation, JsonElement>> {
                    public SimpleJsonResourceReloadListener(Gson gson, String directory) {}
                    protected Map<ResourceLocation, JsonElement> prepare(ResourceManager manager, net.minecraft.util.profiling.ProfilerFiller profiler) { return null; }
                    public static void scanDirectory(ResourceManager manager, String directory, Gson gson, Map<ResourceLocation, JsonElement> output) {}
                }""".trimIndent(),
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public static Object getPositionTexShader() { return null; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/entity/npc/Villager.java" to "package net.minecraft.world.entity.npc; public class Villager { public boolean wantsToPickUp(net.minecraft.world.item.ItemStack stack) { return false; } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/Redirect.java" to "package org.spongepowered.asm.mixin.injection; public @interface Redirect { String[] method(); At at(); }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> { public R getReturnValue() { return null; } }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                public class RenderSystem {
                    public static void setShader(java.util.function.Supplier<Object> shader) {}
                    public static void setShaderTexture(int unit, net.minecraft.resources.ResourceLocation texture) {}
                    public static void setShaderColor(float red, float green, float blue, float alpha) {}
                }""".trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `villager profession comparisons become key tests and other reads the holder value`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Trades.java", """
            package example;
            import net.minecraft.world.entity.npc.*;
            class Trades {
                boolean farmer(VillagerHolder owner) { return owner.getVillagerData().getProfession() == VillagerProfession.FARMER; }
                boolean other(VillagerHolder owner) { return VillagerProfession.NONE != owner.getVillagerData().getProfession(); }
                Object items(VillagerHolder owner) { return owner.getVillagerData().getProfession().requestedItems(); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        // The wildcard-imported constant owner moved package, so the type pass qualifies it.
        val owner = "net.minecraft.world.entity.npc.villager.VillagerProfession"
        assertTrue(output.contains("return owner.getVillagerData().profession().is($owner.FARMER);"), output)
        assertTrue(output.contains("return !owner.getVillagerData().profession().is($owner.NONE);"), output)
        assertTrue(output.contains("return owner.getVillagerData().profession().value().requestedItems();"), output)
    }

    @Test fun `two-argument registry lookups become the 1_21_1 default body`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.resources.ResourceKey;
            class Loot {
                private final ResourceKey<String> key = null;
                Object find(HolderGetter.Provider provider, ResourceKey<Registry<String>> registry) {
                    return provider.get(registry, this.key);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText().replace("flatMap( ", "flatMap(")
        assertTrue(output.contains("return provider.lookup(registry).flatMap(modporterRegistry -> modporterRegistry.get(this.key));"), output)
    }

    @Test fun `a registry lookup key with evaluation effects fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.resources.ResourceKey;
            class Loot {
                ResourceKey<String> next() { return null; }
                Object find(HolderGetter.Provider provider, ResourceKey<Registry<String>> registry) { return provider.get(registry, next()); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "capturable read without evaluation effects" in it }, result.errors.joinToString())
    }

    @Test fun `json reload listeners extend the generated 1_21_1 base`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Rules.java", """
            package example;
            import java.util.Map;
            import com.google.gson.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
            import net.minecraft.util.profiling.ProfilerFiller;
            class Rules extends SimpleJsonResourceReloadListener {
                Rules() { super(new Gson(), "example/rules"); }
                @Override protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
                    SimpleJsonResourceReloadListener.scanDirectory(manager, "other", new Gson(), files);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val base = "com.modporter.generated.example.v2612.resources.LegacySimpleJsonResourceReloadListener"
        assertTrue(output.contains("class Rules extends $base {"), output)
        assertTrue(output.contains("$base.scanDirectory(manager, \"other\", new Gson(), files);"), output)
        assertFalse(output.contains("import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;"), output)
        val generated = source.resolve("src/main/java/${base.replace('.', '/')}.java").readText()
        assertTrue(generated.contains("input.setStrictness(Strictness.LEGACY_STRICT);"), generated)
        assertTrue(generated.contains("extends SimplePreparableReloadListener<Map<Identifier, JsonElement>>"), generated)
    }

    @Test fun `a json reload listener used as a type fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Holder.java", """
            package example;
            import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
            class Holder { SimpleJsonResourceReloadListener listener; }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "as a type needs its own transport" in it }, result.errors.joinToString())
    }

    @Test fun `uncalled global render state helpers are withheld and listed`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/RenderUtils.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.resources.ResourceLocation;
            public class RenderUtils {
                /** Binds a texture. */
                public static void bindTexture(ResourceLocation texture) {
                    RenderSystem.setShader(GameRenderer::getPositionTexShader);
                    RenderSystem.setShaderTexture(0, texture);
                }
                public static void setup(ResourceLocation texture, float red, float green, float blue, float alpha) {
                    bindTexture(texture);
                    RenderSystem.setShaderColor(red, green, blue, alpha);
                }
                public static void setColorRGBA(int color) {
                    float a = alpha(color) / 255.0F;
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, a);
                }
                public static int alpha(int c) { return (c >> 24) & 0xFF; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("bindTexture") || output.contains("setup(") || output.contains("setColorRGBA") || output.contains("RenderSystem"), output)
        assertTrue(output.contains("public static int alpha(int c) { return (c >> 24) & 0xFF; }"), output)
        val manifest = source.resolve("src/main/resources/META-INF/modporter/withheld-members.json").readText()
        assertTrue(manifest.contains("\"method\": \"setup\"") && manifest.contains("net.minecraft.resources.ResourceLocation"), manifest)
        assertEquals(3, result.notes.count { it.section == "Withheld global render state helper" }, result.notes.joinToString())
    }

    @Test fun `a called global render state helper fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/RenderUtils.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            public class RenderUtils {
                public static void tint(float red) { RenderSystem.setShaderColor(red, 1.0F, 1.0F, 1.0F); }
                void draw() { tint(0.5F); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "global render state helper" in it && "tint" in it }, result.errors.joinToString())
    }

    @Test fun `an inject into a vanilla method that gained parameters takes them unused`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/VillagerMixin.java", """
            package example;
            import net.minecraft.world.entity.npc.Villager;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Villager.class)
            abstract class VillagerMixin {
                @Inject(method = "wantsToPickUp", at = @At("TAIL"), cancellable = true)
                private void onPickUp(ItemStack stack, CallbackInfoReturnable<Boolean> ci) {}
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("private void onPickUp(net.minecraft.server.level.ServerLevel modporterArg0, ItemStack stack, CallbackInfoReturnable<Boolean> ci) {}"), file.readText())
        assertEquals(1, result.notes.count { it.section == "Mixin handler retargeted" }, result.notes.joinToString())
    }

    @Test fun `another injector into a vanilla method that gained parameters fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/VillagerMixin.java", """
            package example;
            import net.minecraft.world.entity.npc.Villager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            @Mixin(Villager.class)
            abstract class VillagerMixin {
                @Redirect(method = "wantsToPickUp", at = @At("TAIL"))
                private boolean redirect() { return true; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "only a name-only @Inject has a proven transport" in it }, result.errors.joinToString())
    }
}