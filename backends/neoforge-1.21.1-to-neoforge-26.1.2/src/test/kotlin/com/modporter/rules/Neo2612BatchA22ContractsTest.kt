package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneralContracts
import com.modporter.rules.neoforge1211to2612.Neo2612VillagerProfessions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA22ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>) {
        val stubs = temp.resolve("stubs-${project.fileName}").createDirectories()
        api.forEach { (k, v) -> put(stubs, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    @Test fun `an unresolved recipe-type comparison does not claim the villager getter`() {
        val api = temp.resolve("api").createDirectories()
        put(api, "net/minecraft/world/item/crafting/RecipeType.java", """
            package net.minecraft.world.item.crafting;
            public interface RecipeType<R> {}
        """)
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), ReflectionTypeSolver())
        val config = ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver))
        val parser = JavaParser(config)
        val source = """
            package example;
            import net.minecraft.world.item.crafting.RecipeType;
            class Example {
                boolean matches(ExternalPair pair, RecipeType<?> type) {
                    return pair.getSecond().getType() == type;
                }
            }
        """.trimIndent()

        val recipe = parser.parse(source).result.orElseThrow()
        assertTrue(Neo2612VillagerProfessions.plan(recipe, solver).isEmpty())

        val unknown = parser.parse(source.replace("RecipeType<?> type", "Object type")).result.orElseThrow()
        assertFailsWith<IllegalArgumentException> { Neo2612VillagerProfessions.plan(unknown, solver) }
    }

    @Test fun `replaced ingredient calls are left to their recipe adapters`() {
        val project = temp.resolve("profile").createDirectories()
        put(project, "gradle.properties", "mod_id=example")
        val api = temp.resolve("recipe-api").createDirectories()
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {}
        """)
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient {
                public ItemStack[] getItems() { return new ItemStack[0]; }
            }
        """)
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val source = """
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            class Preview {
                ItemStack[] render(Ingredient ingredient) { return ingredient.getItems(); }
            }
        """.trimIndent()

        val generic = parser.parse(source).result.orElseThrow()
        Neo2612GeneralContracts().plan(project, generic, solver, replaced = { false }).forEach { it() }
        assertContains(generic.toString(), "getItems(ingredient)")

        val replaced = parser.parse(source).result.orElseThrow()
        assertTrue(Neo2612GeneralContracts().plan(project, replaced, solver, replaced = { true }).isEmpty())
        assertContains(replaced.toString(), "ingredient.getItems()")
    }

    @Test fun `the criterion package move preserves the exact validator import`() {
        val project = temp.resolve("criteria").createDirectories()
        put(project, "gradle.properties", "mod_id=example")
        val source = put(project, "src/main/java/example/Trigger.java", """
            package example;
            import net.minecraft.advancements.critereon.CriterionValidator;
            public class Trigger {
                public void validate(CriterionValidator validator) {}
            }
        """)
        runPass(project, mapOf(
            "net/minecraft/advancements/critereon/CriterionValidator.java" to
                "package net.minecraft.advancements.critereon; public class CriterionValidator {}"
        ))

        val migrated = source.readText()
        assertContains(migrated, "import net.minecraft.world.level.storage.loot.ValidationContextSource;")
        assertContains(migrated, "validate(ValidationContextSource validator)")
        assertFalse(migrated.contains("CriterionValidator"))
    }

    @Test fun `batch A22 covers Registration shadowing, external EntityNbt invoker, kill, GameProfiles, ResolvableProfile, VillagerData, DyeItem, putLongArray, sendParticles, startRiding, killedEntity, and charTyped`() {
        val project = temp.resolve("proj-a22").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"example\"\n")
        put(project, "src/main/java/example/Registration.java", """
            package example;
            public class Registration {
                public static final Object ITEM = new Object();
                public static Object find() { return ITEM; }
            }
        """)
        put(project, "src/main/java/example/CustomEntity.java", """
            package example;
            import example.Registration;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.npc.VillagerData;
            import net.minecraft.world.entity.npc.VillagerProfession;
            import net.minecraft.world.entity.npc.VillagerType;
            public class CustomEntity extends Mob {
                public void useReg() {
                    Object a = Registration.ITEM;
                    Object b = Registration.find();
                }
                public void die(Entity other) {
                    kill();
                    other.kill();
                    getPassengers().forEach(Entity::kill);
                    startRiding(this, true);
                    convertTo(null, false);
                }
                @Override public boolean startRiding(Entity vehicle) {
                    return super.startRiding(vehicle);
                }
                @Override public boolean killedEntity(ServerLevel level, LivingEntity entity) {
                    return super.killedEntity(level, entity);
                }
                public VillagerData makeData(VillagerType t, VillagerProfession p) {
                    VillagerData d = new VillagerData(VillagerType.PLAINS, VillagerProfession.NONE, 1);
                    VillagerType cur = d.getType();
                    boolean plain = d.getType() == VillagerType.PLAINS;
                    VillagerType[] all = new VillagerType[] { VillagerType.DESERT, VillagerType.TAIGA };
                    d.setType(t);
                    d.setProfession(VillagerProfession.FARMER);
                    d.setLevel(2);
                    int lvl = d.getLevel();
                    return d;
                }
                public void externalLoad(Entity other, CompoundTag tag) {
                    other.readAdditionalSaveData(tag);
                    other.addAdditionalSaveData(tag);
                }
            }
        """)
        put(project, "src/main/java/example/MiscCalls.java", """
            package example;
            import com.mojang.authlib.GameProfile;
            import com.mojang.blaze3d.platform.GlStateManager;
            import com.mojang.brigadier.context.CommandContext;
            import net.minecraft.commands.arguments.GameProfileArgument;
            import net.minecraft.core.particles.ParticleOptions;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.item.DyeItem;
            import net.minecraft.world.item.component.ResolvableProfile;
            import java.util.Collection;
            import java.util.List;
            public class MiscCalls {
                public void run(
                    CommandContext<?> ctx,
                    ServerLevel level,
                    ServerPlayer sp,
                    ParticleOptions particle,
                    CompoundTag tag,
                    List<Long> longs,
                    DyeItem dye,
                    GameProfile gp
                ) throws Exception {
                    Collection<GameProfile> profiles = GameProfileArgument.getGameProfiles(ctx, "p");
                    ResolvableProfile rp = new ResolvableProfile(gp);
                    ClientboundSetCarriedItemPacket pkt = new ClientboundSetCarriedItemPacket(1);
                    int slot = pkt.getSlot();
                    GlStateManager._enableBlend();
                    level.sendParticles(sp, particle, true, 0, 0, 0, 1, 0, 0, 0, 0.1);
                    level.sendParticles(particle, true, 0, 0, 0, 1, 0, 0, 0, 0.1);
                    tag.putLongArray("k", longs);
                    DyeColor color = dye.getDyeColor();
                }
            }
        """)
        put(project, "src/main/java/example/CustomWidget.java", """
            package example;
            public class CustomWidget {
                public boolean charTyped(char codePoint, int modifiers) { return true; }
            }
        """)
        put(project, "src/main/java/example/CustomScreen.java", """
            package example;
            import net.minecraft.client.gui.screens.Screen;
            public class CustomScreen extends Screen {
                private final CustomWidget widget = new CustomWidget();
                @Override public boolean charTyped(char codePoint, int modifiers) {
                    return widget.charTyped(codePoint, modifiers);
                }
            }
        """)

        val api = mapOf(
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                import java.util.List;
                public class CompoundTag {
                    public void putLongArray(String k, long[] v) {}
                    public void putLongArray(String k, List<Long> v) {}
                }
            """,
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.server.level.ServerLevel;
                import java.util.List;
                public class Entity {
                    public List<Entity> getPassengers() { return List.of(); }
                    public void kill() {}
                    public boolean startRiding(Entity e, boolean force) { return true; }
                    public boolean killedEntity(ServerLevel level, LivingEntity entity) { return true; }
                    public void readAdditionalSaveData(CompoundTag tag) {}
                    public void addAdditionalSaveData(CompoundTag tag) {}
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { @Override public void kill() {} }",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
            "net/minecraft/world/entity/Mob.java" to """
                package net.minecraft.world.entity;
                public class Mob extends LivingEntity {
                    @Override public boolean startRiding(Entity e, boolean force) { return true; }
                    public <T extends Mob> T convertTo(EntityType<T> t, boolean keep) { return null; }
                }
            """,
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/minecraft/world/level/chunk/LevelChunk.java" to "package net.minecraft.world.level.chunk; public class LevelChunk {}",
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                import net.minecraft.core.particles.ParticleOptions;
                public class ServerLevel {
                    public <T extends ParticleOptions> void sendParticles(ServerPlayer p, T opt, boolean a, double x, double y, double z, int c, double dx, double dy, double dz, double s) {}
                    public <T extends ParticleOptions> void sendParticles(T opt, boolean a, double x, double y, double z, int c, double dx, double dy, double dz, double s) {}
                }
            """,
            "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer {}",
            "net/minecraft/core/particles/ParticleOptions.java" to "package net.minecraft.core.particles; public interface ParticleOptions {}",
            "com/mojang/authlib/GameProfile.java" to "package com.mojang.authlib; public class GameProfile {}",
            "com/mojang/brigadier/context/CommandContext.java" to "package com.mojang.brigadier.context; public class CommandContext<S> {}",
            "net/minecraft/commands/arguments/GameProfileArgument.java" to """
                package net.minecraft.commands.arguments;
                import com.mojang.authlib.GameProfile;
                import com.mojang.brigadier.context.CommandContext;
                import java.util.Collection;
                import java.util.List;
                public class GameProfileArgument {
                    public static Collection<GameProfile> getGameProfiles(CommandContext<?> ctx, String n) { return List.of(); }
                }
            """,
            "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public enum DyeColor { WHITE }",
            "net/minecraft/world/item/DyeItem.java" to "package net.minecraft.world.item; public class DyeItem { public DyeColor getDyeColor() { return DyeColor.WHITE; } }",
            "net/minecraft/world/item/component/ResolvableProfile.java" to "package net.minecraft.world.item.component; import com.mojang.authlib.GameProfile; public class ResolvableProfile { public ResolvableProfile(GameProfile p) {} }",
            "com/mojang/blaze3d/platform/GlStateManager.java" to "package com.mojang.blaze3d.platform; public class GlStateManager { public static void _enableBlend() {} }",
            "net/minecraft/network/protocol/game/ClientboundSetCarriedItemPacket.java" to "package net.minecraft.network.protocol.game; public class ClientboundSetCarriedItemPacket { public ClientboundSetCarriedItemPacket(int s) {} public int getSlot() { return 0; } }",
            "net/minecraft/world/entity/npc/VillagerType.java" to "package net.minecraft.world.entity.npc; public final class VillagerType { public static final VillagerType DESERT = new VillagerType(); public static final VillagerType PLAINS = new VillagerType(); public static final VillagerType TAIGA = new VillagerType(); }",
            "net/minecraft/world/entity/npc/VillagerProfession.java" to "package net.minecraft.world.entity.npc; public final class VillagerProfession { public static final VillagerProfession NONE = new VillagerProfession(); public static final VillagerProfession FARMER = new VillagerProfession(); }",
            "net/minecraft/world/entity/npc/VillagerData.java" to """
                package net.minecraft.world.entity.npc;
                public class VillagerData {
                    public VillagerData(VillagerType t, VillagerProfession p, int l) {}
                    public VillagerType getType() { return null; }
                    public VillagerProfession getProfession() { return null; }
                    public int getLevel() { return 1; }
                    public VillagerData setType(VillagerType t) { return this; }
                    public VillagerData setProfession(VillagerProfession p) { return this; }
                    public VillagerData setLevel(int l) { return this; }
                }
            """,
            "net/minecraft/client/gui/components/events/GuiEventListener.java" to """
                package net.minecraft.client.gui.components.events;
                public interface GuiEventListener {
                    default boolean charTyped(char codePoint, int modifiers) { return false; }
                }
            """,
            "net/minecraft/client/gui/screens/Screen.java" to """
                package net.minecraft.client.gui.screens;
                import net.minecraft.client.gui.components.events.GuiEventListener;
                public class Screen implements GuiEventListener {
                    @Override public boolean charTyped(char codePoint, int modifiers) { return false; }
                }
            """
        )

        runPass(project, api)

        val entityOut = project.resolve("src/main/java/example/CustomEntity.java").readText()
        assertTrue(entityOut.contains("example.Registration.ITEM"), entityOut)
        assertTrue(entityOut.contains("example.Registration.find()"), entityOut)
        assertTrue(entityOut.contains("modporterKillOnEitherSide();"), entityOut)
        assertTrue(entityOut.contains("LegacyServerCompat.kill(other)"), entityOut)
        assertTrue(entityOut.contains("LegacyServerCompat.kill(modporterEntity)"), entityOut)
        assertTrue(entityOut.contains("startRiding(this, true, true)") && !entityOut.contains("startRiding(this, true, true, true)"), entityOut)
        assertTrue(entityOut.contains("public boolean startRiding(Entity vehicle, boolean modporterForce, boolean modporterSendEvent)") &&
            entityOut.contains("super.startRiding(vehicle, modporterForce, modporterSendEvent)"), entityOut)
        assertTrue(entityOut.contains("LegacyServerCompat.convertTo(this, null, false)"), entityOut)
        assertTrue(entityOut.contains("killedEntity(ServerLevel level, LivingEntity entity, net.minecraft.world.damagesource.DamageSource modporterDamageSource)") &&
            entityOut.contains("super.killedEntity(level, entity, modporterDamageSource)"), entityOut)
        assertTrue(entityOut.contains("BuiltInRegistries.VILLAGER_TYPE.getOrThrow(") && entityOut.contains("BuiltInRegistries.VILLAGER_PROFESSION.getOrThrow("), entityOut)
        assertTrue(entityOut.contains("d.type().value()") && entityOut.contains("d.type().is("), entityOut)
        assertTrue(entityOut.contains("BuiltInRegistries.VILLAGER_TYPE.getValueOrThrow("), entityOut)
        assertTrue(entityOut.contains("d.withType(") && entityOut.contains("d.withProfession(") && entityOut.contains("d.withLevel(2)") && entityOut.contains("d.level()"), entityOut)
        assertTrue(entityOut.contains("LegacyEntityDataAccess) other)::modporter\$readAdditional") &&
            entityOut.contains("LegacyEntityDataAccess) other)::modporter\$saveAdditional"), entityOut)

        val miscOut = project.resolve("src/main/java/example/MiscCalls.java").readText()
        assertTrue(miscOut.contains("LegacyServerCompat.toGameProfiles(GameProfileArgument.getGameProfiles(ctx, \"p\"))"), miscOut)
        assertTrue(miscOut.contains("ResolvableProfile.createResolved(gp)"), miscOut)
        assertTrue(miscOut.contains("ClientboundSetHeldSlotPacket") && miscOut.contains("pkt.slot()"), miscOut)
        assertTrue(miscOut.contains("com.mojang.blaze3d.opengl.GlStateManager"), miscOut)
        assertTrue(miscOut.contains("level.sendParticles(sp, particle, true, false, 0, 0, 0, 1, 0, 0, 0, 0.1)"), miscOut)
        assertTrue(miscOut.contains("level.sendParticles(particle, true, false, 0, 0, 0, 1, 0, 0, 0, 0.1)"), miscOut)
        assertTrue(miscOut.contains("LegacyServerCompat.toLongArray(longs)"), miscOut)
        assertTrue(miscOut.contains("dye.components().getOrDefault(net.minecraft.core.component.DataComponents.DYE, net.minecraft.world.item.DyeColor.WHITE)"), miscOut)

        val screenOut = project.resolve("src/main/java/example/CustomScreen.java").readText()
        assertTrue(screenOut.contains("char codePoint = (char) modporterInput.codepoint();"), screenOut)
        assertTrue(screenOut.contains("LegacyCharacterModifiers.modifiers(modporterInput)"), screenOut)
        assertTrue(screenOut.contains("widget.charTyped(codePoint, modifiers)"), screenOut)
    }
}
