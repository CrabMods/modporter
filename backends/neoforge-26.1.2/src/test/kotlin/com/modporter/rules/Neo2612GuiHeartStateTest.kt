package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GuiHeartState
import com.modporter.rules.neoforge1211to2612.Neo2612GuiTintContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612GuiHeartStateTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val project: Path,
        val source: Path,
        val parser: JavaParser,
        val solver: CombinedTypeSolver
    )

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    /**
     * Exact admitted caller (sha256 4d957297f0bbcc8a201f4ff314d6bc56efd7f9eefd4c5bb50846b20105e00dc2)
     * and CustomHealth block (sha256 829403055d27a26a7b22d3e13dcf822127efb5cf74702b6670d316b32acf530b)
     * from ClientForgeEvents.java, including the source comment.
     */
    private val heartSource = """
        package com.starmeow.smc.events;

        import com.mojang.blaze3d.systems.RenderSystem;
        import com.starmeow.smc.StarMeowCraft;
        import com.starmeow.smc.init.PotionEffectRegistry;
        import net.minecraft.Util;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.Gui;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.util.Mth;
        import net.minecraft.util.RandomSource;
        import net.minecraft.world.effect.MobEffects;
        import net.minecraft.world.entity.ai.attributes.AttributeInstance;
        import net.minecraft.world.entity.ai.attributes.Attributes;
        import net.minecraft.world.entity.player.Player;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
        import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

        public class ClientForgeEvents {
            private static final ResourceLocation EFFECT_HEART = ResourceLocation.fromNamespaceAndPath(StarMeowCraft.MODID, "textures/gui/smc_effect_heart.png");
            private static int lastHealth;
            private static int displayHealth;
            private static long lastHealthTime;
            private static long healthBlinkTime;

            @SubscribeEvent
            public static void onPreRenderHUD(RenderGuiLayerEvent.Pre event) {
                Player player = Minecraft.getInstance().player;
                if (player != null) {
                    Minecraft mc = Minecraft.getInstance();
                    Gui gui = (Gui) mc.gui;
                    if (VanillaGuiLayers.PLAYER_HEALTH.equals(event.getName()) && !mc.options.hideGui && net.minecraft.client.Minecraft.getInstance().gameMode.canHurtPlayer() && !net.minecraft.client.Minecraft.getInstance().options.hideGui) {
                        if (player.hasEffect(PotionEffectRegistry.OVER_SPEED)) {
                            if (player.getEffect(PotionEffectRegistry.OVER_SPEED) != null && player.getEffect(PotionEffectRegistry.OVER_SPEED).getAmplifier() > 4) {
                                CustomHealth(event, 25);
                            }
                        }
                    }
                }
            }

            //From L_Ender's Cataclysm
            private static void CustomHealth(RenderGuiLayerEvent.Pre event, int back) {
                Player player = Minecraft.getInstance().player;
                RandomSource random = player.getRandom();
                Minecraft mc = Minecraft.getInstance();
                Gui gui = (Gui) mc.gui;
                GuiGraphics stack = event.getGuiGraphics();
                RenderSystem.enableBlend();
                int width = event.getGuiGraphics().guiWidth();
                int height = event.getGuiGraphics().guiHeight();
                event.setCanceled(true);
                RenderSystem.setShaderTexture(0, EFFECT_HEART);
                RenderSystem.enableBlend();
                int health = Mth.ceil(player.getHealth());
                int tickCount = gui.getGuiTicks();
                boolean highlight = healthBlinkTime > (long) tickCount && (healthBlinkTime - (long) tickCount) / 3L % 2L == 1L;
                if (health < lastHealth && player.invulnerableTime > 0) {
                    lastHealthTime = Util.getMillis();
                    healthBlinkTime = (long) (tickCount + 20);
                } else if (health > lastHealth && player.invulnerableTime > 0) {
                    lastHealthTime = Util.getMillis();
                    healthBlinkTime = (long) (tickCount + 10);
                }
                if (Util.getMillis() - lastHealthTime > 1000L) {
                    lastHealth = health;
                    displayHealth = health;
                    lastHealthTime = Util.getMillis();
                }
                lastHealth = health;
                int healthLast = displayHealth;
                AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
                float healthMax = (float) maxHealth.getValue();
                int absorbtion = Mth.ceil(player.getAbsorptionAmount());
                int healthRows = Mth.ceil((healthMax + (float) absorbtion) / 2.0F / 10.0F);
                int rowHeight = Math.max(10 - (healthRows - 2), 3);
                random.setSeed((long) (tickCount * 312871L));
                int left = width / 2 - 91;
                int top = height - gui.leftHeight;
                gui.leftHeight += healthRows * rowHeight;
                if (rowHeight != 10) {
                    gui.leftHeight += 10 - rowHeight;
                }
                int regen = -1;
                if (player.hasEffect(MobEffects.REGENERATION)) {
                    regen = tickCount % Mth.ceil(healthMax + 5.0F);
                }
                int TOP = player.level().getLevelData().isHardcore() ? 9 : 0;
                int BACKGROUND = highlight ? back : 16;
                int margin = 34;
                float absorbtionRemaining = (float) absorbtion;
                for (int i = Mth.ceil((healthMax + (float) absorbtion) / 2.0F) - 1; i >= 0; --i) {
                    int row = Mth.ceil((float) (i + 1) / 10.0F) - 1;
                    int x = left + i % 10 * 8;
                    int y = top - row * rowHeight;
                    if (health <= 4) {
                        y += random.nextInt(2);
                    }
                    if (i == regen) {
                        y -= 2;
                    }
                    stack.blit(EFFECT_HEART, x, y, BACKGROUND, TOP, 9, 9);
                    if (highlight) {
                        if (i * 2 + 1 < healthLast) {
                            stack.blit(EFFECT_HEART, x, y, margin, TOP, 9, 9);
                        } else if (i * 2 + 1 == healthLast) {
                            stack.blit(EFFECT_HEART, x, y, margin + 9, TOP, 9, 9);
                        }
                    }
                    if (absorbtionRemaining > 0.0F) {
                        if (absorbtionRemaining == (float) absorbtion && (float) absorbtion % 2.0F == 1.0F) {
                            stack.blit(EFFECT_HEART, x, y, margin + 9, TOP, 9, 9);
                            --absorbtionRemaining;
                        } else {
                            stack.blit(EFFECT_HEART, x, y, margin, TOP, 9, 9);
                            absorbtionRemaining -= 2.0F;
                        }
                    } else if (i * 2 + 1 < health) {
                        stack.blit(EFFECT_HEART, x, y, margin, TOP, 9, 9);
                    } else if (i * 2 + 1 == health) {
                        stack.blit(EFFECT_HEART, x, y, margin + 9, TOP, 9, 9);
                    }
                }
                RenderSystem.disableBlend();
                RenderSystem.setShaderTexture(0, EFFECT_HEART);
            }
        }
    """.trimIndent()

    private fun fixture(name: String, sourceText: String = heartSource): Fixture {
        val project = temp.resolve(name).createDirectories()
        val api = temp.resolve("$name-api").createDirectories()
        val source = put(project, "src/main/java/com/starmeow/smc/events/ClientForgeEvents.java", sourceText)
        put(project, "src/main/java/com/starmeow/smc/StarMeowCraft.java", """
            package com.starmeow.smc; public final class StarMeowCraft { public static final String MODID = "smc"; }
        """)
        put(project, "src/main/java/com/starmeow/smc/init/PotionEffectRegistry.java", """
            package com.starmeow.smc.init; public final class PotionEffectRegistry { public static final Object OVER_SPEED = new Object(); }
        """)
        mapOf(
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                public final class RenderSystem {
                    public static void enableBlend() {}
                    public static void disableBlend() {}
                    public static void defaultBlendFunc() {}
                    public static void setShaderTexture(int slot, net.minecraft.resources.ResourceLocation texture) {}
                }
            """,
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public class ResourceLocation {
                    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return new ResourceLocation(); }
                }
            """,
            "net/minecraft/Util.java" to "package net.minecraft; public final class Util { public static long getMillis() { return 0L; } }",
            "net/minecraft/util/Mth.java" to """
                package net.minecraft.util; public final class Mth {
                    public static int ceil(float value) { return 0; }
                    public static int ceil(double value) { return 0; }
                }
            """,
            "net/minecraft/util/RandomSource.java" to """
                package net.minecraft.util; public class RandomSource {
                    public void setSeed(long seed) {} public int nextInt(int bound) { return 0; }
                }
            """,
            "net/minecraft/world/effect/MobEffects.java" to "package net.minecraft.world.effect; public final class MobEffects { public static final Object REGENERATION = new Object(); }",
            "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; public class MobEffectInstance { public int getAmplifier() { return 0; } }",
            "net/minecraft/world/entity/ai/attributes/AttributeInstance.java" to "package net.minecraft.world.entity.ai.attributes; public class AttributeInstance { public double getValue() { return 20.0; } }",
            "net/minecraft/world/entity/ai/attributes/Attributes.java" to "package net.minecraft.world.entity.ai.attributes; public final class Attributes { public static final Object MAX_HEALTH = new Object(); }",
            "net/minecraft/world/level/storage/LevelData.java" to "package net.minecraft.world.level.storage; public class LevelData { public boolean isHardcore() { return false; } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public net.minecraft.world.level.storage.LevelData getLevelData() { return null; } }",
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public net.minecraft.util.RandomSource getRandom() { return null; }
                    public net.minecraft.world.level.Level level() { return null; }
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity extends Entity {
                    public float getHealth() { return 0.0F; }
                    public net.minecraft.world.entity.ai.attributes.AttributeInstance getAttribute(Object attribute) { return null; }
                    public boolean hasEffect(Object effect) { return false; }
                    public net.minecraft.world.effect.MobEffectInstance getEffect(Object effect) { return null; }
                }
            """,
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                public class Player extends net.minecraft.world.entity.LivingEntity {
                    public int invulnerableTime;
                    public float getAbsorptionAmount() { return 0.0F; }
                }
            """,
            "net/minecraft/client/gui/GuiGraphics.java" to """
                package net.minecraft.client.gui;
                public class GuiGraphics {
                    public int guiWidth() { return 0; } public int guiHeight() { return 0; }
                    public void blit(net.minecraft.resources.ResourceLocation texture, int x, int y, int u, int v, int width, int height) {}
                }
            """,
            "net/minecraft/client/gui/Gui.java" to "package net.minecraft.client.gui; public class Gui { public int leftHeight; public int getGuiTicks() { return 0; } }",
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    private static final Minecraft INSTANCE = new Minecraft();
                    public net.minecraft.world.entity.player.Player player;
                    public net.minecraft.client.gui.Gui gui;
                    public final Options options = new Options();
                    public final GameMode gameMode = new GameMode();
                    public static Minecraft getInstance() { return INSTANCE; }
                    public static class Options { public boolean hideGui; }
                    public static class GameMode { public boolean canHurtPlayer() { return true; } }
                }
            """,
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/bus/api/ICancellableEvent.java" to "package net.neoforged.bus.api; public interface ICancellableEvent { default void setCanceled(boolean canceled) {} }",
            "net/neoforged/neoforge/client/gui/VanillaGuiLayers.java" to "package net.neoforged.neoforge.client.gui; public final class VanillaGuiLayers { public static final Object PLAYER_HEALTH = new Object(); }",
            "net/neoforged/neoforge/client/event/RenderGuiLayerEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderGuiLayerEvent {
                    public net.minecraft.client.gui.GuiGraphics getGuiGraphics() { return null; }
                    public static class Pre extends RenderGuiLayerEvent implements net.neoforged.bus.api.ICancellableEvent {
                        public Object getName() { return null; }
                    }
                }
            """
        ).forEach { (path, text) -> put(api, path, text) }

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        return Fixture(project, source, JavaParser(config), solver)
    }

    private fun parse(fixture: Fixture) = fixture.parser.parse(fixture.source).also {
        assertTrue(it.isSuccessful, it.problems.joinToString("\n"))
    }.result.orElseThrow().also(LexicalPreservingPrinter::setup)

    /** Mirrors the already-reviewed api-types.json mapping while preserving every source argument node. */
    private fun migrateBlits(unit: com.github.javaparser.ast.CompilationUnit, cloneArguments: Boolean = false, pipeline: String = GUI_TEXTURED) {
        unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "blit" && it.arguments.size == 7 }.forEach { draw ->
            val source = draw.arguments.toList()
            draw.arguments = NodeList<Expression>().apply {
                add(StaticJavaParser.parseExpression(pipeline))
                source.forEach { add(if (cloneArguments) it.clone() else it) }
                add(StaticJavaParser.parseExpression("256"))
                add(StaticJavaParser.parseExpression("256"))
            }
        }
    }

    @Test fun `actual custom health source removes only old state after exact GUI_TEXTURED node transport`() {
        val fixture = fixture("accepted")
        val unit = parse(fixture)
        val sourceMethod = unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "CustomHealth" }
        val sourceDrawArguments = sourceMethod.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "blit" }.map { it.arguments.map(Expression::toString) }
        val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        assertTrue(rule.used)
        val ownedStates = sourceMethod.findAll(MethodCallExpr::class.java).filter(rule::ownsRenderState)
        assertEquals(5, ownedStates.size)
        Neo2612GuiTintContracts(fixture.project, listOf(unit), fixture.solver)
            .plan(unit, rule::ownsRenderState).forEach { it() }
        assertEquals(5, ownedStates.count { it.findCompilationUnit().orElse(null) === unit })
        migrateBlits(unit)
        // Use the same source-only solver after the real ordinary type/import moves. Target classes deliberately
        // do not exist in this fixture: late verification must retain the bound source proof rather than resolve them.
        val typeMoves = mapOf("ResourceLocation" to "Identifier", "GuiGraphics" to "GuiGraphicsExtractor")
        unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).forEach { type ->
            typeMoves[type.nameAsString]?.let { type.setName(it) }
        }
        unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == "ResourceLocation" }
            .forEach { it.setName("Identifier") }
        unit.imports.forEach { imported ->
            when (imported.nameAsString) {
                "net.minecraft.resources.ResourceLocation" -> imported.setName("net.minecraft.resources.Identifier")
                "net.minecraft.client.gui.GuiGraphics" -> imported.setName("net.minecraft.client.gui.GuiGraphicsExtractor")
                "net.minecraft.Util" -> imported.setName("net.minecraft.util.Util")
            }
        }
        rule.plan(unit).single().invoke()
        rule.late(unit).single().invoke()

        val draws = sourceMethod.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "blit" }
        assertEquals(7, draws.size)
        assertTrue(draws.all { it.arguments.size == 10 && it.getArgument(0).toString() == GUI_TEXTURED })
        assertEquals(sourceDrawArguments, draws.map { draw -> draw.arguments.drop(1).take(7).map(Expression::toString) })
        assertTrue(sourceMethod.findAll(MethodCallExpr::class.java).none {
            it.scope.map { scope -> scope.toString() == "RenderSystem" }.orElse(false)
        })
        val printed = LexicalPreservingPrinter.print(unit)
        assertFalse(printed.contains("import com.mojang.blaze3d.systems.RenderSystem;"), printed)
        assertTrue(printed.contains("//From L_Ender's Cataclysm"), printed)
        assertTrue(printed.indexOf("BACKGROUND, TOP, 9, 9") < printed.indexOf("margin, TOP, 9, 9"), printed)
        val reparsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)).parse(printed)
        assertTrue(reparsed.isSuccessful, reparsed.problems.joinToString("\n") + "\n" + printed)
        assertEquals(1, rule.notes { "src/main/java/com/starmeow/smc/events/ClientForgeEvents.java" }.size)
        assertTrue(rule.generated().isEmpty())
    }

    @Test fun `a source call changed in place after binding refuses before deleting state`() {
        val fixture = fixture("late-call-edit")
        val unit = parse(fixture)
        val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        migrateBlits(unit)
        unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "CustomHealth" }
            .findAll(MethodCallExpr::class.java).first { it.nameAsString == "nextInt" }.setName("nextLong")
        val failure = assertFailsWith<IllegalStateException> { rule.plan(unit).single().invoke() }
        assertTrue(failure.message.orEmpty().contains("call set"), failure.message)
        assertTrue(LexicalPreservingPrinter.print(unit).contains("RenderSystem.enableBlend()"))
    }

    @Test fun `state deletion is refused until ordinary GUI migration proves the pipeline`() {
        val fixture = fixture("unmigrated")
        val unit = parse(fixture)
        val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        val failure = assertFailsWith<IllegalStateException> { rule.plan(unit).single().invoke() }
        assertTrue(failure.message.orEmpty().contains("GUI_TEXTURED"), failure.message)
    }

    @Test fun `pipeline proof rejects copied source arguments and a different target pipeline`() {
        for ((name, clones, pipeline) in listOf(
            Triple("copied", true, GUI_TEXTURED),
            Triple("wrong-pipeline", false, "net.minecraft.client.renderer.RenderPipelines.GUI_OPAQUE_TEXTURED_BACKGROUND")
        )) {
            val fixture = fixture(name)
            val unit = parse(fixture)
            val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
            migrateBlits(unit, clones, pipeline)
            val failure = assertFailsWith<IllegalStateException> { rule.plan(unit).single().invoke() }
            assertTrue(failure.message.orEmpty().contains("source nodes"), failure.message)
        }
    }

    @Test fun `changed heart texture is refused`() {
        val changed = heartSource
            .replace(
                "private static final ResourceLocation EFFECT_HEART =",
                "private static final ResourceLocation OTHER_HEART = ResourceLocation.fromNamespaceAndPath(StarMeowCraft.MODID, \"textures/gui/other.png\");\n    private static final ResourceLocation EFFECT_HEART ="
            )
            .replace(
                "stack.blit(EFFECT_HEART, x, y, BACKGROUND, TOP, 9, 9);",
                "stack.blit(OTHER_HEART, x, y, BACKGROUND, TOP, 9, 9);"
            )
        val fixture = fixture("changed-texture", changed)
        val unit = parse(fixture)
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("same source texture"), failure.message)
    }

    @Test fun `GuiGraphics helper escape is refused`() {
        val escaped = heartSource
            .replace("public class ClientForgeEvents {", "public class ClientForgeEvents {\n    private static void observe(GuiGraphics graphics) {}")
            .replace("RenderSystem.enableBlend();\n        int width", "RenderSystem.enableBlend();\n        observe(stack);\n        int width")
        val fixture = fixture("helper-escape", escaped)
        val unit = parse(fixture)
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("escapes"), failure.message)
    }

    @Test fun `additional admitted platform call still breaks the closed state scope`() {
        val changed = heartSource.replace(
            "RenderSystem.enableBlend();\n        int width",
            "RenderSystem.enableBlend();\n        Util.getMillis();\n        int width"
        )
        val fixture = fixture("extra-platform-call", changed)
        val unit = parse(fixture)
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("closed call set changed"), failure.message)
    }

    @Test fun `plan proof rejects a call inserted after source binding`() {
        val fixture = fixture("late-inserted-call")
        val unit = parse(fixture)
        val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        migrateBlits(unit)
        val method = unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)
            .single { it.nameAsString == "CustomHealth" }
        method.body.orElseThrow().addStatement(StaticJavaParser.parseStatement("net.minecraft.Util.getMillis();"))
        val failure = assertFailsWith<IllegalStateException> { rule.plan(unit).single().invoke() }
        assertTrue(failure.message.orEmpty().contains("closed call set changed after source binding"), failure.message)
    }

    @Test fun `additional RenderSystem consumer in the heart scope is refused`() {
        val changed = heartSource.replace(
            "RenderSystem.setShaderTexture(0, EFFECT_HEART);\n        RenderSystem.enableBlend();",
            "RenderSystem.setShaderTexture(0, EFFECT_HEART);\n        RenderSystem.defaultBlendFunc();\n        RenderSystem.enableBlend();"
        )
        val fixture = fixture("extra-state", changed)
        val unit = parse(fixture)
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        }
        assertTrue(failure.message.orEmpty().contains("outside its five-call"), failure.message)
    }

    @Test fun `late deletion cannot run before its pipeline proof action`() {
        val fixture = fixture("late-first")
        val unit = parse(fixture)
        val rule = Neo2612GuiHeartState(fixture.project, listOf(unit), fixture.solver)
        migrateBlits(unit)
        val failure = assertFailsWith<IllegalStateException> { rule.late(unit).single().invoke() }
        assertTrue(failure.message.orEmpty().contains("before every GUI_TEXTURED draw"), failure.message)
    }

    private companion object {
        const val GUI_TEXTURED = "net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"
    }
}
