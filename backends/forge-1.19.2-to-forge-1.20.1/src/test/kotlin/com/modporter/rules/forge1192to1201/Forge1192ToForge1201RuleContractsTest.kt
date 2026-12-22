package com.modporter.rules.forge1192to1201

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1192ToForge1201RuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `matches reviewed class rename contracts and preserves comments`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-match"), includeTargets = true)
        val modDir = createProject(
            temp.resolve("match-mod"),
            mapOf(
                "com/example/contract/ValidContract.java" to """
                    package com.example.contract;
                    import net.minecraft.client.gui.components.Widget;
                    import net.minecraft.world.level.material.MaterialColor;
                    import net.minecraftforge.client.extensions.IForgeTransformation;

                    /** Preserved Javadoc comment. */
                    public class ValidContract implements Widget, IForgeTransformation {
                        // Preserved line comment
                        public MaterialColor color = MaterialColor.STONE; /* inline */
                        public MaterialColor pick() {
                            return color;
                        }
                    }
                """.trimIndent(),
            ),
        )

        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val ported = modDir.resolve("src/main/java/com/example/contract/ValidContract.java").readText()
        assertTrue("import net.minecraft.client.gui.components.Renderable;" in ported, ported)
        assertTrue("import net.minecraft.world.level.material.MapColor;" in ported, ported)
        assertTrue("import net.minecraftforge.common.extensions.IForgeTransformation;" in ported, ported)
        assertTrue("implements Renderable, IForgeTransformation" in ported, ported)
        assertTrue("public MapColor color = MapColor.STONE;" in ported, ported)
        assertTrue("public MapColor pick()" in ported, ported)
        assertTrue("Preserved Javadoc comment." in ported, ported)
        assertTrue("Preserved line comment" in ported, ported)
        assertTrue("/* inline */" in ported, ported)
    }

    @Test fun `leaves unrelated user symbols untouched`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-unrelated"), includeTargets = true)
        val modDir = createProject(
            temp.resolve("unrelated-mod"),
            mapOf(
                "com/example/custom/MaterialColor.java" to "package com.example.custom; public class MaterialColor { public static final MaterialColor CUSTOM = new MaterialColor(); }",
                "com/example/custom/Widget.java" to "package com.example.custom; public interface Widget {}",
                "com/example/custom/DoorBlock.java" to "package com.example.custom; public class DoorBlock { public DoorBlock(Object p) {} }",
                "com/example/custom/ArmorItem.java" to "package com.example.custom; public class ArmorItem { public ArmorItem(Object m, Object s, Object p) {} }",
                "com/example/custom/ItemStack.java" to "package com.example.custom; public class ItemStack { public static boolean isSame(ItemStack a, ItemStack b) { return a == b; } }",
                "com/example/custom/LootContext.java" to "package com.example.custom; public class LootContext { public static class Builder {} }",
                "com/example/use/UnrelatedUse.java" to """
                    package com.example.use;
                    import com.example.custom.ArmorItem;
                    import com.example.custom.DoorBlock;
                    import com.example.custom.ItemStack;
                    import com.example.custom.LootContext;
                    import com.example.custom.MaterialColor;
                    import com.example.custom.Widget;

                    public class UnrelatedUse implements Widget {
                        public MaterialColor c = MaterialColor.CUSTOM;
                        public DoorBlock d = new DoorBlock(new Object());
                        public ArmorItem a = new ArmorItem(new Object(), new Object(), new Object());
                        public boolean same(ItemStack x, ItemStack y) { return ItemStack.isSame(x, y); }
                        public LootContext.Builder b = new LootContext.Builder();
                    }
                """.trimIndent(),
            ),
        )

        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val ported = modDir.resolve("src/main/java/com/example/use/UnrelatedUse.java").readText()
        assertTrue("import com.example.custom.MaterialColor;" in ported, ported)
        assertTrue("import com.example.custom.Widget;" in ported, ported)
        assertTrue("implements Widget" in ported, ported)
        assertTrue("MaterialColor.CUSTOM" in ported, ported)
        assertTrue("new DoorBlock(new Object())" in ported, ported)
        assertTrue("new ArmorItem(new Object(), new Object(), new Object())" in ported, ported)
        assertTrue("ItemStack.isSame(x, y)" in ported, ported)
        assertTrue("LootContext.Builder" in ported, ported)
        assertFalse("MapColor" in ported, ported)
        assertFalse("Renderable" in ported, ported)
        assertFalse("isSameItem" in ported, ported)
        assertFalse("LootParams" in ported, ported)
        assertFalse("BlockSetType" in ported, ported)
        assertFalse("ArmorItem.Type" in ported, ported)
    }

    @Test fun `rejects renames when target sdk class is missing`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-missing"), includeTargets = false)
        val modDir = createProject(
            temp.resolve("missing-target-mod"),
            mapOf(
                "com/example/missing/MissingTarget.java" to """
                    package com.example.missing;
                    import net.minecraft.client.gui.components.Widget;
                    import net.minecraft.world.level.material.MaterialColor;
                    import net.minecraftforge.client.extensions.IForgeTransformation;

                    public class MissingTarget implements Widget, IForgeTransformation {
                        public MaterialColor color = MaterialColor.STONE;
                    }
                """.trimIndent(),
            ),
        )

        runMigration(modDir, sdkLock)
        val ported = modDir.resolve("src/main/java/com/example/missing/MissingTarget.java").readText()
        assertTrue("import net.minecraft.client.gui.components.Widget;" in ported, ported)
        assertTrue("import net.minecraft.world.level.material.MaterialColor;" in ported, ported)
        assertTrue("import net.minecraftforge.client.extensions.IForgeTransformation;" in ported, ported)
        assertTrue("implements Widget, IForgeTransformation" in ported, ported)
        assertTrue("MaterialColor.STONE" in ported, ported)
        assertFalse("MapColor" in ported, ported)
        assertFalse("Renderable" in ported, ported)
        assertFalse("net.minecraftforge.common.extensions.IForgeTransformation" in ported, ported)
    }

    @Test fun `rejects renames under shadowed owner, ambiguous target, local shadowing, and unresolved constructors`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-shadow"), includeTargets = true)
        val modDir = createProject(
            temp.resolve("shadow-mod"),
            mapOf(
                "com/example/other/MapColor.java" to "package com.example.other; public class MapColor {}",
                "com/example/shadow/AmbiguousTarget.java" to """
                    package com.example.shadow;
                    import com.example.other.MapColor;
                    import net.minecraft.world.level.material.MaterialColor;

                    public class AmbiguousTarget {
                        public MapColor other;
                        public MaterialColor vanilla = MaterialColor.STONE;
                    }
                """.trimIndent(),
                "com/example/shadow/ShadowedOwner.java" to """
                    package com.example.shadow;
                    import net.minecraft.world.level.material.MaterialColor;

                    public class ShadowedOwner {
                        public static class MaterialColor { public static final int X = 1; }
                        public int x = MaterialColor.X;
                    }
                """.trimIndent(),
                "com/example/shadow/LocalShadow.java" to """
                    package com.example.shadow;
                    import net.minecraft.world.level.material.MaterialColor;

                    public class LocalShadow {
                        public String test(String MaterialColor) {
                            return MaterialColor.trim();
                        }
                    }
                """.trimIndent(),
                "com/example/shadow/UnresolvedCtors.java" to """
                    package com.example.shadow;

                    public class UnresolvedCtors {
                        public Object make(Object m, Object s, Object p) {
                            new DoorBlock(p);
                            return new ArmorItem(m, s, p);
                        }
                    }
                """.trimIndent(),
            ),
        )

        runMigration(modDir, sdkLock)

        val ambiguous = modDir.resolve("src/main/java/com/example/shadow/AmbiguousTarget.java").readText()
        assertTrue("import com.example.other.MapColor;" in ambiguous, ambiguous)
        assertTrue("import net.minecraft.world.level.material.MaterialColor;" in ambiguous, ambiguous)
        assertTrue("public MaterialColor vanilla = MaterialColor.STONE;" in ambiguous, ambiguous)

        val shadowed = modDir.resolve("src/main/java/com/example/shadow/ShadowedOwner.java").readText()
        assertTrue("public static class MaterialColor" in shadowed, shadowed)
        assertTrue("MaterialColor.X" in shadowed, shadowed)
        assertFalse("MapColor" in shadowed, shadowed)

        val localShadow = modDir.resolve("src/main/java/com/example/shadow/LocalShadow.java").readText()
        assertTrue("return MaterialColor.trim();" in localShadow, localShadow)
        assertFalse("MapColor.trim()" in localShadow, localShadow)

        val unresolved = modDir.resolve("src/main/java/com/example/shadow/UnresolvedCtors.java").readText()
        assertTrue("new DoorBlock(p);" in unresolved, unresolved)
        assertTrue("new ArmorItem(m, s, p);" in unresolved, unresolved)
        assertFalse("BlockSetType" in unresolved, unresolved)
        assertFalse("ArmorItem.Type" in unresolved, unresolved)
    }

    @Test fun `handles wildcard class renames, static TextureAtlas refs, inherited GuiGraphics calls, and abstract widget renderWidget`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w3"), includeTargets = true, includeGuiAndAtlas = true)
        val modDir = createProject(
            temp.resolve("w3-edge-mod"),
            mapOf(
                "com/example/w3/WildcardMat.java" to """
                    package com.example.w3;
                    import net.minecraft.world.level.material.*;
                    public class WildcardMat {
                        public Object c = MaterialColor.STONE;
                    }
                """.trimIndent(),
                "com/example/w3/AtlasUser.java" to """
                    package com.example.w3;
                    import net.minecraft.client.renderer.texture.TextureAtlas;
                    public class AtlasUser {
                        public Object loc() {
                            return TextureAtlas.LOCATION_BLOCKS;
                        }
                    }
                """.trimIndent(),
                "com/example/w3/Widgets.java" to """
                    package com.example.w3;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.components.AbstractWidget;
                    public class Widgets {
                        public static class BaseWidget extends AbstractWidget {
                            @Override public void renderButton(PoseStack ps, int mx, int my, float pt) {}
                            public void renderToolTip(PoseStack ps, int mx, int my) {}
                        }
                        public static class ChildWidget extends BaseWidget {
                            @Override public void renderButton(PoseStack ps, int mx, int my, float pt) {
                                renderToolTip(ps, mx, my);
                            }
                        }
                        public static abstract class CustomScroll extends AbstractWidget {
                            @Override public void render(PoseStack ps, int mx, int my, float pt) {}
                        }
                    }
                """.trimIndent(),
            ),
        )

        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")

        val wildcard = modDir.resolve("src/main/java/com/example/w3/WildcardMat.java").readText()
        assertTrue("MapColor.STONE" in wildcard, wildcard)
        assertFalse("MaterialColor.STONE" in wildcard, wildcard)

        val atlas = modDir.resolve("src/main/java/com/example/w3/AtlasUser.java").readText()
        assertTrue("import net.minecraft.client.renderer.texture.TextureAtlas;" in atlas, atlas)
        assertTrue("TextureAtlas.LOCATION_BLOCKS" in atlas, atlas)

        val widgets = modDir.resolve("src/main/java/com/example/w3/Widgets.java").readText()
        assertTrue("renderToolTip(ps, mx, my);" in widgets, widgets)
        assertFalse("renderToolTip(ps.pose()" in widgets, widgets)
        val scrollSection = widgets.substringAfter("class CustomScroll")
        assertTrue("protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick)" in scrollSection, widgets)
    }

    @Test fun `migrates mutating ModelEvent BakingCompleted to ModifyBakingResult and preserves read-only, unrelated, and missing-target cases`() {
        val sdkWithTarget = buildSdkLock(temp.resolve("sdk-model-evt"), includeTargets = true, includeModelEvents = true)
        val modDir = createProject(
            temp.resolve("model-evt-mod"),
            mapOf(
                "com/example/custom/ModelEvent.java" to """
                    package com.example.custom;
                    import java.util.Map;
                    public class ModelEvent {
                        public static class BakingCompleted {
                            public Map<Object, Object> getModels() { return null; }
                        }
                    }
                """.trimIndent(),
                "com/example/me/MutatingListeners.java" to """
                    package com.example.me;
                    import java.util.Map;
                    import net.minecraftforge.client.event.ModelEvent;
                    public class MutatingListeners {
                        public static void onBakeDirect(ModelEvent.BakingCompleted event) {
                            event.getModels().put("k", "v");
                        }
                        public static void onBakeLocal(ModelEvent.BakingCompleted event) {
                            Map<Object, Object> models = event.getModels();
                            models.replace("k", "v2");
                        }
                        public static void readOnlyWithManager(ModelEvent.BakingCompleted event) {
                            Object mgr = event.getModelManager();
                            event.getModels().get(mgr);
                        }
                        public static void register(Object bus) {
                            // simulate typed listener ref update
                            ((BusLike) bus).addListener(ModelEvent.BakingCompleted.class, MutatingListeners::onBakeDirect);
                            ((BusLike) bus).addListener(ModelEvent.BakingCompleted.class, MutatingListeners::readOnlyWithManager);
                        }
                        public interface BusLike {
                            void addListener(Class<?> cls, java.util.function.Consumer<?> c);
                        }
                    }
                """.trimIndent(),
                "com/example/me/DirectImportListener.java" to """
                    package com.example.me;
                    import net.minecraftforge.client.event.ModelEvent.BakingCompleted;
                    public class DirectImportListener {
                        public static void onBake(BakingCompleted e) {
                            e.getModels().put("a", "b");
                        }
                    }
                """.trimIndent(),
                "com/example/me/UnrelatedListener.java" to """
                    package com.example.me;
                    import com.example.custom.ModelEvent;
                    public class UnrelatedListener {
                        public static void onBake(ModelEvent.BakingCompleted event) {
                            event.getModels().put("a", "b");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkWithTarget)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")

        val mutating = modDir.resolve("src/main/java/com/example/me/MutatingListeners.java").readText()
        assertTrue("public static void onBakeDirect(ModelEvent.ModifyBakingResult event)" in mutating, mutating)
        assertTrue("public static void onBakeLocal(ModelEvent.ModifyBakingResult event)" in mutating, mutating)
        assertTrue("public static void readOnlyWithManager(ModelEvent.BakingCompleted event)" in mutating, mutating)
        assertTrue("addListener(ModelEvent.ModifyBakingResult.class, MutatingListeners::onBakeDirect)" in mutating, mutating)
        assertTrue("addListener(ModelEvent.BakingCompleted.class, MutatingListeners::readOnlyWithManager)" in mutating, mutating)

        val direct = modDir.resolve("src/main/java/com/example/me/DirectImportListener.java").readText()
        assertTrue("import net.minecraftforge.client.event.ModelEvent.ModifyBakingResult;" in direct, direct)
        assertFalse("import net.minecraftforge.client.event.ModelEvent.BakingCompleted;" in direct, direct)
        assertTrue("public static void onBake(ModifyBakingResult e)" in direct, direct)

        val unrelated = modDir.resolve("src/main/java/com/example/me/UnrelatedListener.java").readText()
        assertTrue("import com.example.custom.ModelEvent;" in unrelated, unrelated)
        assertTrue("public static void onBake(ModelEvent.BakingCompleted event)" in unrelated, unrelated)
        assertFalse("ModifyBakingResult" in unrelated, unrelated)

        val sdkMissing = buildSdkLock(temp.resolve("sdk-model-evt-missing"), includeTargets = false, includeModelEvents = true)
        val missingDir = createProject(
            temp.resolve("model-evt-missing"),
            mapOf(
                "com/example/me/MissingTargetListener.java" to """
                    package com.example.me;
                    import net.minecraftforge.client.event.ModelEvent;
                    public class MissingTargetListener {
                        public static void onBake(ModelEvent.BakingCompleted event) {
                            event.getModels().put("a", "b");
                        }
                    }
                """.trimIndent(),
            ),
        )
        runMigration(missingDir, sdkMissing)
        val missingText = missingDir.resolve("src/main/java/com/example/me/MissingTargetListener.java").readText()
        assertTrue("public static void onBake(ModelEvent.BakingCompleted event)" in missingText, missingText)
        assertFalse("ModifyBakingResult" in missingText, missingText)
    }

    @Test fun `remaps access transformer SRG method when descriptor changes and preserves valid SRGs`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-at"), includeTargets = true, includeJoml = true)
        val modDir = createProject(
            temp.resolve("at-mod"),
            mapOf(
                "com/example/at/Sample.java" to """
                    package com.example.at;
                    public class Sample {}
                """.trimIndent(),
            ),
        )
        val atFile = modDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        atFile.parent.createDirectories()
        atFile.writeText(
            """
            public net.minecraft.client.renderer.entity.FishingHookRenderer m_114711_(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/math/Matrix4f;Lcom/mojang/math/Matrix3f;IFIII)V # vertex
            public net.minecraft.client.renderer.entity.FishingHookRenderer m_114690_(II)F # fraction
            protected net.minecraft.world.entity.projectile.FishingHook m_37136_(Lnet/minecraft/world/entity/player/Player;)Z # shouldStopFishing
            """.trimIndent(),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val rewritten = atFile.readText()
        assertTrue(
            "public net.minecraft.client.renderer.entity.FishingHookRenderer m_253251_(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lorg/joml/Matrix4f;Lorg/joml/Matrix3f;IFIII)V # vertex" in rewritten,
            rewritten,
        )
        assertTrue(
            "public net.minecraft.client.renderer.entity.FishingHookRenderer m_114690_(II)F # fraction" in rewritten,
            rewritten,
        )
        assertTrue(
            "protected net.minecraft.world.entity.projectile.FishingHook m_37136_(Lnet/minecraft/world/entity/player/Player;)Z # shouldStopFishing" in rewritten,
            rewritten,
        )
    }

    @Test fun `omits unreferenced hosted deps while keeping Java-referenced and mandatory deps`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-deps"), includeTargets = true)
        val modDir = createProject(
            temp.resolve("deps-mod"),
            mapOf(
                "com/example/deps/Compat.java" to """
                    package com.example.deps;
                    public class Compat {
                        public String url() {
                            return "https://www.curseforge.com/minecraft/mc-mods/configured";
                        }
                        public Object favor() {
                            return rpggods.RPGGods.FAVOR;
                        }
                        public void getBetterThan() {
                            forCombat();
                        }
                        public boolean usedConfiguredFov() {
                            return false;
                        }
                        private void forCombat() {}
                    }
                """.trimIndent(),
            ),
        )
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net/' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.5.0'
                implementation fg.deobf('curse.maven:configured-457570:4011355')
                implementation fg.deobf('curse.maven:catalogue-459701:4171024')
                compileOnly fg.deobf('curse.maven:rpggods-601680:4018407')
                implementation fg.deobf('curse.maven:framework-549225:4718247')
                implementation fg.deobf('maven.modrinth:better-combat:1.4.4+1.19-forge')
            }
            """.trimIndent(),
        )
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="contractmod"
            version="1.0.0"
            [[dependencies.contractmod]]
                modId="forge"
                mandatory=true
                versionRange="[43,)"
            [[dependencies.contractmod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.19.2,1.20)"
            [[dependencies.contractmod]]
                modId="framework"
                mandatory=true
                versionRange="[0.6.16,)"
            [[dependencies.contractmod]]
                modId="bettercombat"
                mandatory=false
                versionRange="[1.4.4,)"
            [modproperties.contractmod]
                configuredBackground="minecraft:textures/block/stone.png"
                catalogueImageIcon="icon.png"
            """.trimIndent(),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val gradle = modDir.resolve("build.gradle").readText()
        assertTrue("// unreferenced 1.19.x dev dependency omitted: implementation fg.deobf('curse.maven:configured-457570:4011355')" in gradle, gradle)
        assertTrue("// unreferenced 1.19.x dev dependency omitted: implementation fg.deobf('curse.maven:catalogue-459701:4171024')" in gradle, gradle)
        assertTrue("// unreferenced 1.19.x dev dependency omitted: implementation fg.deobf('maven.modrinth:better-combat:1.4.4+1.19-forge')" in gradle, gradle)
        assertFalse("// unreferenced 1.19.x dev dependency omitted: compileOnly fg.deobf('curse.maven:rpggods-601680:4018407')" in gradle, gradle)
        assertFalse("// unreferenced 1.19.x dev dependency omitted: implementation fg.deobf('curse.maven:framework-549225:4718247')" in gradle, gradle)
    }

    @Test fun `replaces curse_maven slug with staged loader-suffixed catalog artifact`() {
        val pass = Forge1192ToForge1201GradleBuildPass(Forge1192SdkContext())
        val staged = listOf(
            Forge1192ToForge1201GradleBuildPass.StagedLib(
                fileName = "curios-forge-5.14.1+1.20.1.jar",
                moduleKey = "curios-forge",
                blankCoord = "blank:curios-forge:5.14.1+1.20.1",
                matchTokens = setOf("curiosforge", "curios"),
                artifactPath = temp.resolve("curios-forge-5.14.1+1.20.1.jar"),
                sourceModule = "top.theillusivec4.curios:curios-forge",
                sourceGroup = "top.theillusivec4.curios",
            ),
        )
        val input = """
            dependencies {
                minecraft 'net.minecraftforge:forge:1.19.2-43.2.0'
                implementation fg.deobf('curse.maven:curios-309927:4418021')
            }
        """.trimIndent()
        val out = pass.rewriteBuildGradle(input, hasMixinConfig = false, atPaths = emptyList(), stagedLibs = staged)
        assertTrue("implementation fg.deobf('blank:curios-forge:5.14.1+1.20.1')" in out, out)
        assertFalse("curse.maven:curios-309927:4418021" in out, out)
    }

    @Test fun `migrates mixin plugin id, older loaderVersion range, BlockMaterialPredicate, and Material LEAVES or PORTAL`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-mat-pred"), includeTargets = true, includeBlockTags = true)
        val modDir = createProject(
            temp.resolve("mat-pred-mod"),
            mapOf(
                "com/example/mp/Check.java" to """
                    package com.example.mp;
                    import java.util.function.Predicate;
                    import net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate;
                    import net.minecraft.world.level.material.Material;
                    public class Check {
                        public interface StateLike {
                            Object getMaterial();
                            boolean isAir();
                        }
                        public Predicate<Object> air() {
                            return BlockMaterialPredicate.forMaterial(Material.AIR);
                        }
                        public boolean leaves(StateLike s) {
                            return s.getMaterial() == Material.LEAVES;
                        }
                        public boolean portal(StateLike s) {
                            return s.getMaterial() != Material.PORTAL;
                        }
                    }
                """.trimIndent(),
                "com/example/mp/Unrelated.java" to """
                    package com.example.mp;
                    import com.example.custom.Material;
                    public class Unrelated {
                        public interface StateLike { Material getMaterial(); }
                        public boolean leaves(StateLike s) {
                            return s.getMaterial() == Material.LEAVES;
                        }
                    }
                """.trimIndent(),
                "com/example/custom/Material.java" to """
                    package com.example.custom;
                    public enum Material { LEAVES }
                """.trimIndent(),
            ),
        )
        modDir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.spongepowered.mixin' version '0.7-SNAPSHOT'
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent(),
        )
        modDir.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                    maven { url = 'https://repo.spongepowered.org/maven' }
                }
                resolutionStrategy {
                    eachPlugin {
                        if (it.requested.id.namespace == 'org.spongepowered') {
                            it.useModule('org.spongepowered:mixingradle:0.7-SNAPSHOT')
                        }
                    }
                }
            }
            """.trimIndent(),
        )
        modDir.resolve("src/main/resources/META-INF/mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[39,)"
            [[mods]]
            modId="contractmod"
            version="1.0.0"
            [[dependencies.contractmod]]
                modId="forge"
                mandatory=true
                versionRange="[41,)"
            [[dependencies.contractmod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.19.2,1.20)"
            """.trimIndent(),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val gradle = modDir.resolve("build.gradle").readText()
        assertTrue("id 'org.spongepowered.mixin' version '0.7.38'" in gradle, gradle)
        val settings = modDir.resolve("settings.gradle").readText()
        assertTrue("org.spongepowered:mixingradle:0.7.38" in settings, settings)
        assertTrue("https://repo.spongepowered.org/repository/maven-public/" in settings, settings)
        val toml = modDir.resolve("src/main/resources/META-INF/mods.toml").readText()
        assertTrue("loaderVersion=\"[47,)\"" in toml, toml)
        val checkJava = modDir.resolve("src/main/java/com/example/mp/Check.java").readText()
        assertTrue("(state) -> state.isAir()" in checkJava, checkJava)
        assertTrue("s.is(BlockTags.LEAVES)" in checkJava, checkJava)
        assertTrue("!s.is(BlockTags.PORTALS)" in checkJava, checkJava)
        assertFalse("BlockMaterialPredicate" in checkJava, checkJava)
        assertFalse("net.minecraft.world.level.material.Material" in checkJava, checkJava)
        val unrelated = modDir.resolve("src/main/java/com/example/mp/Unrelated.java").readText()
        assertTrue("s.getMaterial() == Material.LEAVES" in unrelated, unrelated)
    }

    @Test fun `adds buildscript repositories block when missing and migrates LivingSetAttackTargetEvent`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-lcte"), includeTargets = true, includeLivingTarget = true)
        val modDir = createProject(
            temp.resolve("lcte-mod"),
            mapOf(
                "com/example/lt/TargetEvents.java" to """
                    package com.example.lt;
                    import net.minecraftforge.event.entity.living.LivingSetAttackTargetEvent;
                    public class TargetEvents {
                        public static void onTarget(LivingSetAttackTargetEvent event) {
                            Object t = event.getTarget();
                            if (t != null) {
                                ((Mob) event.getEntity()).setTarget(null);
                            }
                        }
                        public static class Mob { public void setTarget(Object o) {} }
                    }
                """.trimIndent(),
                "com/example/lt/UnrelatedEvents.java" to """
                    package com.example.lt;
                    import com.example.custom.LivingSetAttackTargetEvent;
                    public class UnrelatedEvents {
                        public static void onTarget(LivingSetAttackTargetEvent event) {
                            Object t = event.getTarget();
                        }
                    }
                """.trimIndent(),
                "com/example/custom/LivingSetAttackTargetEvent.java" to """
                    package com.example.custom;
                    public class LivingSetAttackTargetEvent { public Object getTarget() { return null; } }
                """.trimIndent(),
            ),
        )
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                dependencies {
                    classpath 'org.spongepowered:mixingradle:0.7-SNAPSHOT'
                }
            }
            plugins {
                id 'net.minecraftforge.gradle' version '5.+'
            }
            repositories {
                maven { url = 'https://www.cursemaven.com' }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent(),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val gradle = modDir.resolve("build.gradle").readText()
        val bsPart = gradle.substringBefore("plugins {")
        assertTrue("repositories {" in bsPart && "repo.spongepowered.org" in bsPart && "gradlePluginPortal()" in bsPart, gradle)
        assertTrue("mixingradle:0.7.38" in bsPart, gradle)

        val ported = modDir.resolve("src/main/java/com/example/lt/TargetEvents.java").readText()
        assertTrue("import net.minecraftforge.event.entity.living.LivingChangeTargetEvent;" in ported, ported)
        assertFalse("LivingSetAttackTargetEvent" in ported, ported)
        assertTrue("event.getNewTarget()" in ported, ported)
        assertTrue("event.setNewTarget(null)" in ported, ported)

        val unrelated = modDir.resolve("src/main/java/com/example/lt/UnrelatedEvents.java").readText()
        assertTrue("LivingSetAttackTargetEvent event" in unrelated && "event.getTarget()" in unrelated, unrelated)
    }

    @Test fun `migrates Wave 4A 1_20_1 core APIs universally with SDK preconditions`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4a"), includeTargets = true, includeWave4A = true)
        val modDir = createProject(
            temp.resolve("w4a-mod"),
            mapOf(
                "com/example/w4a/ApiSample.java" to """
                    package com.example.w4a;
                    import com.mojang.math.Quaternion;
                    import com.mojang.math.Vector3f;
                    import com.mojang.serialization.DataResult;
                    import net.minecraft.commands.CommandSourceStack;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.item.ItemEntity;
                    import net.minecraftforge.common.ForgeMod;
                    public class ApiSample {
                        public void run(LivingEntity le, Vector3f v, Quaternion q, CommandSourceStack css, Component c, FriendlyByteBuf buf, ItemEntity item) {
                            float ap = le.animationPosition;
                            float as = le.animationSpeed;
                            Object r = ForgeMod.REACH_DISTANCE;
                            v.setX(1.0F);
                            q.conj();
                            css.sendSuccess(c, false);
                            DataResult.error("bad");
                            buf.readWithCodec(null);
                            buf.writeWithCodec(null, c);
                            Object t = item.getThrower();
                        }
                    }
                """.trimIndent(),
                "com/example/w4a/MyShapeless.java" to """
                    package com.example.w4a;
                    import net.minecraft.world.item.crafting.ShapelessRecipe;
                    public class MyShapeless extends ShapelessRecipe {
                        public MyShapeless(Object id, String grp, Object out, Object items) {
                            super(id, grp, out, items);
                        }
                    }
                """.trimIndent(),
                "com/example/w4a/MyButton.java" to """
                    package com.example.w4a;
                    import net.minecraft.client.gui.components.Button;
                    public class MyButton extends Button {
                        public MyButton(int x, int y, int w, int h, Object msg, Object press) {
                            super(x, y, w, h, msg, press);
                        }
                    }
                """.trimIndent(),
                "com/example/w4a/SubButton.java" to """
                    package com.example.w4a;
                    public class SubButton extends MyButton {
                        public SubButton(int x, int y, int w, int h, Object msg, Object press) {
                            super(x, y, w, h, msg, press);
                        }
                    }
                """.trimIndent(),
                "com/example/w4a/StructLookup.java" to """
                    package com.example.w4a;
                    import net.minecraft.data.BuiltinRegistries;
                    import net.minecraft.server.level.ServerLevel;
                    public class StructLookup {
                        public Object find(ServerLevel world, Object id) {
                            return BuiltinRegistries.STRUCTURES.get(id);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val api = modDir.resolve("src/main/java/com/example/w4a/ApiSample.java").readText()
        assertTrue("le.walkAnimation.position()" in api, api)
        assertTrue("le.walkAnimation.speed()" in api, api)
        assertTrue("ForgeMod.BLOCK_REACH" in api, api)
        assertTrue("v.x = 1.0F" in api, api)
        assertTrue("q.conjugate()" in api, api)
        assertTrue("css.sendSuccess(() -> c, false)" in api, api)
        assertTrue("DataResult.error(() -> \"bad\")" in api, api)
        assertTrue("buf.readWithCodec(NbtOps.INSTANCE, null)" in api, api)
        assertTrue("buf.writeWithCodec(NbtOps.INSTANCE, null, c)" in api, api)
        assertTrue("item.getOwner() != null ? item.getOwner().getUUID() : null" in api, api)
        val rec = modDir.resolve("src/main/java/com/example/w4a/MyShapeless.java").readText()
        assertTrue("super(id, grp, CraftingBookCategory.MISC, out, items);" in rec, rec)
        val btn = modDir.resolve("src/main/java/com/example/w4a/MyButton.java").readText()
        assertTrue("super(x, y, w, h, msg, press, Button.DEFAULT_NARRATION);" in btn, btn)
        val subBtn = modDir.resolve("src/main/java/com/example/w4a/SubButton.java").readText()
        assertTrue("super(x, y, w, h, msg, press);" in subBtn, subBtn)
        assertFalse("DEFAULT_NARRATION" in subBtn, subBtn)
        val structLookup = modDir.resolve("src/main/java/com/example/w4a/StructLookup.java").readText()
        assertTrue("world.registryAccess().registryOrThrow(Registries.STRUCTURE).get(id)" in structLookup, structLookup)
        assertFalse("BuiltinRegistries" in structLookup, structLookup)
    }

    @Test fun `migrates Wave 4B GuiComponent removal, GUI_ICONS_LOCATION, standalone fill, and AbstractSelectionList Entry AT`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4b-gui"), includeTargets = true, includeGuiAndAtlas = true, includeWave4B = true)
        val modDir = createProject(
            temp.resolve("w4b-gui-mod"),
            mapOf(
                "com/example/w4b/MyMod.java" to """
                    package com.example.w4b;
                    import net.minecraftforge.fml.common.Mod;
                    @Mod("w4b") public class MyMod {}
                """.trimIndent(),
                "com/example/w4b/MyWidget.java" to """
                    package com.example.w4b;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.GuiComponent;
                    public class MyWidget extends GuiComponent {
                        public void draw(PoseStack ps) {
                            Object tex = GuiComponent.GUI_ICONS_LOCATION;
                            GuiComponent.fill(new PoseStack(), 0, 0, 10, 10, 0xFFFFFFFF);
                        }
                    }
                """.trimIndent(),
                "com/example/w4b/MyEntry.java" to """
                    package com.example.w4b;
                    import net.minecraft.client.gui.components.AbstractSelectionList;
                    public abstract class MyEntry extends AbstractSelectionList.Entry {}
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val widget = modDir.resolve("src/main/java/com/example/w4b/MyWidget.java").readText()
        assertFalse("extends GuiComponent" in widget, widget)
        assertFalse("import net.minecraft.client.gui.GuiComponent;" in widget, widget)
        assertTrue("Gui.GUI_ICONS_LOCATION" in widget, widget)
        assertTrue("GuiGraphics _mpGfx = new GuiGraphics(" in widget, widget)
        assertTrue("_mpGfx.fill(0, 0, 10, 10, 0xFFFFFFFF);" in widget, widget)
        assertTrue("_mpGfx.flush();" in widget, widget)
        val atFile = modDir.resolve("src/main/resources/META-INF/accesstransformer.cfg").readText()
        assertTrue("public net.minecraft.client.gui.components.AbstractSelectionList\$Entry" in atFile, atFile)
        assertTrue("public net.minecraft.client.gui.Gui" in atFile, atFile)
    }

    @Test fun `migrates deleted Button OnTooltip and TooltipAccessor to per-mod compat interfaces without getTooltip clash`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4b-compat"), includeTargets = true, includeGuiAndAtlas = true, includeWave4A = true, includeWave4B = true)
        val modDir = createProject(
            temp.resolve("w4b-compat-mod"),
            mapOf(
                "com/example/compat/ModMain.java" to """
                    package com.example.compat;
                    import net.minecraftforge.fml.common.Mod;
                    @Mod("compat") public class ModMain {}
                """.trimIndent(),
                "com/example/compat/IconBtn.java" to """
                    package com.example.compat;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.components.Button;
                    public class IconBtn extends Button {
                        public IconBtn(int x, int y, Object press) {
                            this(x, y, press, NO_TOOLTIP);
                        }
                        public IconBtn(int x, int y, Object press, Button.OnTooltip tooltip) {
                            super(x, y, 20, 20, null, press, tooltip);
                        }
                        @Override
                        public void renderButton(PoseStack ps, int mx, int my, float pt) {}
                    }
                """.trimIndent(),
                "com/example/compat/Slider.java" to """
                    package com.example.compat;
                    import java.util.List;
                    import net.minecraft.client.gui.components.TooltipAccessor;
                    import net.minecraft.util.FormattedCharSequence;
                    public class Slider implements TooltipAccessor {
                        @Override
                        public List<FormattedCharSequence> getTooltip() { return null; }
                        public Object read(Object listener) {
                            if (listener instanceof TooltipAccessor accessor) {
                                return accessor.getTooltip();
                            }
                            return null;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        assertTrue(Files.isRegularFile(modDir.resolve("src/main/java/com/example/compat/modporter_compat/LegacyButtonOnTooltip.java")))
        assertTrue(Files.isRegularFile(modDir.resolve("src/main/java/com/example/compat/modporter_compat/LegacyTooltipAccessor.java")))
        val btn = modDir.resolve("src/main/java/com/example/compat/IconBtn.java").readText()
        assertTrue("LegacyButtonOnTooltip.NO_TOOLTIP" in btn, btn)
        assertTrue("LegacyButtonOnTooltip tooltip" in btn, btn)
        assertTrue("Button.DEFAULT_NARRATION" in btn, btn)
        assertTrue("this.modporterLegacyOnTooltip = tooltip;" in btn, btn)
        assertTrue("this.modporterLegacyOnTooltip.onTooltip(this, ps, mx, my);" in btn, btn)
        val slider = modDir.resolve("src/main/java/com/example/compat/Slider.java").readText()
        assertTrue("implements LegacyTooltipAccessor" in slider, slider)
        assertTrue("getLegacyTooltip()" in slider, slider)
        assertTrue("accessor.getLegacyTooltip()" in slider, slider)
        assertFalse("components.TooltipAccessor;" in slider, slider)
    }

    @Test fun `migrates CreativeModeTab TABS and prunes tabPage accessor mixin`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4b-tabs"), includeTargets = true, includeWave4B = true)
        val modDir = createProject(
            temp.resolve("w4b-tabs-mod"),
            mapOf(
                "com/example/tabs/TabHelper.java" to """
                    package com.example.tabs;
                    import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
                    import net.minecraft.world.item.CreativeModeTab;
                    public class TabHelper {
                        public boolean check(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
                            int len = CreativeModeTab.TABS.length;
                            CreativeModeTab active = CreativeModeTab.TABS[screen.getSelectedTab()];
                            boolean top = tab.isTopRow();
                            int col = tab.getColumn();
                            boolean same = tab == CreativeModeTab.TAB_INVENTORY;
                            return screen.getSelectedTab() == CreativeModeTab.TAB_INVENTORY.getId() && active != null && len > 0 && top && col >= 0 && same;
                        }
                    }
                """.trimIndent(),
                "com/example/tabs/mixin/CreativeModeInventoryScreenMixin.java" to """
                    package com.example.tabs.mixin;
                    import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(CreativeModeInventoryScreen.class)
                    public interface CreativeModeInventoryScreenMixin {
                        @Accessor(value = "tabPage", remap = false)
                        static int getTabPage() {
                            throw new AssertionError();
                        }
                    }
                """.trimIndent(),
            ),
        )
        modDir.resolve("src/main/resources/tabs.mixins.json").writeText(
            """{"required": true, "package": "com.example.tabs.mixin", "client": ["CreativeModeInventoryScreenMixin"], "mixins": []}""",
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val helper = modDir.resolve("src/main/java/com/example/tabs/TabHelper.java").readText()
        assertTrue("CreativeModeTabs.allTabs().size()" in helper, helper)
        assertTrue("CreativeModeInventoryScreen.selectedTab" in helper, helper)
        assertTrue("tab.row() == CreativeModeTab.Row.TOP" in helper, helper)
        assertTrue("tab.column()" in helper, helper)
        assertTrue("CreativeModeTab.Type.INVENTORY" in helper, helper)
        assertFalse("CreativeModeTab.TABS" in helper, helper)
        assertFalse("TAB_INVENTORY" in helper, helper)
        val mixin = modDir.resolve("src/main/java/com/example/tabs/mixin/CreativeModeInventoryScreenMixin.java").readText()
        assertFalse("@Mixin" in mixin, mixin)
        assertFalse("@Accessor" in mixin, mixin)
        assertTrue("return 0;" in mixin, mixin)
        val mixinJson = modDir.resolve("src/main/resources/tabs.mixins.json").readText()
        assertFalse("CreativeModeInventoryScreenMixin" in mixinJson, mixinJson)
    }

    @Test fun `remaps RecipeBookPage renderComponentTooltip ModifyArg target only when target SDK lacks 5-arg Screen method`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4b-mixin"), includeTargets = true, includeWave4B = true)
        val modDir = createProject(
            temp.resolve("w4b-mixin-mod"),
            mapOf(
                "com/example/mx/RecipeBookPageMixin.java" to """
                    package com.example.mx;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(Object.class)
                    public class RecipeBookPageMixin {
                        @ModifyArg(method = "renderTooltip", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;renderComponentTooltip(Lcom/mojang/blaze3d/vertex/PoseStack;Ljava/util/List;IILnet/minecraft/world/item/ItemStack;)V"), index = 1)
                        private Object mod(Object x) { return x; }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val mx = modDir.resolve("src/main/java/com/example/mx/RecipeBookPageMixin.java").readText()
        assertTrue("Lnet/minecraft/client/gui/GuiGraphics;renderComponentTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V" in mx, mx)

        // Negative case: default SDK stub without GuiGraphics.renderComponentTooltip leaves annotation untouched
        val negLock = buildSdkLock(temp.resolve("sdk-w4b-mixin-neg"), includeTargets = true)
        val negDir = createProject(
            temp.resolve("w4b-mixin-neg"),
            mapOf(
                "com/example/mx/RecipeBookPageMixin.java" to """
                    package com.example.mx;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(Object.class)
                    public class RecipeBookPageMixin {
                        @ModifyArg(method = "renderTooltip", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;renderComponentTooltip(Lcom/mojang/blaze3d/vertex/PoseStack;Ljava/util/List;IILnet/minecraft/world/item/ItemStack;)V"), index = 1)
                        private Object mod(Object x) { return x; }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = runMigration(negDir, negLock)
        assertEquals(0, negRes.totalErrors)
        val negMx = negDir.resolve("src/main/java/com/example/mx/RecipeBookPageMixin.java").readText()
        assertTrue("Lnet/minecraft/client/gui/screens/Screen;renderComponentTooltip" in negMx, negMx)
    }

    @Test fun `migrates Wave 4C ScreenEvent inner class, local PoseStack draw, onFocusedChanged, renderEntityInInventory, and CycleButton tooltip`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4c"), includeTargets = true, includeGuiAndAtlas = true, includeWave4B = true, includeWave4C = true)
        val modDir = createProject(
            temp.resolve("w4c-mod"),
            mapOf(
                "com/example/w4c/Main.java" to """
                    package com.example.w4c;
                    import net.minecraftforge.fml.common.Mod;
                    @Mod("w4c") public class Main {}
                """.trimIndent(),
                "com/example/w4c/Overlay.java" to """
                    package com.example.w4c;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.gui.screens.inventory.InventoryScreen;
                    import net.minecraftforge.client.event.ContainerScreenEvent;
                    import net.minecraftforge.client.event.ScreenEvent;
                    public class Overlay {
                        public void onPost(ScreenEvent.Render.Post event) {
                            PoseStack ps = event.getPoseStack();
                            Screen.blit(ps, 0, 0, 16, 16, 0, 0, 16, 16, 32, 32);
                        }
                        public void onBg(ContainerScreenEvent.Render.Background event, Font font) {
                            font.draw(event.getPoseStack(), "hi", 1, 2, 0xFFFFFF);
                        }
                        public void drawLocal() {
                            PoseStack ps = new PoseStack();
                            Screen.fill(ps, 0, 0, 10, 10, 0xFF000000);
                            InventoryScreen.renderEntityInInventory(20, 45, 20, 0, 0, null);
                        }
                    }
                """.trimIndent(),
                "com/example/w4c/MyBox.java" to """
                    package com.example.w4c;
                    import net.minecraft.client.gui.components.AbstractWidget;
                    public class MyBox extends AbstractWidget {
                        @Override
                        protected void onFocusedChanged(boolean focused) {
                            super.onFocusedChanged(focused);
                        }
                    }
                """.trimIndent(),
                "com/example/w4c/MySetting.java" to """
                    package com.example.w4c;
                    import java.util.List;
                    import net.minecraft.client.gui.components.CycleButton;
                    public class MySetting {
                        protected List<Object> tooltip;
                        public Object build() {
                            return CycleButton.onOffBuilder(true).withTooltip(v -> this.tooltip);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val overlay = modDir.resolve("src/main/java/com/example/w4c/Overlay.java").readText()
        assertTrue("GuiGraphics ps = event.getGuiGraphics();" in overlay, overlay)
        assertTrue("event.getGuiGraphics().drawString(font, \"hi\", 1, 2, 0xFFFFFF, false)" in overlay, overlay)
        assertTrue("GuiGraphics ps = new GuiGraphics(" in overlay, overlay)
        assertTrue("ps.fill(0, 0, 10, 10, 0xFF000000);" in overlay, overlay)
        assertTrue("ps.flush();" in overlay, overlay)
        assertTrue("InventoryScreen.renderEntityInInventoryFollowsMouse(_mpGfx, 20, 45, 20, 0, 0, null);" in overlay, overlay)
        val box = modDir.resolve("src/main/java/com/example/w4c/MyBox.java").readText()
        assertTrue("public void setFocused(boolean focused)" in box, box)
        assertTrue("super.setFocused(focused);" in box, box)
        val setting = modDir.resolve("src/main/java/com/example/w4c/MySetting.java").readText()
        assertTrue("LegacyTooltipUtil.fromLines(this.tooltip)" in setting, setting)
        assertTrue(Files.isRegularFile(modDir.resolve("src/main/java/com/example/w4c/modporter_compat/LegacyTooltipUtil.java")))
    }

    @Test fun `migrates LivingSpawnEvent and Wearable to MobSpawnEvent and Equipable with target SDK guards`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4d"), includeTargets = true, includeWave4D = true)
        val modDir = createProject(
            temp.resolve("w4d-mod"),
            mapOf(
                "com/example/w4d/Events.java" to """
                    package com.example.w4d;
                    import net.minecraftforge.event.entity.living.LivingSpawnEvent;
                    public class Events {
                        public void onCheck(LivingSpawnEvent.CheckSpawn event) {
                            Object r = event.getSpawnReason();
                        }
                        public void onSpecial(LivingSpawnEvent.SpecialSpawn event) {
                            Object r = event.getSpawnReason();
                            event.setCanceled(true);
                        }
                    }
                """.trimIndent(),
                "com/example/w4d/MaskItem.java" to """
                    package com.example.w4d;
                    import net.minecraft.world.entity.EquipmentSlot;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.Wearable;
                    public class MaskItem implements Wearable {
                        @Override
                        public EquipmentSlot getEquipmentSlot(ItemStack stack) {
                            return EquipmentSlot.HEAD;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val events = modDir.resolve("src/main/java/com/example/w4d/Events.java").readText()
        assertTrue("MobSpawnEvent.PositionCheck" in events, events)
        assertTrue("MobSpawnEvent.FinalizeSpawn" in events, events)
        assertTrue("event.getSpawnType()" in events, events)
        assertTrue("event.setSpawnCancelled(true);" in events, events)
        assertFalse("LivingSpawnEvent" in events, events)
        val mask = modDir.resolve("src/main/java/com/example/w4d/MaskItem.java").readText()
        assertTrue("implements Equipable" in mask, mask)
        assertTrue("public EquipmentSlot getEquipmentSlot()" in mask, mask)
        assertFalse("Wearable" in mask, mask)
    }

    @Test fun `migrates Wave 4E world, entity, RenderLayer guard, Font drawInBatch, SoundEvents, and AbstractHorse APIs`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-w4e"), includeTargets = true, includeGuiAndAtlas = true, includeWave4E = true)
        val modDir = createProject(
            temp.resolve("w4e-mod"),
            mapOf(
                "com/example/w4e/SampleLayer.java" to """
                    package com.example.w4e;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.renderer.entity.layers.RenderLayer;
                    import net.minecraft.world.entity.Entity;
                    public class SampleLayer<T extends Entity> extends RenderLayer<T, Object> {
                        @Override
                        public void render(PoseStack ps, Object buf, int light, T entity, float a, float b, float c, float d, float e, float f) {
                            Object lvl = entity.level;
                        }
                    }
                """.trimIndent(),
                "com/example/w4e/Misc.java" to """
                    package com.example.w4e;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.sounds.SoundEvents;
                    import net.minecraft.util.Mth;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.animal.horse.Variant;
                    import net.minecraft.world.level.Explosion;
                    import net.minecraft.world.level.pathfinder.BlockPathTypes;
                    public class Misc {
                        public void go(Font font, LivingEntity e, Entity ent) {
                            Object ei = Explosion.BlockInteraction.DESTROY;
                            font.drawInBatch("x", 0f, 0f, 0, false, null, null, true, 0, 0);
                            Object v = Variant.DARKBROWN;
                            Object p = BlockPathTypes.DAMAGE_CACTUS;
                            float s = Mth.lerp(0.5f, e.animationSpeedOld, e.animationSpeed);
                            Object snd = SoundEvents.NOTE_BLOCK_CHIME;
                            boolean g = ent.isOnGround();
                        }
                    }
                """.trimIndent(),
                "com/example/w4e/MyHorse.java" to """
                    package com.example.w4e;
                    import java.util.Random;
                    import net.minecraft.world.entity.animal.horse.AbstractHorse;
                    public class MyHorse extends AbstractHorse {
                        @Override
                        protected float generateRandomMaxHealth(Random r) {
                            return super.generateRandomMaxHealth(r) + 10.0F;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val layer = modDir.resolve("src/main/java/com/example/w4e/SampleLayer.java").readText()
        assertTrue("public void render(PoseStack ps" in layer, layer)
        assertFalse("GuiGraphics" in layer, layer)
        assertTrue("entity.level()" in layer, layer)
        val misc = modDir.resolve("src/main/java/com/example/w4e/Misc.java").readText()
        assertTrue("Level.ExplosionInteraction.BLOCK" in misc, misc)
        assertTrue("Font.DisplayMode.SEE_THROUGH" in misc, misc)
        assertTrue("Variant.DARK_BROWN" in misc, misc)
        assertTrue("BlockPathTypes.DAMAGE_OTHER" in misc, misc)
        assertTrue("e.walkAnimation.speed(0.5f)" in misc, misc)
        assertTrue("SoundEvents.NOTE_BLOCK_CHIME.value()" in misc, misc)
        assertTrue("ent.onGround()" in misc, misc)
        val horse = modDir.resolve("src/main/java/com/example/w4e/MyHorse.java").readText()
        assertFalse("@Override" in horse, horse)
        assertTrue("generateMaxHealth(r::nextInt)" in horse, horse)
    }

    @Test fun `remaps ModifyVariable INVOKE_ASSIGN local slot from target bytecode and skips ambiguous sites`() {
        val sdkDir = temp.resolve("sdk-invoke-assign").createDirectories()
        val srcJar = compileStubJar(
            sdkDir.resolve("src-1.19.2"),
            sdkDir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/client/SampleClient.java" to """
                    package net.minecraft.client;
                    public class SampleClient {
                        public int getLimit() { return 60; }
                        public int runTick(boolean flag) {
                            int limit = getLimit();
                            return limit + (flag ? 1 : 0);
                        }
                        public int dupCall() {
                            int a = getLimit();
                            int b = getLimit();
                            return a + b;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val dstJar = compileStubJar(
            sdkDir.resolve("dst-1.20.1"),
            sdkDir.resolve("forge-1.20.1.jar"),
            mapOf(
                "net/minecraft/client/SampleClient.java" to """
                    package net.minecraft.client;
                    public class SampleClient {
                        public int getLimit() { return 60; }
                        public int runTick(boolean flag) {
                            int extra = flag ? 1 : 0;
                            int limit = getLimit();
                            return limit + extra;
                        }
                        public int dupCall() {
                            int a = getLimit();
                            int b = getLimit();
                            return a + b;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("invoke-assign-mod"),
            mapOf(
                "com/example/mixin/SampleClientMixin.java" to """
                    package com.example.mixin;
                    import net.minecraft.client.SampleClient;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(SampleClient.class)
                    public class SampleClientMixin {
                        @ModifyVariable(method = "runTick", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/client/SampleClient;getLimit()I"), index = 2)
                        private int modLimit(int original) { return original; }
                        @ModifyVariable(method = "dupCall", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/client/SampleClient;getLimit()I"), index = 1)
                        private int modDup(int original) { return original; }
                    }
                """.trimIndent(),
            ),
        )
        val directSlot = Forge1192SdkIndex.resolveInvokeAssignSlot(
            jars = listOf(dstJar),
            targetClassBinaryName = "net.minecraft.client.SampleClient",
            methodSpec = "runTick",
            invokeOwnerInternal = "net/minecraft/client/SampleClient",
            invokeName = "getLimit",
            invokeDesc = "()I",
        )
        assertEquals(3, directSlot, "direct resolveInvokeAssignSlot returned $directSlot")
        val dupSlot = Forge1192SdkIndex.resolveInvokeAssignSlot(
            jars = listOf(dstJar),
            targetClassBinaryName = "net.minecraft.client.SampleClient",
            methodSpec = "dupCall",
            invokeOwnerInternal = "net/minecraft/client/SampleClient",
            invokeName = "getLimit",
            invokeDesc = "()I",
        )
        assertEquals(null, dupSlot, "dupCall should be null (ambiguous), got $dupSlot")
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val out = modDir.resolve("src/main/java/com/example/mixin/SampleClientMixin.java").readText()
        // In runTick(boolean flag): slot 0 = this, 1 = flag, 2 = extra, 3 = limit
        assertTrue("""index = 3""" in out, "changes=${result.passResults.flatMap { it.changes }}\n$out")
        // dupCall has two matching INVOKE_ASSIGN sites -> left untouched at index = 1
        assertTrue("""index = 1""" in out, out)
    }

    @Test fun `migrates AbstractSelectionList Entry 10-arg render and Wave 4F universal 1_20_1 APIs`() {
        val sdkDir = temp.resolve("sdk-w4f").createDirectories()
        val srcSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font { public void drawWordWrap(Object t, int x, int y, int w, int c) {} public int drawShadow(Object ps, String t, float x, float y, int c) { return 0; } }",
            "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; import com.mojang.blaze3d.vertex.PoseStack; import net.minecraft.client.gui.Font; public class Screen { protected Font font; public void render(PoseStack ps, int mx, int my, float pt) {} }",
            "net/minecraft/client/gui/components/AbstractSelectionList.java" to "package net.minecraft.client.gui.components; import com.mojang.blaze3d.vertex.PoseStack; public abstract class AbstractSelectionList<E extends AbstractSelectionList.Entry<E>> { public abstract static class Entry<E extends Entry<E>> { public abstract void render(PoseStack ps, int i, int t, int l, int w, int h, int mx, int my, boolean hov, float pt); } }",
            "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public enum BlockInteraction { NONE, BREAK, DESTROY } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public Explosion explode(Object e, double x, double y, double z, float r, Explosion.BlockInteraction bi) { return null; } }",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static float lerp(float a, float b, float c) { return 0; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public boolean isOnGround() { return false; } }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public float animationSpeedOld; public float animationSpeed; }",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity { public boolean canCutCorner(Object p) { return false; } }",
            "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java" to "package net.minecraft.client.renderer.entity.layers; public class HumanoidArmorLayer<T, M, A> { public HumanoidArmorLayer(Object p, A a, A b) {} }",
            "net/minecraft/world/entity/projectile/ProjectileUtil.java" to "package net.minecraft.world.entity.projectile; public class ProjectileUtil { public static Object getHitResult(Object e, java.util.function.Predicate<Object> p) { return null; } }",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> { public T create(Object l, Object t, Object n, Object pl, Object pos, Object st, boolean a, boolean b) { return null; } }",
            "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer { public boolean isRidingJumpable() { return false; } }",
            "net/minecraft/client/particle/ParticleProvider.java" to "package net.minecraft.client.particle; public interface ParticleProvider<T> { public interface Sprite<T> {} }",
            "net/minecraft/client/particle/ParticleEngine.java" to "package net.minecraft.client.particle; public class ParticleEngine { public interface SpriteParticleRegistration<T> {} }",
            "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent { public <T> void register(Object t, Object p) {} }",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource { public DamageSource bypassMagic() { return this; } public DamageSource bypassArmor() { return this; } }",
            "net/minecraftforge/client/ForgeHooksClient.java" to "package net.minecraftforge.client; import com.mojang.blaze3d.vertex.PoseStack; import net.minecraft.client.gui.screens.Screen; public class ForgeHooksClient { public static void drawScreen(Screen s, PoseStack ps, int x, int y, float pt) {} }",
            "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext { public static class Builder { public Builder(Object l) {} public LootContext create(Object s) { return null; } } }",
            "net/minecraft/world/level/entity/LevelEntityGetter.java" to "package net.minecraft.world.level.entity; public interface LevelEntityGetter<T> { void get(Object t, Object a, java.util.function.Consumer<T> c); }",
            "net/minecraft/world/level/entity/EntityTypeTest.java" to "package net.minecraft.world.level.entity; public interface EntityTypeTest<B, T> {}",
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraftforge/event/AddPackFindersEvent.java" to "package net.minecraftforge.event; public class AddPackFindersEvent { public void addRepositorySource(Object rs) {} public Object getPackType() { return null; } }",
            "net/minecraftforge/resource/PathPackResources.java" to "package net.minecraftforge.resource; public class PathPackResources { public PathPackResources(String n, Object p) {} }",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public class Registry { public static final Object STRUCTURE_TYPES = null; public static final Object PLACEMENT_MODIFIERS = null; }",
            "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public class DyeColor { public Object getMaterialColor() { return null; } }",
            "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate.java" to "package net.minecraft.world.level.levelgen.structure.templatesystem; public class StructureTemplate { public static class StructureBlockInfo { public Object pos; public Object state; public Object nbt; } }",
            "net/minecraftforge/common/ForgeMod.java" to "package net.minecraftforge.common; public class ForgeMod { public static final Object ATTACK_RANGE = null; }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSameIgnoreDurability(ItemStack a, ItemStack b) { return false; } }",
            "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { protected final Object slot = null; }",
            "net/minecraft/world/level/block/grower/AbstractTreeGrower.java" to "package net.minecraft.world.level.block.grower; public abstract class AbstractTreeGrower { protected abstract Object getConfiguredFeature(Object r, boolean f); }",
        )
        val dstSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics { public void drawWordWrap(Font f, Object t, int x, int y, int w, int c) {} public int drawString(Font f, String t, int x, int y, int c, boolean s) { return 0; } }",
            "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font { public enum DisplayMode { NORMAL, SEE_THROUGH } public int drawInBatch(String t, float x, float y, int c, boolean s, Object m, Object b, DisplayMode d, int bg, int l) { return 0; } }",
            "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; import net.minecraft.client.gui.Font; import net.minecraft.client.gui.GuiGraphics; public class Screen { protected Font font; public void render(GuiGraphics g, int mx, int my, float pt) {} }",
            "net/minecraft/client/gui/components/AbstractSelectionList.java" to "package net.minecraft.client.gui.components; import net.minecraft.client.gui.GuiGraphics; public abstract class AbstractSelectionList<E extends AbstractSelectionList.Entry<E>> { public abstract static class Entry<E extends Entry<E>> { public abstract void render(GuiGraphics g, int i, int t, int l, int w, int h, int mx, int my, boolean hov, float pt); } }",
            "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public enum BlockInteraction { KEEP, DESTROY, DESTROY_WITH_DECAY } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public enum ExplosionInteraction { NONE, BLOCK, MOB, TNT } public Explosion explode(Object e, double x, double y, double z, float r, ExplosionInteraction ei) { return null; } }",
            "net/minecraft/world/entity/WalkAnimationState.java" to "package net.minecraft.world.entity; public class WalkAnimationState { public float speed() { return 0; } public float speed(float pt) { return 0; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public boolean onGround() { return false; } }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public WalkAnimationState walkAnimation; }",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
            "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java" to "package net.minecraft.client.renderer.entity.layers; public class HumanoidArmorLayer<T, M, A> { public HumanoidArmorLayer(Object p, A a, A b, Object mm) {} }",
            "net/minecraft/world/entity/projectile/ProjectileUtil.java" to "package net.minecraft.world.entity.projectile; public class ProjectileUtil { public static Object getHitResultOnMoveVector(Object e, java.util.function.Predicate<Object> p) { return null; } }",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> { public T create(Object l, Object t, java.util.function.Consumer<T> c, Object pos, Object st, boolean a, boolean b) { return null; } }",
            "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer { public Object jumpableVehicle() { return null; } }",
            "net/minecraft/client/particle/ParticleProvider.java" to "package net.minecraft.client.particle; public interface ParticleProvider<T> { public interface Sprite<T> {} }",
            "net/minecraft/client/particle/ParticleEngine.java" to "package net.minecraft.client.particle; public class ParticleEngine { public interface SpriteParticleRegistration<T> {} }",
            "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent { public <T> void registerSpecial(Object t, Object p) {} public <T> void registerSpriteSet(Object t, Object p) {} public <T> void registerSprite(Object t, Object p) {} }",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
            "net/minecraftforge/client/ForgeHooksClient.java" to "package net.minecraftforge.client; import net.minecraft.client.gui.GuiGraphics; import net.minecraft.client.gui.screens.Screen; public class ForgeHooksClient { public static void drawScreen(Screen s, GuiGraphics g, int x, int y, float pt) {} }",
            "net/minecraft/world/level/storage/loot/LootParams.java" to "package net.minecraft.world.level.storage.loot; public class LootParams { public static class Builder { public Builder(Object l) {} public LootParams create(Object s) { return null; } } }",
            "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext {}",
            "net/minecraft/util/AbortableIterationConsumer.java" to "package net.minecraft.util; public interface AbortableIterationConsumer<T> { static <T> AbortableIterationConsumer<T> forConsumer(java.util.function.Consumer<T> c) { return null; } }",
            "net/minecraft/world/level/entity/EntityTypeTest.java" to "package net.minecraft.world.level.entity; public interface EntityTypeTest<B, T> {}",
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/world/level/entity/LevelEntityGetter.java" to "package net.minecraft.world.level.entity; import net.minecraft.util.AbortableIterationConsumer; import net.minecraft.world.phys.AABB; public interface LevelEntityGetter<T> { <U extends T> void get(EntityTypeTest<T, U> t, AABB a, AbortableIterationConsumer<U> c); }",
            "net/minecraft/server/packs/repository/RepositorySource.java" to "package net.minecraft.server.packs.repository; public interface RepositorySource { void loadPacks(java.util.function.Consumer<Object> c); }",
            "net/minecraftforge/resource/PathPackResources.java" to "package net.minecraftforge.resource; public class PathPackResources { public PathPackResources(String n, boolean b, Object p) {} }",
            "net/minecraft/core/registries/BuiltInRegistries.java" to "package net.minecraft.core.registries; public class BuiltInRegistries { public static final Object STRUCTURE_TYPE = null; public static final Object PLACEMENT_MODIFIER_TYPE = null; }",
            "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public class DyeColor { public Object getMapColor() { return null; } }",
            "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate.java" to "package net.minecraft.world.level.levelgen.structure.templatesystem; public class StructureTemplate { public record StructureBlockInfo(Object pos, Object state, Object nbt) {} }",
            "net/minecraftforge/common/ForgeMod.java" to "package net.minecraftforge.common; public class ForgeMod { public static final Object ENTITY_REACH = null; }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSameItem(ItemStack a, ItemStack b) { return false; } }",
            "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { public Object getType() { return null; } }",
            "net/minecraft/world/level/block/grower/AbstractTreeGrower.java" to "package net.minecraft.world.level.block.grower; import net.minecraft.resources.ResourceKey; public abstract class AbstractTreeGrower { protected abstract ResourceKey<Object> getConfiguredFeature(Object r, boolean f); }",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> { public static <T> ResourceKey<T> create(Object r, Object id) { return null; } }",
            "net/minecraft/util/ExtraCodecs.java" to "package net.minecraft.util; public class ExtraCodecs { public static final Object POSITIVE_INT = null; }",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4f-mod"),
            mapOf(
                "com/example/w4f/MyEntry.java" to """
                    package com.example.w4f;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.components.AbstractSelectionList;
                    public class MyEntry extends AbstractSelectionList.Entry<MyEntry> {
                        @Override
                        public void render(PoseStack ps, int i, int t, int l, int w, int h, int mx, int my, boolean hov, float pt) {}
                    }
                """.trimIndent(),
                "com/example/w4f/MyLayer.java" to """
                    package com.example.w4f;
                    import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                    public class MyLayer extends HumanoidArmorLayer<Object, Object, Object> {
                        public MyLayer(Object p, Object a, Object b) { super(p, a, b); }
                    }
                """.trimIndent(),
                "com/example/w4f/MyMob.java" to """
                    package com.example.w4f;
                    import net.minecraft.world.entity.Mob;
                    public class MyMob extends Mob {
                        @Override
                        public boolean canCutCorner(Object p) { return !isOnGround(); }
                    }
                """.trimIndent(),
                "com/example/w4f/MyScreen.java" to """
                    package com.example.w4f;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.screens.Screen;
                    public class MyScreen extends Screen {
                        @Override
                        public void render(PoseStack ps, int mx, int my, float pt) {
                            this.font.drawWordWrap("hi", 0, 0, 100, 0);
                        }
                    }
                """.trimIndent(),
                "com/example/w4f/MyArmor.java" to """
                    package com.example.w4f;
                    import net.minecraft.world.item.ArmorItem;
                    public class MyArmor extends ArmorItem {
                        public Object check() {
                            return new Object() {
                                public Object get() { return slot; }
                            };
                        }
                    }
                """.trimIndent(),
                "com/example/w4f/MyMixin.java" to """
                    package com.example.w4f;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(Object.class)
                    public class MyMixin {
                        @ModifyArg(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraftforge/client/ForgeHooksClient;drawScreen(Lnet/minecraft/client/gui/screens/Screen;Lcom/mojang/blaze3d/vertex/PoseStack;IIF)V", remap = false), index = 2)
                        private int modX(int x) { return x; }
                    }
                """.trimIndent(),
                "com/example/w4f/MyGrower.java" to """
                    package com.example.w4f;
                    import net.minecraft.world.level.block.grower.AbstractTreeGrower;
                    public class MyGrower extends AbstractTreeGrower {
                        @Override
                        protected Holder<? extends ConfiguredFeature<?, ?>> getConfiguredFeature(Object r, boolean f) {
                            Object cf = server.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE).get(FEATURE_ID);
                            return Holder.direct(cf);
                        }
                    }
                """.trimIndent(),
                "com/example/w4f/Samples.java" to """
                    package com.example.w4f;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.particle.ParticleProvider;
                    import net.minecraft.client.player.LocalPlayer;
                    import net.minecraft.core.Registry;
                    import net.minecraft.util.Mth;
                    import net.minecraft.world.damagesource.DamageSource;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.projectile.ProjectileUtil;
                    import net.minecraft.world.item.DyeColor;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Explosion;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.entity.LevelEntityGetter;
                    import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
                    import net.minecraft.world.level.storage.loot.LootContext;
                    import net.minecraftforge.client.event.RegisterParticleProvidersEvent;
                    import net.minecraftforge.common.ForgeMod;
                    import net.minecraftforge.event.AddPackFindersEvent;
                    import net.minecraftforge.resource.PathPackResources;
                    public class Samples {
                        static class MyProv implements ParticleProvider<Object> {}
                        static class DrawCtx { Font fontRenderer; PoseStack poseStack; }
                        public void drawWrapped(DrawCtx ctx) {
                            ctx.fontRenderer.drawShadow(ctx.poseStack, "txt", 1f, 2f, 3);
                        }
                        public void run(Level level, LivingEntity e, EntityType<?> et, LocalPlayer lp,
                                        RegisterParticleProvidersEvent rpe, DamageSource ds,
                                        LevelEntityGetter<Object> leg, AddPackFindersEvent apfe,
                                        DyeColor dc, StructureTemplate.StructureBlockInfo info,
                                        ItemStack a, ItemStack b, boolean flag) {
                            final Explosion.BlockInteraction mode = flag ? Explosion.BlockInteraction.DESTROY : Explosion.BlockInteraction.NONE;
                            level.explode(e, 0, 0, 0, 1.0F, mode);
                            float sp = Mth.lerp(0.5f, e.animationSpeedOld, e.animationSpeed);
                            ProjectileUtil.getHitResult(e, x -> true);
                            et.create(level, null, null, null, null, null, false, false);
                            boolean j = lp.isRidingJumpable();
                            rpe.register(null, new MyProv());
                            DamageSource ds2 = ds.bypassArmor().bypassMagic();
                            LootContext.Builder lb = new LootContext.Builder(level);
                            LootContext lc = lb.create(null);
                            leg.get(null, null, obj -> { System.out.println(obj); });
                            apfe.addRepositorySource((consumer, ctor) -> {
                                Pack p = Pack.create("x:y", true, () -> new PathPackResources("y", null), ctor, null, null);
                            });
                            Object st = Registry.STRUCTURE_TYPES;
                            Object pm = Registry.PLACEMENT_MODIFIERS;
                            Object mc = dc.getMaterialColor();
                            Object bp = info.pos;
                            Object ar = ForgeMod.ATTACK_RANGE;
                            boolean same = ItemStack.isSameIgnoreDurability(a, b);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val spawnJson = modDir.resolve("src/main/resources/data/example/forge/structure_modifier/modify_spawn.json")
        spawnJson.parent.createDirectories()
        spawnJson.writeText("""{"type":"example:add_spawn","spawn":{"type":"example:mob","minCount":-2,"maxCount":1,"weight":10}}""")
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val entry = modDir.resolve("src/main/java/com/example/w4f/MyEntry.java").readText()
        assertTrue("GuiGraphics" in entry, entry)
        val layer = modDir.resolve("src/main/java/com/example/w4f/MyLayer.java").readText()
        assertTrue("Minecraft.getInstance().getModelManager()" in layer, layer)
        val mob = modDir.resolve("src/main/java/com/example/w4f/MyMob.java").readText()
        assertFalse("@Override" in mob, mob)
        assertTrue("!onGround()" in mob, mob)
        val scr = modDir.resolve("src/main/java/com/example/w4f/MyScreen.java").readText()
        assertTrue("drawWordWrap(this.font," in scr, scr)
        val armor = modDir.resolve("src/main/java/com/example/w4f/MyArmor.java").readText()
        assertTrue("MyArmor.this.getType().getSlot()" in armor, armor)
        val grower = modDir.resolve("src/main/java/com/example/w4f/MyGrower.java").readText()
        assertTrue("ResourceKey<ConfiguredFeature<?, ?>>" in grower, grower)
        assertTrue("ResourceKey.create(Registries.CONFIGURED_FEATURE, FEATURE_ID)" in grower, grower)
        val samples = modDir.resolve("src/main/java/com/example/w4f/Samples.java").readText()
        assertTrue("Level.ExplosionInteraction mode" in samples, samples)
        assertTrue("Level.ExplosionInteraction.BLOCK" in samples, samples)
        assertTrue("Level.ExplosionInteraction.NONE" in samples, samples)
        assertTrue("e.walkAnimation.speed(0.5f)" in samples, samples)
        assertTrue("ProjectileUtil.getHitResultOnMoveVector" in samples, samples)
        assertTrue("et.create(level, null, null, null, null, false, false)" in samples, samples)
        assertTrue("lp.jumpableVehicle() != null" in samples, samples)
        assertTrue("rpe.registerSpecial(" in samples, samples)
        assertTrue("LegacyFontUtil.draw(" in samples, samples)
        assertFalse("bypassMagic" in samples, samples)
        assertFalse("bypassArmor" in samples, samples)
        val mixinOut = modDir.resolve("src/main/java/com/example/w4f/MyMixin.java").readText()
        assertTrue("drawScreen(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphics;IIF)V" in mixinOut, mixinOut)
        assertTrue("LootParams lc = lb.create(null);" in samples, samples)
        assertTrue("AbortableIterationConsumer.forConsumer(" in samples, samples)
        assertTrue("Pack.readMetaAndCreate(" in samples, samples)
        assertTrue("new PathPackResources(\"y\", true, null)" in samples, samples)
        assertTrue("BuiltInRegistries.STRUCTURE_TYPE" in samples, samples)
        assertTrue("BuiltInRegistries.PLACEMENT_MODIFIER_TYPE" in samples, samples)
        assertTrue("dc.getMapColor()" in samples, samples)
        assertTrue("info.pos()" in samples, samples)
        assertTrue("ForgeMod.ENTITY_REACH" in samples, samples)
        assertTrue("ItemStack.isSameItem(a, b)" in samples, samples)
        assertTrue(modDir.resolve("src/main/java/com/example/w4f/modporter_compat/LegacyFontUtil.java").toFile().isFile())
        val migratedSpawnJson = spawnJson.readText()
        assertTrue("\"minCount\": 1" in migratedSpawnJson, migratedSpawnJson)
        assertTrue("\"maxCount\": 1" in migratedSpawnJson, migratedSpawnJson)
    }

    @Test fun `migrates Wave 4G RenderLevelLastEvent, TagsProvider lookupProvider, LootTableProvider BlockLoot, and RecipeCategory`() {
        val sdkDir = temp.resolve("sdk-w4g").createDirectories()
        val srcSources = linkedMapOf(
            "com/mojang/datafixers/util/Pair.java" to "package com.mojang.datafixers.util; public class Pair<A, B> { public static <A, B> Pair<A, B> of(A a, B b) { return null; } }",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput() { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/tags/TagsProvider.java" to "package net.minecraft.data.tags; public abstract class TagsProvider<T> { protected abstract void addTags(); }",
            "net/minecraft/data/tags/BlockTagsProvider.java" to "package net.minecraft.data.tags; import net.minecraft.data.DataGenerator; public abstract class BlockTagsProvider extends TagsProvider<Object> { public BlockTagsProvider(DataGenerator g, String id, Object efh) {} public BlockTagsProvider(net.minecraft.data.PackOutput o, String id, Object efh) {} }",
            "net/minecraft/data/tags/ItemTagsProvider.java" to "package net.minecraft.data.tags; import net.minecraft.data.DataGenerator; public abstract class ItemTagsProvider extends TagsProvider<Object> { public ItemTagsProvider(DataGenerator g, BlockTagsProvider b, String id, Object efh) {} }",
            "net/minecraft/data/loot/BlockLoot.java" to "package net.minecraft.data.loot; public abstract class BlockLoot { protected void addTables() {} protected Iterable<Object> getKnownBlocks() { return null; } }",
            "net/minecraft/data/loot/LootTableProvider.java" to "package net.minecraft.data.loot; import net.minecraft.data.DataGenerator; public class LootTableProvider { public LootTableProvider(DataGenerator g) {} protected java.util.List<com.mojang.datafixers.util.Pair<Object, Object>> getTables() { return null; } }",
            "net/minecraft/data/recipes/ShapedRecipeBuilder.java" to "package net.minecraft.data.recipes; public class ShapedRecipeBuilder { public static ShapedRecipeBuilder shaped(Object item) { return null; } public static ShapedRecipeBuilder shaped(Object item, int count) { return null; } }",
            "net/minecraft/data/recipes/ShapelessRecipeBuilder.java" to "package net.minecraft.data.recipes; public class ShapelessRecipeBuilder { public static ShapelessRecipeBuilder shapeless(Object item) { return null; } }",
            "net/minecraftforge/client/event/RenderLevelLastEvent.java" to "package net.minecraftforge.client.event; public class RenderLevelLastEvent {}",
            "net/minecraftforge/common/data/ExistingFileHelper.java" to "package net.minecraftforge.common.data; public class ExistingFileHelper {}",
            "net/minecraftforge/data/event/GatherDataEvent.java" to "package net.minecraftforge.data.event; import net.minecraft.data.DataGenerator; import net.minecraftforge.common.data.ExistingFileHelper; public class GatherDataEvent { public DataGenerator getGenerator() { return null; } public ExistingFileHelper getExistingFileHelper() { return null; } }",
        )
        val dstSources = linkedMapOf(
            "com/mojang/datafixers/util/Pair.java" to "package com.mojang.datafixers.util; public class Pair<A, B> { public static <A, B> Pair<A, B> of(A a, B b) { return null; } }",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public class HolderLookup { public interface Provider {} }",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput() { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/tags/TagsProvider.java" to "package net.minecraft.data.tags; import java.util.concurrent.CompletableFuture; import net.minecraft.core.HolderLookup; public abstract class TagsProvider<T> { public interface TagLookup<T> {} protected abstract void addTags(HolderLookup.Provider p); public CompletableFuture<TagLookup<T>> contentsGetter() { return null; } }",
            "net/minecraftforge/common/data/BlockTagsProvider.java" to "package net.minecraftforge.common.data; import java.util.concurrent.CompletableFuture; import net.minecraft.core.HolderLookup; import net.minecraft.data.PackOutput; import net.minecraft.data.tags.TagsProvider; public abstract class BlockTagsProvider extends TagsProvider<Object> { public BlockTagsProvider(PackOutput o, CompletableFuture<HolderLookup.Provider> lp, String id, Object efh) {} }",
            "net/minecraft/data/tags/ItemTagsProvider.java" to "package net.minecraft.data.tags; import java.util.concurrent.CompletableFuture; import net.minecraft.core.HolderLookup; import net.minecraft.data.PackOutput; public abstract class ItemTagsProvider extends TagsProvider<Object> { public ItemTagsProvider(PackOutput o, CompletableFuture<HolderLookup.Provider> lp, CompletableFuture<TagLookup<Object>> bt, String id, Object efh) {} }",
            "net/minecraft/world/flag/FeatureFlagSet.java" to "package net.minecraft.world.flag; public class FeatureFlagSet {}",
            "net/minecraft/world/flag/FeatureFlags.java" to "package net.minecraft.world.flag; public class FeatureFlags { public static final Registry REGISTRY = null; public interface Registry { FeatureFlagSet allFlags(); } }",
            "net/minecraft/data/loot/BlockLootSubProvider.java" to "package net.minecraft.data.loot; import java.util.Set; import net.minecraft.world.flag.FeatureFlagSet; public abstract class BlockLootSubProvider { protected BlockLootSubProvider(Set<Object> items, FeatureFlagSet flags) {} protected abstract void generate(); }",
            "net/minecraft/data/loot/LootTableProvider.java" to "package net.minecraft.data.loot; import java.util.List; import java.util.Set; import net.minecraft.data.PackOutput; public class LootTableProvider { public static class SubProviderEntry { public SubProviderEntry(Object s, Object ps) {} } public LootTableProvider(PackOutput o, Set<Object> s, List<SubProviderEntry> l) {} }",
            "net/minecraft/data/recipes/RecipeCategory.java" to "package net.minecraft.data.recipes; public enum RecipeCategory { MISC }",
            "net/minecraft/data/recipes/ShapedRecipeBuilder.java" to "package net.minecraft.data.recipes; public class ShapedRecipeBuilder { public static ShapedRecipeBuilder shaped(RecipeCategory c, Object item) { return null; } public static ShapedRecipeBuilder shaped(RecipeCategory c, Object item, int count) { return null; } }",
            "net/minecraft/data/recipes/ShapelessRecipeBuilder.java" to "package net.minecraft.data.recipes; public class ShapelessRecipeBuilder { public static ShapelessRecipeBuilder shapeless(RecipeCategory c, Object item) { return null; } }",
            "net/minecraftforge/client/event/RenderLevelStageEvent.java" to "package net.minecraftforge.client.event; public class RenderLevelStageEvent { public enum Stage { AFTER_TRANSLUCENT_BLOCKS } public Stage getStage() { return null; } }",
            "net/minecraftforge/common/data/ExistingFileHelper.java" to "package net.minecraftforge.common.data; public class ExistingFileHelper {}",
            "net/minecraftforge/data/event/GatherDataEvent.java" to "package net.minecraftforge.data.event; import java.util.concurrent.CompletableFuture; import net.minecraft.core.HolderLookup; import net.minecraft.data.DataGenerator; import net.minecraftforge.common.data.ExistingFileHelper; public class GatherDataEvent { public DataGenerator getGenerator() { return null; } public ExistingFileHelper getExistingFileHelper() { return null; } public CompletableFuture<HolderLookup.Provider> getLookupProvider() { return null; } }",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4g-mod"),
            mapOf(
                "com/example/w4g/ClientRender.java" to """
                    package com.example.w4g;
                    import net.minecraftforge.client.event.RenderLevelLastEvent;
                    public class ClientRender {
                        public void onRender(RenderLevelLastEvent event) {
                            System.out.println(event);
                        }
                    }
                """.trimIndent(),
                "com/example/w4g/BlockTagGen.java" to """
                    package com.example.w4g;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraft.data.tags.BlockTagsProvider;
                    import net.minecraftforge.common.data.ExistingFileHelper;
                    public class BlockTagGen extends BlockTagsProvider {
                        public BlockTagGen(DataGenerator generator, ExistingFileHelper helper) {
                            super(generator, "w4g", helper);
                        }
                        @Override
                        protected void addTags() {}
                    }
                """.trimIndent(),
                "com/example/w4g/ItemTagGen.java" to """
                    package com.example.w4g;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraft.data.tags.BlockTagsProvider;
                    import net.minecraft.data.tags.ItemTagsProvider;
                    import net.minecraftforge.common.data.ExistingFileHelper;
                    public class ItemTagGen extends ItemTagsProvider {
                        public ItemTagGen(DataGenerator generator, BlockTagsProvider blockTags, ExistingFileHelper helper) {
                            super(generator, blockTags, "w4g", helper);
                        }
                        @Override
                        protected void addTags() {}
                    }
                """.trimIndent(),
                "com/example/w4g/LootTableGen.java" to """
                    package com.example.w4g;
                    import com.mojang.datafixers.util.Pair;
                    import java.util.List;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraft.data.loot.BlockLoot;
                    import net.minecraft.data.loot.LootTableProvider;
                    public class LootTableGen extends LootTableProvider {
                        private final List<Pair<Object, Object>> tables = List.of(Pair.of((java.util.function.Supplier<Object>) BlockProvider::new, "BLOCK"));
                        public LootTableGen(DataGenerator generator) {
                            super(generator);
                        }
                        @Override
                        protected List<Pair<Object, Object>> getTables() {
                            return this.tables;
                        }
                        private static class BlockProvider extends BlockLoot {
                            @Override
                            protected void addTables() {}
                        }
                    }
                """.trimIndent(),
                "com/example/w4g/RecipeGen.java" to """
                    package com.example.w4g;
                    import net.minecraft.data.recipes.ShapedRecipeBuilder;
                    import net.minecraft.data.recipes.ShapelessRecipeBuilder;
                    public class RecipeGen {
                        public void build(Object item) {
                            ShapedRecipeBuilder.shaped(item);
                            ShapedRecipeBuilder.shaped(item, 4);
                            ShapelessRecipeBuilder.shapeless(item);
                        }
                    }
                """.trimIndent(),
                "com/example/w4g/DataSetup.java" to """
                    package com.example.w4g;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraftforge.common.data.ExistingFileHelper;
                    import net.minecraftforge.data.event.GatherDataEvent;
                    public class DataSetup {
                        public void onGatherData(GatherDataEvent event) {
                            DataGenerator gen = event.getGenerator();
                            ExistingFileHelper efh = event.getExistingFileHelper();
                            BlockTagGen bt = new BlockTagGen(gen, efh);
                            new ItemTagGen(gen, bt, efh);
                            new LootTableGen(gen);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val render = modDir.resolve("src/main/java/com/example/w4g/ClientRender.java").readText()
        assertTrue("RenderLevelStageEvent event" in render, render)
        assertTrue("event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS" in render, render)
        assertFalse("RenderLevelLastEvent" in render, render)

        val btGen = modDir.resolve("src/main/java/com/example/w4g/BlockTagGen.java").readText()
        assertTrue("net.minecraftforge.common.data.BlockTagsProvider" in btGen, btGen)
        assertFalse("net.minecraft.data.tags.BlockTagsProvider" in btGen, btGen)
        assertTrue("CompletableFuture<HolderLookup.Provider> lookupProvider" in btGen, btGen)
        assertTrue("super(generator.getPackOutput(), lookupProvider, \"w4g\", helper);" in btGen, btGen)
        assertTrue("void addTags(HolderLookup.Provider provider)" in btGen, btGen)

        val itGen = modDir.resolve("src/main/java/com/example/w4g/ItemTagGen.java").readText()
        assertTrue("net.minecraftforge.common.data.BlockTagsProvider" in itGen, itGen)
        assertFalse("net.minecraft.data.tags.BlockTagsProvider" in itGen, itGen)
        assertTrue("CompletableFuture<HolderLookup.Provider> lookupProvider" in itGen, itGen)
        assertTrue("super(generator.getPackOutput(), lookupProvider, blockTags.contentsGetter(), \"w4g\", helper);" in itGen, itGen)
        assertTrue("void addTags(HolderLookup.Provider provider)" in itGen, itGen)

        val dataSetup = modDir.resolve("src/main/java/com/example/w4g/DataSetup.java").readText()
        assertTrue("new BlockTagGen(gen, event.getLookupProvider(), efh)" in dataSetup, dataSetup)
        assertTrue("new ItemTagGen(gen, event.getLookupProvider(), bt, efh)" in dataSetup, dataSetup)

        val loot = modDir.resolve("src/main/java/com/example/w4g/LootTableGen.java").readText()
        assertTrue("extends BlockLootSubProvider" in loot, loot)
        assertTrue("super(Set.of(), FeatureFlags.REGISTRY.allFlags());" in loot, loot)
        assertTrue("void generate()" in loot, loot)
        assertTrue("new LootTableProvider.SubProviderEntry(" in loot, loot)
        assertFalse("protected List<Pair<Object, Object>> getTables()" in loot, loot)
        assertFalse("private final List<Pair<Object, Object>> tables" in loot, loot)

        val recipe = modDir.resolve("src/main/java/com/example/w4g/RecipeGen.java").readText()
        assertTrue("ShapedRecipeBuilder.shaped(RecipeCategory.MISC, item)" in recipe, recipe)
        assertTrue("ShapedRecipeBuilder.shaped(RecipeCategory.MISC, item, 4)" in recipe, recipe)
        assertTrue("ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, item)" in recipe, recipe)
    }

    @Test fun `migrates Wave 4H setEnchantmentCategories, inline Screen blit, TextureStitch listener pruning, and RecipeProvider buildRecipes`() {
        val sdkDir = temp.resolve("sdk-w4h").createDirectories()
        val srcSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShaderTexture(int i, Object rl) {} }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String ns, String path) {} }",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component translatable(String k) { return null; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; public abstract class CreativeModeTab { public CreativeModeTab(String l) {} public abstract ItemStack makeIcon(); public CreativeModeTab setEnchantmentCategories(Object... cats) { return this; } }",
            "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; import com.mojang.blaze3d.vertex.PoseStack; public class Screen { public static void blit(PoseStack ps, int x, int y, int u, int v, int w, int h, int tw, int th) {} }",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput() { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/recipes/RecipeProvider.java" to "package net.minecraft.data.recipes; import net.minecraft.data.DataGenerator; public abstract class RecipeProvider { public RecipeProvider(DataGenerator g) {} protected abstract void buildCraftingRecipes(java.util.function.Consumer<Object> c); }",
            "net/minecraftforge/client/event/ContainerScreenEvent.java" to "package net.minecraftforge.client.event; import com.mojang.blaze3d.vertex.PoseStack; public class ContainerScreenEvent { public static class Render extends ContainerScreenEvent { public static class Background extends Render { public PoseStack getPoseStack() { return null; } } } }",
            "net/minecraftforge/client/event/TextureStitchEvent.java" to "package net.minecraftforge.client.event; public class TextureStitchEvent { public static class Pre extends TextureStitchEvent { public void addSprite(Object rl) {} } }",
            "net/minecraftforge/eventbus/api/IEventBus.java" to "package net.minecraftforge.eventbus.api; public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> c); }",
        )
        val dstSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShaderTexture(int i, Object rl) {} }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public ResourceLocation(String ns, String path) {} }",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component translatable(String k) { return null; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; import net.minecraft.network.chat.Component; public class CreativeModeTab { public static Builder builder() { return null; } public static class Builder { public Builder title(Component c) { return this; } public Builder icon(java.util.function.Supplier<ItemStack> s) { return this; } public CreativeModeTab build() { return null; } } }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; import net.minecraft.resources.ResourceLocation; public class GuiGraphics { public void blit(ResourceLocation t, int x, int y, int u, int v, int w, int h, int tw, int th) {} }",
            "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public class Screen {}",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput() { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/recipes/RecipeProvider.java" to "package net.minecraft.data.recipes; import net.minecraft.data.PackOutput; public abstract class RecipeProvider { public RecipeProvider(PackOutput o) {} protected abstract void buildRecipes(java.util.function.Consumer<Object> c); }",
            "net/minecraftforge/client/event/ContainerScreenEvent.java" to "package net.minecraftforge.client.event; import net.minecraft.client.gui.GuiGraphics; public class ContainerScreenEvent { public static class Render extends ContainerScreenEvent { public static class Background extends Render { public GuiGraphics getGuiGraphics() { return null; } } } }",
            "net/minecraftforge/eventbus/api/IEventBus.java" to "package net.minecraftforge.eventbus.api; public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> c); }",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4h-mod"),
            mapOf(
                "com/example/w4h/SampleClient.java" to """
                    package com.example.w4h;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraftforge.client.event.ContainerScreenEvent;
                    import net.minecraftforge.client.event.TextureStitchEvent;
                    public class SampleClient {
                        public static final ResourceLocation SLOT_TEX = new ResourceLocation("contractmod", "item/empty_slot");
                        public void onBg(ContainerScreenEvent.Render.Background event) {
                            if (true) {
                                RenderSystem.setShaderTexture(0, SLOT_TEX);
                                Screen.blit(event.getPoseStack(), 10, 20, 7, 7, 18, 18, 256, 256);
                            }
                        }
                        public static void onTextureStitch(TextureStitchEvent.Pre event) {
                            event.addSprite(SLOT_TEX);
                        }
                    }
                """.trimIndent(),
                "com/example/w4h/SampleMod.java" to """
                    package com.example.w4h;
                    import net.minecraft.world.item.CreativeModeTab;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraftforge.eventbus.api.IEventBus;
                    public class SampleMod {
                        public static final CreativeModeTab TAB = new CreativeModeTab("contractmod") {
                            @Override
                            public ItemStack makeIcon() { return new ItemStack(); }
                        }.setEnchantmentCategories("A", "B");
                        public void init(IEventBus bus) {
                            bus.addListener(SampleClient::onTextureStitch);
                        }
                    }
                """.trimIndent(),
                "com/example/w4h/SampleRecipes.java" to """
                    package com.example.w4h;
                    import java.util.function.Consumer;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraft.data.recipes.RecipeProvider;
                    public class SampleRecipes extends RecipeProvider {
                        public SampleRecipes(DataGenerator g) { super(g); }
                        @Override
                        protected void buildCraftingRecipes(Consumer<Object> consumer) {}
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val client = modDir.resolve("src/main/java/com/example/w4h/SampleClient.java").readText()
        assertTrue("event.getGuiGraphics().blit(SLOT_TEX, 10, 20, 7, 7, 18, 18, 256, 256)" in client, client)
        assertFalse("onTextureStitch" in client, client)
        val mod = modDir.resolve("src/main/java/com/example/w4h/SampleMod.java").readText()
        assertFalse("setEnchantmentCategories" in mod, mod)
        assertFalse("addListener(SampleClient::onTextureStitch)" in mod, mod)
        val recipes = modDir.resolve("src/main/java/com/example/w4h/SampleRecipes.java").readText()
        assertTrue("void buildRecipes(Consumer<Object> consumer)" in recipes, recipes)
        assertFalse("buildCraftingRecipes" in recipes, recipes)
        val atlasJson = modDir.resolve("src/main/resources/assets/contractmod/atlases/blocks.json")
        assertTrue(atlasJson.toFile().isFile(), "Expected atlas JSON emitted from static ResourceLocation field")
        assertTrue("contractmod:item/empty_slot" in atlasJson.readText(), atlasJson.readText())
    }

    @Test fun `remaps Inject descriptor across pure forwarding overload and skips non-forwarding sites`() {
        val sdkDir = temp.resolve("sdk-w4i").createDirectories()
        val srcSources = linkedMapOf(
            "com/example/sdk/Dropper.java" to """
                package com.example.sdk;
                public class Dropper {
                    public static void helper(String s, int n) {}
                    public static void drop(String s, int n) { helper(s, n); }
                    public static void multi(String s, int n) { helper(s, n); }
                }
            """.trimIndent(),
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
        )
        val dstSources = linkedMapOf(
            "com/example/sdk/Dropper.java" to """
                package com.example.sdk;
                public class Dropper {
                    public static void helper(String s, int n) {}
                    public static void sideEffect() {}
                    public static void drop(String s, int n) { drop(s, n, true); }
                    public static void drop(String s, int n, boolean flag) { helper(s, n); }
                    public static void multi(String s, int n) { sideEffect(); multi(s, n, true); }
                    public static void multi(String s, int n, boolean flag) { helper(s, n); }
                }
            """.trimIndent(),
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4i-mod"),
            mapOf(
                "com/example/w4i/DropperMixin.java" to """
                    package com.example.w4i;
                    import com.example.sdk.Dropper;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Dropper.class)
                    public class DropperMixin {
                        @Inject(method = "drop(Ljava/lang/String;I)V", at = @At(value = "INVOKE", target = "Lcom/example/sdk/Dropper;helper(Ljava/lang/String;I)V"), cancellable = true)
                        private static void onDrop(String s, int n, CallbackInfo ci) {}
                        @Inject(method = "multi(Ljava/lang/String;I)V", at = @At(value = "INVOKE", target = "Lcom/example/sdk/Dropper;helper(Ljava/lang/String;I)V"))
                        private static void onMulti(String s, int n, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val out = modDir.resolve("src/main/java/com/example/w4i/DropperMixin.java").readText()
        assertTrue("""method = "drop(Ljava/lang/String;IZ)V"""" in out, out)
        assertTrue("onDrop(String s, int n, boolean _mpExtra0, CallbackInfo ci)" in out, out)
        // multi() calls sideEffect() before delegating -> fail-closed, left untouched
        assertTrue("""method = "multi(Ljava/lang/String;I)V"""" in out, out)
        assertTrue("onMulti(String s, int n, CallbackInfo ci)" in out, out)
    }

    @Test fun `removes unused dropped Inject parameters using paired SDK proof and rejects used or ambiguous cases`() {
        val sdkDir = temp.resolve("sdk-w4j").createDirectories()
        val srcSources = linkedMapOf(
            "com/example/sdk/Actor.java" to "package com.example.sdk; public class Actor { public Actor(String s, int n, Object extra) {} public void usedMethod(String s, Object extra) {} public void ambig(int a, int b) {} }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
        )
        val dstSources = linkedMapOf(
            "com/example/sdk/Actor.java" to "package com.example.sdk; public class Actor { public Actor(String s, int n) {} public void usedMethod(String s) {} public void ambig(int x) {} }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4j-mod"),
            mapOf(
                "com/example/w4j/ActorMixin.java" to """
                    package com.example.w4j;
                    import com.example.sdk.Actor;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Actor.class)
                    public class ActorMixin {
                        @Inject(method = "<init>", at = @At(value = "TAIL"))
                        private void onInit(String s, int n, Object extra, CallbackInfo ci) {
                            System.out.println(s);
                        }
                        @Inject(method = "usedMethod", at = @At(value = "HEAD"))
                        private void onUsed(String s, Object extra, CallbackInfo ci) {
                            System.out.println(extra);
                        }
                        @Inject(method = "ambig", at = @At(value = "HEAD"))
                        private void onAmbig(int a, int b, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val out = modDir.resolve("src/main/java/com/example/w4j/ActorMixin.java").readText()
        assertTrue("onInit(String s, int n, CallbackInfo ci)" in out, out)
        assertTrue("onUsed(String s, Object extra, CallbackInfo ci)" in out, out)
        assertTrue("onAmbig(int a, int b, CallbackInfo ci)" in out, out)
    }

    @Test fun `migrates Wave 4K IndirectEntityDamageSource subclass, setProjectile, SimpleRecipeSerializer, and CustomRecipe ctor`() {
        val sdkDir = temp.resolve("sdk-w4k").createDirectories()
        val srcSources = linkedMapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource { protected final String msgId = \"\"; public DamageSource setProjectile() { return this; } }",
            "net/minecraft/world/damagesource/EntityDamageSource.java" to "package net.minecraft.world.damagesource; import net.minecraft.world.entity.Entity; public class EntityDamageSource extends DamageSource { protected final Entity entity; public EntityDamageSource(String m, Entity e) { this.entity = e; } }",
            "net/minecraft/world/damagesource/IndirectEntityDamageSource.java" to "package net.minecraft.world.damagesource; import net.minecraft.world.entity.Entity; public class IndirectEntityDamageSource extends EntityDamageSource { public IndirectEntityDamageSource(String m, Entity d, Entity c) { super(m, d); } }",
            "net/minecraft/world/item/crafting/CustomRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.resources.ResourceLocation; public abstract class CustomRecipe { public CustomRecipe(ResourceLocation id) {} }",
            "net/minecraft/world/item/crafting/SimpleRecipeSerializer.java" to "package net.minecraft.world.item.crafting; import net.minecraft.resources.ResourceLocation; public class SimpleRecipeSerializer<T> { public SimpleRecipeSerializer(java.util.function.Function<ResourceLocation, T> f) {} }",
        )
        val dstSources = linkedMapOf(
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { static <T> Holder<T> direct(T v) { return null; } }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/damagesource/DamageType.java" to "package net.minecraft.world.damagesource; public record DamageType(String msgId, float exhaustion) {}",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; import net.minecraft.core.Holder; import net.minecraft.world.entity.Entity; public class DamageSource { public DamageSource(Holder<DamageType> t, Entity d, Entity c) {} public Entity getDirectEntity() { return null; } public String getMsgId() { return \"\"; } }",
            "net/minecraft/world/item/crafting/CraftingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }",
            "net/minecraft/world/item/crafting/CustomRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.resources.ResourceLocation; public abstract class CustomRecipe { public CustomRecipe(ResourceLocation id, CraftingBookCategory cat) {} }",
            "net/minecraft/world/item/crafting/SimpleCraftingRecipeSerializer.java" to "package net.minecraft.world.item.crafting; import net.minecraft.resources.ResourceLocation; public class SimpleCraftingRecipeSerializer<T> { public interface Factory<T> { T create(ResourceLocation id, CraftingBookCategory cat); } public SimpleCraftingRecipeSerializer(Factory<T> f) {} }",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4k-mod"),
            mapOf(
                "com/example/w4k/MyDamage.java" to """
                    package com.example.w4k;
                    import net.minecraft.world.damagesource.IndirectEntityDamageSource;
                    import net.minecraft.world.entity.Entity;
                    public class MyDamage extends IndirectEntityDamageSource {
                        public MyDamage(String msg, Entity d, Entity c) { super(msg, d, c); }
                        public String info() { return this.msgId + this.entity; }
                    }
                """.trimIndent(),
                "com/example/w4k/Caller.java" to """
                    package com.example.w4k;
                    import net.minecraft.world.damagesource.DamageSource;
                    import net.minecraft.world.entity.Entity;
                    public class Caller {
                        public DamageSource make(Entity d, Entity c) {
                            return new MyDamage("shot", d, c).setProjectile();
                        }
                    }
                """.trimIndent(),
                "com/example/w4k/MyRecipe.java" to """
                    package com.example.w4k;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.item.crafting.CustomRecipe;
                    public class MyRecipe extends CustomRecipe {
                        public MyRecipe(ResourceLocation id) { super(id); }
                    }
                """.trimIndent(),
                "com/example/w4k/MySerializers.java" to """
                    package com.example.w4k;
                    import net.minecraft.world.item.crafting.SimpleRecipeSerializer;
                    public class MySerializers {
                        public static final SimpleRecipeSerializer<MyRecipe> SER = new SimpleRecipeSerializer<>(MyRecipe::new);
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val dmg = modDir.resolve("src/main/java/com/example/w4k/MyDamage.java").readText()
        assertTrue("extends DamageSource" in dmg, dmg)
        assertTrue("super(Holder.direct(new DamageType(msg, 0.1F)), d, c);" in dmg, dmg)
        assertTrue("this.getMsgId()" in dmg, dmg)
        assertTrue("this.getDirectEntity()" in dmg, dmg)
        assertFalse("IndirectEntityDamageSource" in dmg, dmg)
        val caller = modDir.resolve("src/main/java/com/example/w4k/Caller.java").readText()
        assertFalse("setProjectile" in caller, caller)
        val recipe = modDir.resolve("src/main/java/com/example/w4k/MyRecipe.java").readText()
        assertTrue("public MyRecipe(ResourceLocation id, CraftingBookCategory category)" in recipe, recipe)
        assertTrue("super(id, category);" in recipe, recipe)
        val ser = modDir.resolve("src/main/java/com/example/w4k/MySerializers.java").readText()
        assertTrue("SimpleCraftingRecipeSerializer<MyRecipe>" in ser, ser)
        assertTrue("new SimpleCraftingRecipeSerializer<>(MyRecipe::new)" in ser, ser)
        assertFalse("SimpleRecipeSerializer" in ser, ser)
    }

    @Test fun `migrates Wave 4L universal 1_20_1 rendering, math, damage, particle, dataprovider, creativeTab, and item rules`() {
        val sdkDir = temp.resolve("sdk-w4l").createDirectories()
        val srcSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public Pose last() { return null; } public static class Pose { public com.mojang.math.Matrix4f pose() { return null; } } }",
            "com/mojang/math/Vector3f.java" to "package com.mojang.math; public class Vector3f { public static final Vector3f XN = null; public static final Vector3f YN = null; }",
            "com/mojang/math/Matrix4f.java" to "package com.mojang.math; public class Matrix4f { public static Matrix4f createScaleMatrix(float x, float y, float z) { return null; } public void multiply(float s) {} public void multiply(Matrix4f o) {} }",
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<E> { public static <E> NonNullList<E> create() { return null; } }",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component translatable(String k) { return null; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public enum BlockInteraction { NONE, BREAK, DESTROY } public Explosion(Level l, Object e, Object s, Object c, double x, double y, double z, float r, boolean f, BlockInteraction bi) {} }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; import net.minecraft.world.entity.LivingEntity; public class DamageSource { public static DamageSource explosion(LivingEntity e) { return null; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; import net.minecraft.core.NonNullList; public abstract class CreativeModeTab { public CreativeModeTab(String l) {} public abstract ItemStack makeIcon(); public void fillItemList(NonNullList<ItemStack> items) {} }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; import net.minecraft.world.entity.LivingEntity; public class Item { public CreativeModeTab getItemCategory() { return null; } public void onUsingTick(ItemStack s, LivingEntity e, int c) {} }",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static float cube(float v) { return v * v * v; } }",
            "net/minecraft/client/renderer/RenderStateShard.java" to "package net.minecraft.client.renderer; public class RenderStateShard { protected static final Object NEW_ENTITY_SHADER = null; }",
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; import com.mojang.blaze3d.vertex.PoseStack; public class ItemRenderer { public void render(Object s, Object t, boolean l, PoseStack ps, Object b, int li, int ov, Object m) {} }",
            "net/minecraft/client/resources/model/ModelResourceLocation.java" to "package net.minecraft.client.resources.model; public class ModelResourceLocation { public ModelResourceLocation(String s) {} }",
            "net/minecraft/client/particle/ParticleEngine.java" to "package net.minecraft.client.particle; public class ParticleEngine { public <T> void register(Object t, Object p) {} }",
            "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent {}",
            "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; import com.mojang.blaze3d.vertex.PoseStack; public class RenderGuiOverlayEvent { public PoseStack getPoseStack() { return null; } }",
            "net/minecraft/data/CachedOutput.java" to "package net.minecraft.data; public interface CachedOutput {}",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; import java.nio.file.Path; public class DataGenerator { public Path getOutputFolder() { return null; } }",
            "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; import java.io.IOException; public interface DataProvider { void run(CachedOutput c) throws IOException; static void saveStable(CachedOutput c, Object j, java.nio.file.Path p) throws IOException {} }",
        )
        val dstSources = linkedMapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public Pose last() { return null; } public static class Pose { public org.joml.Matrix4f pose() { return null; } } }",
            "com/mojang/math/Axis.java" to "package com.mojang.math; public interface Axis { Axis XN = null; Axis YN = null; }",
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f {}",
            "org/joml/Matrix4fc.java" to "package org.joml; public interface Matrix4fc {}",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f implements Matrix4fc { public Matrix4f scaling(float x, float y, float z) { return this; } public Matrix4f scale(float s) { return this; } public Matrix4f mul(Matrix4fc o) { return this; } }",
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<E> { public static <E> NonNullList<E> create() { return null; } }",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component translatable(String k) { return null; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion { public enum BlockInteraction { KEEP, DESTROY, DESTROY_WITH_DECAY } public Explosion(Level l, Object e, Object s, Object c, double x, double y, double z, float r, boolean f, BlockInteraction bi) {} }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public enum ExplosionInteraction { NONE, BLOCK, MOB, TNT } public Explosion explode(Object e, double x, double y, double z, float r, ExplosionInteraction ei) { return null; } }",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
            "net/minecraft/world/damagesource/DamageSources.java" to "package net.minecraft.world.damagesource; import net.minecraft.world.entity.Entity; public class DamageSources { public DamageSource explosion(Entity d, Entity c) { return null; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/CreativeModeTab.java" to "package net.minecraft.world.item; import net.minecraft.network.chat.Component; public class CreativeModeTab { public static Builder builder() { return null; } public static class Builder { public Builder title(Component c) { return this; } public Builder icon(java.util.function.Supplier<ItemStack> s) { return this; } public Builder displayItems(DisplayItemsGenerator g) { return this; } public CreativeModeTab build() { return null; } } public interface DisplayItemsGenerator { void accept(Object p, Output o); } public interface Output { void acceptAll(java.util.Collection<ItemStack> c); } }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.level.Level; public class Item { public void onUseTick(Level l, LivingEntity e, ItemStack s, int c) {} }",
            "net/minecraftforge/common/extensions/IForgeItem.java" to "package net.minecraftforge.common.extensions; public interface IForgeItem {}",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth {}",
            "net/minecraft/client/renderer/RenderStateShard.java" to "package net.minecraft.client.renderer; public class RenderStateShard { protected static final Object RENDERTYPE_ENTITY_TRANSLUCENT_SHADER = null; }",
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to "package net.minecraft.client.renderer.entity; import com.mojang.blaze3d.vertex.PoseStack; public class ItemRenderer { public void render(Object s, Object t, boolean l, PoseStack ps, Object b, int li, int ov, Object m) {} }",
            "net/minecraft/client/resources/model/ModelResourceLocation.java" to "package net.minecraft.client.resources.model; public class ModelResourceLocation { public ModelResourceLocation(String ns, String path, String v) {} }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; import com.mojang.blaze3d.vertex.PoseStack; public class GuiGraphics { public PoseStack pose() { return null; } }",
            "net/minecraft/client/particle/ParticleEngine.java" to "package net.minecraft.client.particle; public class ParticleEngine { public <T> void register(Object t, Object p) {} public <T> void register(Object t, String s) {} public <T> void register(Object t, Integer i) {} }",
            "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent { public <T> void registerSpecial(Object t, Object p) {} }",
            "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; import net.minecraft.client.gui.GuiGraphics; public class RenderGuiOverlayEvent { public GuiGraphics getGuiGraphics() { return null; } }",
            "net/minecraft/data/CachedOutput.java" to "package net.minecraft.data; public interface CachedOutput {}",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; import java.nio.file.Path; public class PackOutput { public Path getOutputFolder() { return null; } }",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public PackOutput getPackOutput() { return null; } }",
            "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; import java.util.concurrent.CompletableFuture; public interface DataProvider { CompletableFuture<?> run(CachedOutput c); static CompletableFuture<?> saveStable(CachedOutput c, Object j, java.nio.file.Path p) { return null; } }",
        )
        val srcJar = compileStubJar(sdkDir.resolve("src-1.19.2"), sdkDir.resolve("forge-1.19.2.jar"), srcSources)
        val dstJar = compileStubJar(sdkDir.resolve("dst-1.20.1"), sdkDir.resolve("forge-1.20.1.jar"), dstSources)
        val sdkLock = sdkDir.resolve("sdk.json")
        sdkLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val modDir = createProject(
            temp.resolve("w4l-mod"),
            mapOf(
                "com/example/w4l/MyAxis.java" to """
                    package com.example.w4l;
                    import com.mojang.math.Vector3f;
                    public enum MyAxis {
                        DIR(Vector3f.XN, Vector3f.YN);
                        Vector3f p;
                        Vector3f y;
                        MyAxis(Vector3f p, Vector3f y) { this.p = p; this.y = y; }
                        public Vector3f getP() { return this.p; }
                    }
                """.trimIndent(),
                "com/example/w4l/MyItem.java" to """
                    package com.example.w4l;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    public class MyItem extends Item {
                        @Override
                        public void onUsingTick(ItemStack s, LivingEntity e, int c) {}
                        public String folder() { return this.getItemCategory().getRecipeFolderName(); }
                    }
                """.trimIndent(),
                "com/example/w4l/MyTab.java" to """
                    package com.example.w4l;
                    import net.minecraft.core.NonNullList;
                    import net.minecraft.world.item.CreativeModeTab;
                    import net.minecraft.world.item.ItemStack;
                    public class MyTab {
                        public static final CreativeModeTab GROUP = new CreativeModeTab("test") {
                            @Override
                            public ItemStack makeIcon() { ItemStack s = new ItemStack(); return s; }
                            @Override
                            public void fillItemList(NonNullList<ItemStack> items) { super.fillItemList(items); items.toString(); }
                        };
                    }
                """.trimIndent(),
                "com/example/w4l/MyProvider.java" to """
                    package com.example.w4l;
                    import java.io.IOException;
                    import java.nio.file.Path;
                    import net.minecraft.data.CachedOutput;
                    import net.minecraft.data.DataGenerator;
                    import net.minecraft.data.DataProvider;
                    public class MyProvider implements DataProvider {
                        private final DataGenerator gen;
                        public MyProvider(DataGenerator g) { this.gen = g; }
                        @Override
                        public void run(CachedOutput c) {
                            Path p = this.gen.getOutputFolder().resolve("a.json");
                            try { DataProvider.saveStable(c, null, p); } catch (IOException e) { return; }
                        }
                    }
                """.trimIndent(),
                "com/example/w4l/MyClient.java" to """
                    package com.example.w4l;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.math.Matrix4f;
                    import net.minecraft.client.particle.ParticleEngine;
                    import net.minecraft.client.renderer.RenderStateShard;
                    import net.minecraft.client.renderer.entity.ItemRenderer;
                    import net.minecraft.client.resources.model.ModelResourceLocation;
                    import net.minecraft.util.Mth;
                    import net.minecraft.world.damagesource.DamageSource;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.level.Explosion;
                    import net.minecraft.world.level.Level;
                    import net.minecraftforge.client.event.RegisterParticleProvidersEvent;
                    import net.minecraftforge.client.event.RenderGuiOverlayEvent;
                    public class MyClient {
                        public void samples(Level l, LivingEntity le, ItemRenderer ir, ParticleEngine pe, RegisterParticleProvidersEvent ev, RenderGuiOverlayEvent rov, Matrix4f other) {
                            DamageSource ds = DamageSource.explosion(le);
                            Explosion.BlockInteraction mode = Explosion.BlockInteraction.NONE;
                            new Explosion(l, le, ds, null, 0, 0, 0, 1.0f, false, mode);
                            Object sh = RenderStateShard.NEW_ENTITY_SHADER;
                            ModelResourceLocation mrl = new ModelResourceLocation("minecraft:trident#inventory");
                            float c = Mth.cube(2.0f);
                            java.util.function.Function<Float, Float> cf = Mth::cube;
                            Matrix4f sc = Matrix4f.createScaleMatrix(-1, 1, 1);
                            sc.multiply(0.5f);
                            sc.multiply(other);
                            PoseStack ps = rov.getPoseStack();
                            ir.render(null, null, false, ps, null, 0, 0, null);
                            pe.register(null, (a, b, x, y, z, dx, dy, dz) -> null);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")

        val axis = modDir.resolve("src/main/java/com/example/w4l/MyAxis.java").readText()
        assertTrue("Axis p;" in axis, axis)
        assertTrue("MyAxis(Axis p, Axis y)" in axis, axis)
        assertTrue("public Axis getP()" in axis, axis)

        val item = modDir.resolve("src/main/java/com/example/w4l/MyItem.java").readText()
        assertTrue("public void onUseTick(Level level, LivingEntity e, ItemStack s, int c)" in item, item)
        assertTrue("return \"misc\";" in item, item)

        val tab = modDir.resolve("src/main/java/com/example/w4l/MyTab.java").readText()
        assertTrue("() -> {" in tab, tab)
        assertTrue(".displayItems(" in tab, tab)
        assertTrue("NonNullList<ItemStack> items = NonNullList.create();" in tab, tab)
        assertFalse("super.fillItemList" in tab, tab)

        val prov = modDir.resolve("src/main/java/com/example/w4l/MyProvider.java").readText()
        assertTrue("public CompletableFuture<?> run(CachedOutput c)" in prov, prov)
        assertTrue("this.gen.getPackOutput().getOutputFolder()" in prov, prov)
        assertTrue("catch (Exception e)" in prov, prov)
        assertTrue("return CompletableFuture.completedFuture(null);" in prov, prov)

        val cli = modDir.resolve("src/main/java/com/example/w4l/MyClient.java").readText()
        assertTrue("damageSources().explosion(null, le)" in cli, cli)
        assertTrue("Explosion.BlockInteraction.KEEP" in cli, cli)
        assertTrue("RenderStateShard.RENDERTYPE_ENTITY_TRANSLUCENT_SHADER" in cli, cli)
        assertTrue("new ModelResourceLocation(\"minecraft\", \"trident\", \"inventory\")" in cli, cli)
        assertTrue("Math.pow((2.0f), 3.0)" in cli, cli)
        assertTrue("_mpX -> ((float) Math.pow((_mpX), 3.0))" in cli, cli)
        assertTrue("new Matrix4f().scaling(-1, 1, 1)" in cli, cli)
        assertTrue("sc.scale(0.5f)" in cli, cli)
        assertTrue("sc.mul(other)" in cli, cli)
        assertTrue("ir.render(null, null, false, ps.pose(), null, 0, 0, null)" in cli, cli)
        assertTrue("ev.registerSpecial(" in cli, cli)
    }

    private fun runMigration(modDir: Path, sdkLock: Path) = run {
        val ctx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true,
        )
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
    }

    private fun createProject(modDir: Path, javaSources: Map<String, String>): Path {
        modDir.createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories { maven { url = 'https://maven.minecraftforge.net/' } }
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+' }
            }
            apply plugin: 'net.minecraftforge.gradle'
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent(),
        )
        val resDir = modDir.resolve("src/main/resources").createDirectories()
        resDir.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="contractmod"
            version="1.0.0"
            [[dependencies.contractmod]]
                modId="forge"
                mandatory=true
                versionRange="[43,)"
            [[dependencies.contractmod]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.19.2,1.20)"
            """.trimIndent(),
        )
        resDir.resolve("pack.mcmeta").writeText("""{"pack": {"description": "Contract test", "pack_format": 9, "forge:data_pack_format": 10}}""")
        for ((rel, body) in javaSources) {
            val file = modDir.resolve("src/main/java/$rel")
            file.parent.createDirectories()
            file.writeText(body)
        }
        return modDir
    }

    private fun buildSdkLock(
        dir: Path,
        includeTargets: Boolean,
        includeGuiAndAtlas: Boolean = false,
        includeModelEvents: Boolean = false,
        includeJoml: Boolean = false,
        includeBlockTags: Boolean = false,
        includeLivingTarget: Boolean = false,
        includeWave4A: Boolean = false,
        includeWave4B: Boolean = false,
        includeWave4C: Boolean = false,
        includeWave4D: Boolean = false,
        includeWave4E: Boolean = false,
    ): Path {
        dir.createDirectories()
        val srcSources = linkedMapOf(
            "net/minecraft/world/level/material/MaterialColor.java" to "package net.minecraft.world.level.material; public class MaterialColor { public static final MaterialColor STONE = new MaterialColor(); }",
            "net/minecraft/client/gui/components/Widget.java" to "package net.minecraft.client.gui.components; public interface Widget {}",
            "net/minecraftforge/client/extensions/IForgeTransformation.java" to "package net.minecraftforge.client.extensions; public interface IForgeTransformation {}",
            "net/minecraft/world/level/block/DoorBlock.java" to "package net.minecraft.world.level.block; public class DoorBlock { public DoorBlock(Object p) {} }",
            "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { public ArmorItem(Object m, Object s, Object p) {} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSame(ItemStack a, ItemStack b) { return false; } }",
            "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext { public static class Builder {} }",
        )
        if (includeGuiAndAtlas) {
            srcSources["com/mojang/blaze3d/vertex/PoseStack.java"] = "package com.mojang.blaze3d.vertex; public class PoseStack {}"
            srcSources["net/minecraft/client/renderer/texture/TextureAtlas.java"] =
                "package net.minecraft.client.renderer.texture; public class TextureAtlas { public static final Object LOCATION_BLOCKS = new Object(); }"
            srcSources["net/minecraft/client/gui/components/AbstractWidget.java"] =
                "package net.minecraft.client.gui.components; public abstract class AbstractWidget { public void render(com.mojang.blaze3d.vertex.PoseStack ps, int mx, int my, float pt){} public void renderButton(com.mojang.blaze3d.vertex.PoseStack ps, int mx, int my, float pt){} }"
        }
        if (includeModelEvents) {
            srcSources["net/minecraftforge/client/event/ModelEvent.java"] =
                "package net.minecraftforge.client.event; import java.util.Map; public class ModelEvent { public static class BakingCompleted { public Map<Object, Object> getModels() { return null; } public Object getModelManager() { return null; } } }"
        }
        if (includeWave4B) {
            srcSources["net/minecraft/client/gui/GuiComponent.java"] =
                "package net.minecraft.client.gui; public class GuiComponent { public static Object GUI_ICONS_LOCATION; public static void fill(Object ps, int a, int b, int c, int d, int e) {} }"
            if (includeGuiAndAtlas) {
                srcSources["net/minecraft/client/gui/components/Button.java"] =
                    "package net.minecraft.client.gui.components; public class Button extends AbstractWidget { public interface OnTooltip {} public static OnTooltip NO_TOOLTIP = null; public Button(int a,int b,int c,int d,Object e,Object f,OnTooltip g){} }"
            }
            srcSources["net/minecraft/client/gui/components/TooltipAccessor.java"] =
                "package net.minecraft.client.gui.components; public interface TooltipAccessor { java.util.List<?> getTooltip(); }"
            srcSources["net/minecraft/world/item/CreativeModeTab.java"] =
                "package net.minecraft.world.item; public class CreativeModeTab { public static CreativeModeTab[] TABS; public static CreativeModeTab TAB_INVENTORY; public int getId() { return 0; } public boolean isTopRow() { return true; } public int getColumn() { return 0; } }"
            srcSources["net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen.java"] =
                "package net.minecraft.client.gui.screens.inventory; public class CreativeModeInventoryScreen { public int getSelectedTab() { return 0; } }"
        }
        if (includeWave4C) {
            srcSources["net/minecraftforge/client/event/ScreenEvent.java"] =
                "package net.minecraftforge.client.event; public class ScreenEvent { public static class Render extends ScreenEvent { public static class Post extends Render { public Object getPoseStack() { return null; } } } }"
            srcSources["net/minecraftforge/client/event/ContainerScreenEvent.java"] =
                "package net.minecraftforge.client.event; public class ContainerScreenEvent { public static class Render extends ContainerScreenEvent { public static class Background extends Render { public Object getPoseStack() { return null; } } } }"
            srcSources["net/minecraft/client/gui/screens/Screen.java"] =
                "package net.minecraft.client.gui.screens; public class Screen { public static void fill(Object ps, int a, int b, int c, int d, int e) {} public static void blit(Object ps, int a, int b, int c, int d, float e, float f, int g, int h, int i, int j) {} }"
            srcSources["net/minecraft/client/gui/screens/inventory/InventoryScreen.java"] =
                "package net.minecraft.client.gui.screens.inventory; public class InventoryScreen { public static void renderEntityInInventory(int a,int b,int c,float d,float e,Object f){} }"
            srcSources["net/minecraft/client/gui/components/CycleButton.java"] =
                "package net.minecraft.client.gui.components; public class CycleButton { public static Builder onOffBuilder(boolean b) { return new Builder(); } public static class Builder { public Builder withTooltip(java.util.function.Function<Object, Object> f) { return this; } } }"
        }
        if (includeWave4E) {
            srcSources["net/minecraft/world/entity/Entity.java"] =
                "package net.minecraft.world.entity; public class Entity { public Object level; public boolean isOnGround() { return false; } }"
            srcSources["net/minecraft/world/entity/LivingEntity.java"] =
                "package net.minecraft.world.entity; public class LivingEntity extends Entity { public float animationSpeedOld; public float animationSpeed; }"
            srcSources["net/minecraft/client/renderer/entity/layers/RenderLayer.java"] =
                "package net.minecraft.client.renderer.entity.layers; public abstract class RenderLayer<T, M> { public abstract void render(com.mojang.blaze3d.vertex.PoseStack ps, Object buf, int light, T e, float a, float b, float c, float d, float ex, float f); }"
            srcSources["net/minecraft/world/entity/animal/horse/AbstractHorse.java"] =
                "package net.minecraft.world.entity.animal.horse; public class AbstractHorse extends net.minecraft.world.entity.LivingEntity { protected float generateRandomMaxHealth(java.util.Random r) { return 0; } }"
        }
        val srcJar = compileStubJar(
            dir.resolve("src-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            srcSources,
        )
        val dstSources = linkedMapOf(
            "net/minecraft/world/level/block/state/properties/BlockSetType.java" to "package net.minecraft.world.level.block.state.properties; public class BlockSetType { public static final BlockSetType OAK = new BlockSetType(); }",
            "net/minecraft/world/level/block/DoorBlock.java" to "package net.minecraft.world.level.block; public class DoorBlock { public DoorBlock(Object p, net.minecraft.world.level.block.state.properties.BlockSetType b) {} }",
            "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem { public enum Type { HELMET } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static boolean isSameItem(ItemStack a, ItemStack b) { return false; } }",
            "net/minecraft/world/level/storage/loot/LootParams.java" to "package net.minecraft.world.level.storage.loot; public class LootParams { public static class Builder {} }",
        )
        if (includeGuiAndAtlas) {
            dstSources["net/minecraft/client/gui/GuiGraphics.java"] = "package net.minecraft.client.gui; public class GuiGraphics {}"
            dstSources["net/minecraft/client/renderer/texture/TextureAtlas.java"] =
                "package net.minecraft.client.renderer.texture; public class TextureAtlas { public static final Object LOCATION_BLOCKS = new Object(); }"
            dstSources["net/minecraft/client/gui/components/AbstractWidget.java"] =
                "package net.minecraft.client.gui.components; public abstract class AbstractWidget { public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt){} protected abstract void renderWidget(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt); }"
        }
        if (includeModelEvents) {
            dstSources["net/minecraftforge/client/event/ModelEvent.java"] = if (includeTargets) {
                "package net.minecraftforge.client.event; import java.util.Map; public class ModelEvent { public static class BakingCompleted { public Map<Object, Object> getModels() { return null; } public Object getModelManager() { return null; } } public static class ModifyBakingResult { public Map<Object, Object> getModels() { return null; } } }"
            } else {
                "package net.minecraftforge.client.event; import java.util.Map; public class ModelEvent { public static class BakingCompleted { public Map<Object, Object> getModels() { return null; } public Object getModelManager() { return null; } } }"
            }
        }
        if (includeJoml) {
            dstSources["org/joml/Matrix4f.java"] = "package org.joml; public class Matrix4f {}"
            dstSources["org/joml/Matrix3f.java"] = "package org.joml; public class Matrix3f {}"
        }
        if (includeBlockTags) {
            dstSources["net/minecraft/tags/BlockTags.java"] =
                "package net.minecraft.tags; public class BlockTags { public static final Object LEAVES = new Object(); public static final Object PORTALS = new Object(); }"
        }
        if (includeLivingTarget) {
            dstSources["net/minecraftforge/event/entity/living/LivingChangeTargetEvent.java"] =
                "package net.minecraftforge.event.entity.living; public class LivingChangeTargetEvent { public Object getNewTarget() { return null; } public void setNewTarget(Object o) {} }"
        }
        if (includeWave4A) {
            dstSources["net/minecraft/world/entity/LivingEntity.java"] =
                "package net.minecraft.world.entity; public class LivingEntity { public Object walkAnimation; }"
            dstSources["net/minecraft/world/entity/item/ItemEntity.java"] =
                "package net.minecraft.world.entity.item; public class ItemEntity { public Object getOwner() { return null; } }"
            dstSources["net/minecraftforge/common/ForgeMod.java"] =
                "package net.minecraftforge.common; public class ForgeMod { public static Object BLOCK_REACH; }"
            dstSources["net/minecraft/commands/CommandSourceStack.java"] =
                "package net.minecraft.commands; public class CommandSourceStack { public void sendSuccess(java.util.function.Supplier<?> s, boolean b) {} }"
            dstSources["com/mojang/serialization/DataResult.java"] =
                "package com.mojang.serialization; public class DataResult { public static Object error(java.util.function.Supplier<String> s) { return null; } }"
            dstSources["net/minecraft/network/FriendlyByteBuf.java"] =
                "package net.minecraft.network; public class FriendlyByteBuf { public Object readWithCodec(Object o, Object c) { return null; } public void writeWithCodec(Object o, Object c, Object v) {} }"
            dstSources["net/minecraft/world/item/crafting/ShapelessRecipe.java"] =
                "package net.minecraft.world.item.crafting; public class ShapelessRecipe { public ShapelessRecipe(Object a, Object b, Object c, Object d, Object e) {} }"
            dstSources["net/minecraft/client/gui/components/Button.java"] =
                "package net.minecraft.client.gui.components; public class Button { public static Object DEFAULT_NARRATION; public Button(int a,int b,int c,int d,Object e,Object f,Object g){} }"
            dstSources["org/joml/Vector3f.java"] =
                "package org.joml; public class Vector3f { public float x; public float y; public float z; }"
            dstSources["org/joml/Quaternionf.java"] =
                "package org.joml; public class Quaternionf { public Quaternionf conjugate() { return this; } }"
            dstSources["net/minecraft/core/registries/Registries.java"] =
                "package net.minecraft.core.registries; public class Registries { public static Object STRUCTURE; }"
            dstSources["net/minecraft/core/registries/BuiltInRegistries.java"] =
                "package net.minecraft.core.registries; public class BuiltInRegistries {}"
            dstSources["net/minecraft/world/level/Level.java"] =
                "package net.minecraft.world.level; public class Level {}"
            dstSources["net/minecraft/server/level/ServerLevel.java"] =
                "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}"
        }
        if (includeWave4B) {
            dstSources["net/minecraft/client/gui/components/AbstractSelectionList.java"] =
                "package net.minecraft.client.gui.components; public class AbstractSelectionList { protected static abstract class Entry {} }"
            dstSources["net/minecraft/client/gui/Gui.java"] =
                "package net.minecraft.client.gui; public class Gui { protected static Object GUI_ICONS_LOCATION; }"
            dstSources["net/minecraft/client/gui/Font.java"] =
                "package net.minecraft.client.gui; public class Font {}"
            dstSources["net/minecraft/client/gui/GuiGraphics.java"] =
                "package net.minecraft.client.gui; public class GuiGraphics { public GuiGraphics(Object mc, Object buf) {} public void flush() {} public void fill(int a,int b,int c,int d,int e) {} public void renderComponentTooltip(Font f, java.util.List<?> l, int x, int y) {} }"
            dstSources["net/minecraft/world/item/CreativeModeTab.java"] =
                "package net.minecraft.world.item; public class CreativeModeTab { public enum Row { TOP, BOTTOM } public enum Type { CATEGORY, INVENTORY } public Row row() { return Row.TOP; } public int column() { return 0; } public Type getType() { return Type.CATEGORY; } }"
            dstSources["net/minecraft/world/item/CreativeModeTabs.java"] =
                "package net.minecraft.world.item; public class CreativeModeTabs { public static java.util.List<CreativeModeTab> allTabs() { return java.util.Collections.emptyList(); } }"
            dstSources["net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen.java"] =
                "package net.minecraft.client.gui.screens.inventory; public class CreativeModeInventoryScreen { private static net.minecraft.world.item.CreativeModeTab selectedTab; private java.util.List<?> pages; }"
        }
        if (includeWave4C) {
            dstSources["net/minecraft/client/gui/components/AbstractWidget.java"] =
                "package net.minecraft.client.gui.components; public abstract class AbstractWidget { public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt){} protected abstract void renderWidget(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt); public void setFocused(boolean f){} }"
            dstSources["net/minecraft/client/gui/components/Tooltip.java"] =
                "package net.minecraft.client.gui.components; public class Tooltip { public static Tooltip create(Object c) { return new Tooltip(); } }"
            dstSources["net/minecraft/client/gui/screens/inventory/InventoryScreen.java"] =
                "package net.minecraft.client.gui.screens.inventory; public class InventoryScreen { public static void renderEntityInInventoryFollowsMouse(net.minecraft.client.gui.GuiGraphics g,int a,int b,int c,float d,float e,Object f){} }"
        }
        if (includeWave4D) {
            dstSources["net/minecraftforge/event/entity/living/MobSpawnEvent.java"] =
                "package net.minecraftforge.event.entity.living; public class MobSpawnEvent { public static class PositionCheck extends MobSpawnEvent { public Object getSpawnType() { return null; } } public static class FinalizeSpawn extends MobSpawnEvent { public Object getSpawnType() { return null; } public void setSpawnCancelled(boolean b) {} } }"
            dstSources["net/minecraft/world/item/Equipable.java"] =
                "package net.minecraft.world.item; public interface Equipable { Object getEquipmentSlot(); }"
        }
        if (includeWave4E) {
            dstSources["net/minecraft/core/Holder.java"] =
                "package net.minecraft.core; public interface Holder<T> { public static class Reference<T> implements Holder<T> { public T value() { return null; } } }"
            dstSources["net/minecraft/sounds/SoundEvents.java"] =
                "package net.minecraft.sounds; public class SoundEvents { public static net.minecraft.core.Holder.Reference<Object> NOTE_BLOCK_CHIME; }"
            dstSources["net/minecraft/world/level/Level.java"] =
                "package net.minecraft.world.level; public class Level { public enum ExplosionInteraction { NONE, BLOCK, MOB, TNT } }"
            dstSources["net/minecraft/client/gui/Font.java"] =
                "package net.minecraft.client.gui; public class Font { public enum DisplayMode { NORMAL, SEE_THROUGH } }"
            dstSources["net/minecraft/world/entity/animal/horse/Variant.java"] =
                "package net.minecraft.world.entity.animal.horse; public enum Variant { DARK_BROWN }"
            dstSources["net/minecraft/world/level/pathfinder/BlockPathTypes.java"] =
                "package net.minecraft.world.level.pathfinder; public enum BlockPathTypes { DAMAGE_OTHER, DANGER_OTHER }"
            dstSources["net/minecraft/world/entity/WalkAnimationState.java"] =
                "package net.minecraft.world.entity; public class WalkAnimationState { public float speed(float pt) { return 0; } }"
            dstSources["net/minecraft/world/entity/Entity.java"] =
                "package net.minecraft.world.entity; public class Entity { public boolean onGround() { return false; } }"
            dstSources["net/minecraft/world/entity/animal/horse/AbstractHorse.java"] =
                "package net.minecraft.world.entity.animal.horse; public class AbstractHorse { protected static float generateMaxHealth(java.util.function.IntUnaryOperator op) { return 0; } }"
            dstSources["net/minecraft/world/damagesource/DamageSource.java"] =
                "package net.minecraft.world.damagesource; public class DamageSource {}"
        }
        if (includeTargets) {
            dstSources["net/minecraft/world/level/material/MapColor.java"] =
                "package net.minecraft.world.level.material; public class MapColor { public static final MapColor STONE = new MapColor(); }"
            dstSources["net/minecraft/client/gui/components/Renderable.java"] =
                "package net.minecraft.client.gui.components; public interface Renderable {}"
            dstSources["net/minecraftforge/common/extensions/IForgeTransformation.java"] =
                "package net.minecraftforge.common.extensions; public interface IForgeTransformation {}"
        }
        val dstJar = compileStubJar(dir.resolve("dst-1.20.1"), dir.resolve("forge-1.20.1.jar"), dstSources)
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        return lock
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val units = fm.getJavaFileObjectsFromPaths(javaFiles)
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, units).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")

        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    val entryName = classesDir.relativize(cls).toString().replace('\\', '/')
                    jar.putNextEntry(JarEntry(entryName))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            .joinToString("") { "%02x".format(it) }
}
