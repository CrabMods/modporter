package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192WorldCallDiagnosticsTest {
    @TempDir lateinit var root: Path
    private val solid = "forge1192-block-state-solidity"
    private val light = "forge1192-chunk-light-sources"
    private val replace = "forge1192-block-state-replacement"
    private val block = "net.minecraft.world.level.block.state.BlockState"
    private val chunk = "net.minecraft.world.level.chunk.LevelChunk"
    private val sample = """
        package example;
        import net.minecraft.world.level.chunk.LevelChunk;
        public final class Query {
            static boolean check(net.minecraft.world.level.block.state.BlockState source, LevelChunk target) {
                net.minecraft.world.level.block.state.BlockState floor = source;
                LevelChunk section = target;
                section.initializeLightSources();
                return floor.isSolid();
            }
        }
    """.trimIndent()

    private fun check(source: String, vararg expected: Pair<Int, String>) {
        val file = root.resolve("src/main/java/example/Query.java")
        file.parent.createDirectories()
        file.writeText(source)
        val pass = Forge1192WorldCallDiagnostics
        val preview = pass.analyze(root)
        assertEquals(source, file.readText())
        val applied = pass.apply(root)
        assertEquals(source, file.readText())
        assertTrue(preview.changes.isEmpty() && applied.changes.isEmpty())
        assertEquals(preview.refusals, applied.refusals)
        assertEquals(expected.toList(), applied.refusals.map { it.line to it.ruleId })
        applied.refusals.forEach {
            assertEquals(file, it.file)
            assertTrue(it.ruleId in pass.registeredRuleIds)
            if (it.ruleId == features) {
                assertTrue("ServerLevel.enabledFeatures() is unavailable" in it.reason)
                assertTrue("no feature flags inferred" in it.reason)
            } else if (it.ruleId == sequences) {
                assertTrue("ServerLevel.getRandomSequences() is unavailable" in it.reason)
                assertTrue("getRandom() returns a RandomSource" in it.reason)
            } else if (it.ruleId == teleport) {
                assertTrue("ServerPlayer.teleportTo has no seven-argument overload" in it.reason)
                assertTrue("six-argument ServerLevel overload" in it.reason)
            } else if (it.ruleId == originRead) {
                assertTrue("EnderDragon.getFightOrigin() is unavailable" in it.reason)
                assertTrue("fixed position" in it.reason)
            } else if (it.ruleId == originWrite) {
                assertTrue("EnderDragon.setFightOrigin(BlockPos) is unavailable" in it.reason)
                assertTrue("discard the origin update" in it.reason)
            } else if (it.ruleId == fightWrite) {
                assertTrue("ServerLevel.setDragonFight(EndDragonFight) is unavailable" in it.reason)
                assertTrue("does not install" in it.reason)
            } else if (it.ruleId == arenaCheck) {
                assertTrue("EndDragonFight.skipArenaLoadedCheck() is unavailable" in it.reason)
                assertTrue("arena loading behavior" in it.reason)
            } else if (it.ruleId == buttonFactory) {
                assertTrue("Button.builder(Component, Button.OnPress) is unavailable" in it.reason)
                assertTrue("No constructor inferred." in it.reason)
            } else if (it.ruleId == imageRule) {
                assertTrue("does not override" in it.reason)
                assertTrue("six-argument default draws nothing" in it.reason)
                assertTrue("no replacement inferred" in it.reason)
            } else if (it.ruleId == modelResult) {
                assertTrue("ModelEvent.ModifyBakingResult is unavailable" in it.reason)
                assertTrue("BakingCompleted fires at a different point" in it.reason)
                assertTrue("No event substituted." in it.reason)
            } else if (it.ruleId == decorator) {
                assertTrue("IItemDecorator.render(Font, ItemStack, int, int, float)" in it.reason)
                assertTrue("GuiGraphics overload does not implement it" in it.reason)
            } else if (it.ruleId == packet) {
                assertTrue("Entity.getAddEntityPacket() is abstract" in it.reason)
                assertTrue("explicit spawn packet" in it.reason)
            } else if (it.ruleId == replace) {
                assertTrue("BlockState.canBeReplaced() is unavailable" in it.reason)
                assertTrue("BlockPlaceContext and Fluid" in it.reason)
                assertTrue("No argument inferred." in it.reason)
            } else {
                assertTrue(it.reason.contains(if (it.ruleId == solid) "BlockState.isSolid()" else "LevelChunk.initializeLightSources()"))
                assertTrue(it.reason.contains("unavailable"))
            }
        }
    }

    @Test fun recordsBothMissingTargetMembersWithoutRewriting() = check(sample, 7 to light, 8 to solid)

    private val placement = """
        package example;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.item.context.BlockPlaceContext;
        public final class Query {
            static boolean check(BlockState source, BlockPlaceContext context) {
                BlockState floor = source;
                return floor.canBeReplaced();
            }
        }
    """.trimIndent()

    @Test fun reportsMissingNoArgumentReplacementQuery() = check(placement, 7 to replace)

    @Test fun distinguishesReplacementFromSolidityAndLightInACondition() {
        val guarded = sample.replace("return floor.isSolid();",
            "if (!floor.canBeReplaced() || floor.isSolid()) return false;\n        return true;")
        check(guarded, 7 to light, 8 to replace, 8 to solid)
    }

    @Test fun neverGuessesAReplacementArgument() {
        val explicit = placement.replace("canBeReplaced()", "canBeReplaced(context)")
        check(explicit)
        check(explicit.replace("net.minecraft.world.item.context.BlockPlaceContext",
            "net.minecraft.world.level.material.Fluid").replace("BlockPlaceContext context", "Fluid context"))
    }

    @Test fun requiresTheSameClosedBlockStateBindingForReplacement() {
        check(placement.replace(block, "other.BlockState"))
        check(placement.replace("import $block;", ""))
        check(placement.replace("boolean check", "<BlockState> boolean check"))
        check(placement.replace("floor.canBeReplaced()", "source.canBeReplaced()"))
        check(placement.replace("BlockState floor", "var floor"))
    }

    @Test fun supportsTheOtherExplicitSpellingsAndPreservesConditions() {
        val source = sample.replace("import $chunk;", "import $block;")
            .replace("$block floor", "BlockState floor")
            .replace("LevelChunk ", "$chunk ")
            .replace("return floor.isSolid();", "if (!(floor.isSolid() || source == null)) return false;\n        return true;")
        check(source, 7 to light, 8 to solid)
    }

    @Test fun reportsEachReceiverInTheSameExpression() {
        check(sample.replace("return floor.isSolid();", "$block upper = source;\n        return !floor.isSolid() && !upper.isSolid();"),
            7 to light, 9 to solid, 9 to solid)
    }

    @Test fun rejectsUnresolvedAndProjectOwnedNames() {
        check(sample.replace("import $chunk;", "import other.LevelChunk;").replace(block, "other.BlockState"))
        check(sample.replace("import $chunk;", "class LevelChunk {} class BlockState {}").replace(block, "BlockState"))
        check(sample.replace("import $chunk;", "import net.minecraft.world.level.chunk.*;"))
        check(sample.replace("final class Query", "final class Query extends Other"))
        check(sample.replace("final class Query", "final class Query implements Marker"))
        check(sample.replace("boolean check", "<LevelChunk> boolean check"))
    }

    @Test fun rejectsChainedArgumentsAndInferredTypes() {
        check(sample.replace("floor.isSolid()", "floor.isSolid(1)").replace("section.initializeLightSources()", "section.initializeLightSources(1)"))
        check(sample.replace("floor.isSolid()", "view().isSolid()").replace("section.initializeLightSources()", "holder.section.initializeLightSources()"))
        check(sample.replace("$block floor", "var floor").replace("LevelChunk section", "var section"))
        check(sample.replace("floor.isSolid()", "floor.isSolidRender()")
            .replace("section.initializeLightSources()", "section.setLightCorrect(true)"))
    }

    @Test fun doesNotCrossMethodOrNestedScopes() {
        check(sample.replace("section.initializeLightSources();", "Runnable r = () -> section.initializeLightSources();")
            .replace("return floor.isSolid();", "class Later { boolean sample() { return floor.isSolid(); } } return false;"))
        check(sample.replace("section.initializeLightSources();", "if (target != null) { section.initializeLightSources(); }")
            .replace("return floor.isSolid();", "{ return floor.isSolid(); }"))
        check(sample.replace("section.initializeLightSources();", "target.initializeLightSources();")
            .replace("return floor.isSolid();", "return source.isSolid();"))
    }

    @Test fun requiresAnEarlierUnambiguousDeclarationEvenForAnUnresolvedFile() {
        check(sample.replace("$block floor = source;", "")
            .replace("LevelChunk section = target;", "")
            .replace("return floor.isSolid();", "if (floor.isSolid()) return false;\n        $block floor = source; LevelChunk section = target; return true;"))
        check(sample.replace("$block floor = source;", "$block floor;")
            .replace("LevelChunk section = target;", "LevelChunk section, second;"))
        check(sample.replace("LevelChunk section = target;", "LevelChunk section = target; if (o instanceof String floor) return false;"),
            7 to light)
    }

    @Test fun checksTheOtherSourceSetsBeforeAttributingAnSdkType() {
        val peer = root.resolve("src/test/java/unrelated/Peer.java")
        peer.parent.createDirectories()
        val duplicate = "package net.minecraft.world.level.chunk; class LevelChunk {}"
        peer.writeText(duplicate)
        check(sample)
        assertEquals(duplicate, peer.readText())
        peer.writeText("package example; class net {}")
        check(sample)
        peer.writeText("package example; class Peer {}")
        check(sample, 7 to light, 8 to solid)
    }

    private val imageRule = "forge1192-tooltip-image"
    private val component = "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"
    private val panel = "net.minecraft.client.gui.GuiGraphics"
    private val textFont = "net.minecraft.client.gui.Font"
    private val drawing = "public void renderImage(Font f, int x, int y, GuiGraphics g) { g.pose(); }"
    private val picture = """
        package example;
        import $component;
        import $textFont;
        import $panel;
        public final class Query implements ClientTooltipComponent {
            public int getHeight() { return 8; }
            public int getWidth(Font f) { return 9; }
            @Override $drawing
        }
    """.trimIndent()

    private fun wrapImage(source: String) = picture.substringBefore("public final class") +
        "public class Query {\nprivate static final class Image" +
        source.substringAfter("public final class Query") + "\n}"

    @Test fun fourParameterImageCannotOverrideTheEarlierDefault() = check(picture, 8 to imageRule)

    @Test fun imageDispatchDoesNotDependOnOverrideAnnotation() =
        check(picture.replace("@Override ", ""), 8 to imageRule)

    @Test fun reportTheMethodNameInsteadOfTheDrawingOrAnnotation() =
        check(picture.replace("void renderImage", "void /* draw */\n        renderImage"), 9 to imageRule)

    @Test fun tooltipMayBelongToAPrivateMember() = check(wrapImage(picture), 9 to imageRule)

    @Test fun unrelatedOverloadDoesNotConcealTheCallback() = check(
        picture.replace("@Override ", "public void renderImage(Object value) {}\n    @Override "), 9 to imageRule,
    )

    @Test fun qualifiedImageTypesNeedNoImports() {
        val host = picture.substringAfter("public final class ")
        check("package example;\npublic final class " + host.replace("ClientTooltipComponent", component)
            .replace("Font", textFont).replace("GuiGraphics", panel), 5 to imageRule)
    }

    @Test fun preserveBothNestedTooltipDrawings() {
        val wrapped = wrapImage(picture)
        val peer = wrapped.substringAfter("public class Query {\n").substringBeforeLast("\n}")
        check(wrapped.dropLast(1) + peer.replace("class Image ", "class Other ") + "\n}", 9 to imageRule, 14 to imageRule)
    }

    @Test fun currentSixArgumentSlotIsNotTheMissingCallback() = check(
        picture.replace("import $panel;", "").replace(drawing, "public void renderImage(Font f, int x, int y, " +
            "com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.entity.ItemRenderer r, int z) {}"),
    )

    @Test fun ignoreWrongImageDescriptor() {
        check(picture.replace("int x", "long x"))
        check(picture.replace("int y, ", ""))
        check(picture.replace("GuiGraphics g", "GuiGraphics[] g"))
        check(picture.replace("GuiGraphics g", "GuiGraphics... g"))
        check(picture.replace("public void renderImage", "public static void renderImage"))
        check(picture.replace("public void renderImage", "public int renderImage"))
    }

    @Test fun unrelatedImageContractIsNotAnSdkOverride() {
        check(picture.replace(component, "project.ClientTooltipComponent"))
        check(picture.replace(textFont, "project.Font"))
        check(picture.replace(panel, "project.GuiGraphics"))
        check(picture.replace(" implements ClientTooltipComponent", ""))
    }

    @Test fun parameterTypeCanBeShadowedByAMember() =
        check(picture.replace("@Override ", "static class GuiGraphics {}\n    "))

    @Test fun typeVariablesCanMaskImageParameters() {
        check(picture.replace("class Query ", "class Query<Font> "))
        check(picture.replace("public void renderImage", "public <GuiGraphics> void renderImage"))
    }

    @Test fun inheritedNamesMustNotBeAssumedToBeNative() {
        check(picture.replace("implements ", "extends Parent implements "))
        check(picture.replace("implements ", "implements Extra, "))
        check(wrapImage(picture).replace("class Query {", "class Query extends Base {"))
    }

    @Test fun aLocalTooltipMayInheritDifferentNames() {
        val wrapped = wrapImage(picture)
        check(wrapped.replace("private static final class", "void draw() { final class") + "}")
    }

    @Test fun importByDemandDoesNotProveAnImageParameter() =
        check(picture.replace("import $panel;", "import net.minecraft.client.gui.*;"))

    @Test fun declaredSdkInterfacesOverrideImportEvidence() {
        val peer = root.resolve("src/generated/java/probe/Peer.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraft.client.gui.screens.inventory.tooltip; interface ClientTooltipComponent {}")
        check(picture)
        peer.writeText("package net.minecraft.client.gui; class GuiGraphics {}")
        check(picture)
        peer.writeText("package another; class GuiGraphics {}")
        check(picture, 8 to imageRule)
    }

    @Test fun supportBuildIsAWitnessNotADrawingSource() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        peer.writeText(picture.replace("class Query", "class Peer"))
        check(sample, 7 to light, 8 to solid)
        check(picture, 8 to imageRule)
        peer.writeText("package net.minecraft.client.gui; class Font {}")
        check(picture)
    }

    @Test fun textAboutAnImageIsNotAnOverride() =
        check(picture.replace("@Override $drawing", "// $drawing"))

    private val modelResult = "forge1192-modify-baking-result"
    private val eventPackage = "net.minecraftforge.client.event"
    private val eventOwner = "$eventPackage.ModelEvent"
    private val eventImport = "import $eventOwner;"
    private val phase = "ModelEvent.ModifyBakingResult"
    private val eventMember = "import $eventOwner.ModifyBakingResult;"

    private fun listener(
        imports: String = eventImport, type: String = phase, extra: String = "", body: String = "",
    ) = "package example;\n$imports\npublic final class Query {\n$extra\n" +
        "    public static void onBake($type event) { $body }\n}"

    @Test fun changingModelsIsNotACompletedBake() =
        check(listener(body = "event.getModels().replaceAll((key, value) -> value);"), 5 to modelResult)

    @Test fun aParameterAloneNeedsTheMissingNativeType() = check(listener(), 5 to modelResult)

    @Test fun qualifiedMemberNeedsNoOuterImport() =
        check(listener("", "$eventPackage.$phase"), 5 to modelResult)

    @Test fun reportDirectMemberAtItsImportOnce() =
        check(listener(eventMember, "ModifyBakingResult"), 2 to modelResult)

    @Test fun aSingleImportedTypeEvenWhenUnusedMustResolve() =
        check(listener(eventMember, "Object"), 2 to modelResult)

    @Test fun staticNestedTypeImportIsStillARealDependency() =
        check(listener(eventMember.replace("import ", "import static "), "ModifyBakingResult"), 2 to modelResult)

    @Test fun doNotConfuseShadowedUseWithMissingImport() =
        check(listener(eventMember, "ModifyBakingResult", "static class ModifyBakingResult {}"), 2 to modelResult)

    @Test fun nestedMemberMayBeSeparatedByTrivia() =
        check(listener(type = "ModelEvent /* type */ .\n        ModifyBakingResult"), 6 to modelResult)

    @Test fun resolveSoleOuterOnDemandImport() =
        check(listener("import $eventPackage.*;"), 5 to modelResult)

    @Test fun resolveSoleMemberOnDemandImport() =
        check(listener("import $eventOwner.*;", "ModifyBakingResult"), 5 to modelResult)

    @Test fun resolveSoleStaticOnDemandImport() =
        check(listener("import static $eventOwner.*;", "ModifyBakingResult"), 5 to modelResult)

    @Test fun genericTypeAndLiteralCountOncePerCompilationUnit() =
        check(listener(extra = "java.util.List<$phase> queue;", body = "Class<?> kind = $phase.class;"), 4 to modelResult)

    @Test fun directCreationAlsoNeedsTheNativeType() =
        check(listener(type = "Object", body = "new $phase(null, null);"), 5 to modelResult)

    @Test fun aDifferentMemberNameDoesNotMaskTheOuterType() =
        check(listener(extra = "static class ModifyBakingResult {}"), 5 to modelResult)

    @Test fun eventBusAnnotationIsNotPartOfTypeIdentity() =
        check(listener().replace("public static", "@net.minecraftforge.eventbus.api.SubscribeEvent public static"), 5 to modelResult)

    @Test fun existingModelEventsDoNotNeedThisRefusal() {
        check(listener(type = "ModelEvent.BakingCompleted", body = "event.getModels();"))
        check(listener(type = "ModelEvent.RegisterAdditional"))
    }

    @Test fun commentsStringsAndSimilarNamesAreNotNativeBindings() =
        check(listener(type = "Object", extra = "String text = \"$phase\"; // $phase"))

    @Test fun preserveOtherOuterImports() = check(listener("import example.other.ModelEvent;"))

    @Test fun preserveOtherMemberImports() =
        check(listener("import example.other.ModelEvent.ModifyBakingResult;", "ModifyBakingResult"))

    @Test fun preserveMemberOuterTypes() =
        check(listener(extra = "static class ModelEvent { static class ModifyBakingResult {} }"))

    @Test fun unresolvedInheritanceDoesNotProveAType() =
        check(listener().replace("class Query", "class Query extends Foreign"))

    @Test fun aMethodTypeVariableCanHideAnImportedOwner() =
        check(listener().replace("static void", "static <ModelEvent> void"))

    @Test fun aNestedInheritedNameIsNotProvedByTheOuterImport() =
        check(listener(type = "Object", extra = "static class Inner extends Base { $phase field; }"))

    @Test fun anAnonymousBodyCanInheritTheSameName() =
        check(listener(type = "Object", body = "Object obj = new Base() { $phase field; };"))

    @Test fun doNotResolveAnAmbiguousTypeOnDemand() =
        check(listener("import $eventPackage.*;\nimport external.*;"))

    @Test fun anExplicitForeignTypeBeatsTheNativeWildcard() =
        check(listener("import $eventPackage.*;\nimport custom.ModelEvent;"))

    private fun modelPeer(path: String, source: String) {
        val peer = root.resolve(path)
        peer.parent.createDirectories()
        peer.writeText(source)
        check(listener())
        assertEquals(source, peer.readText())
    }

    @Test fun actualNativeOwnerShadowsRegardlessOfTheFilename() =
        modelPeer("src/main/java/other/Hiding.java", "package $eventPackage; class ModelEvent {}")

    @Test fun nestedOwnerWithTheBinaryNameIsNotTrusted() =
        modelPeer("src/test/java/other/Alt.java", "package $eventPackage; class ModelEvent\$ModifyBakingResult {}")

    @Test fun anyNativePrefixCanBeOwnedByTheProject() =
        modelPeer("src/generated/java/other/Hiding.java", "package net.minecraftforge; class client {}")

    @Test fun siblingCanDisproveButCannotSupplyAnEventDependency() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        peer.writeText(listener().replace("Query", "Peer"))
        check(listener(type = "Object"))
        check(listener(), 5 to modelResult)
        peer.writeText("package $eventPackage; class ModelEvent {}")
        check(listener())
    }

    @Test fun samePackageTypeWinsOverAStar() {
        val peer = root.resolve("src/main/java/example/Peer.java")
        peer.parent.createDirectories()
        peer.writeText("package example; class ModelEvent { static class ModifyBakingResult {} }")
        check(listener("import $eventPackage.*;"))
        check(listener(), 5 to modelResult)
        peer.writeText("package example; class ModifyBakingResult {}")
        check(listener("import $eventOwner.*;", "ModifyBakingResult"))
    }

    private fun nestedUnit(): Path {
        val unit = root.resolve("src/support/unit")
        val peer = unit.resolve("src/main/java/example/Peer.java")
        peer.parent.createDirectories()
        unit.resolve("settings.gradle").writeText("rootProject.name = 'support'")
        unit.resolve("build.gradle").writeText("// source witness")
        peer.writeText(sample.replace("class Query", "class Peer"))
        return unit
    }

    @Test fun nestedCallsAreWitnessesButOnlyMainCallsAreReported() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val before = peer.readText()
        check(sample, 7 to light, 8 to solid)
        assertEquals(before, peer.readText())
    }

    @Test fun nestedDeclarationsCanInvalidateNativeAttribution() {
        val peer = nestedUnit().resolve("src/test/java/unrelated/Peer.java")
        peer.parent.createDirectories()
        val duplicate = "package net.minecraft.world.level.chunk; class LevelChunk {}"
        peer.writeText(duplicate)
        check(sample)
        assertEquals(duplicate, peer.readText())
        peer.writeText("package example; class net {}")
        check(sample)
        peer.writeText("package nearby; class LevelChunk {}")
        check(sample, 7 to light, 8 to solid)
    }

    @Test fun overlappingNestedGraphsDoNotJustifyAnOwner() {
        val child = nestedUnit().resolve("src/support")
        child.resolve("src/main/java").createDirectories()
        child.resolve("src/main/java/Stub.java").writeText("class Stub {}")
        child.resolve("settings.gradle").writeText("rootProject.name = 'overlap'")
        child.resolve("build.gradle").writeText("// nested project")
        check(sample)
    }

    @Test fun otherNestedLanguagesPreventAttribution() {
        val unit = nestedUnit()
        unit.resolve("src/main/java/example/Foreign.kt").writeText("package example")
        check(sample)
    }

    private val fightWrite = "forge1192-server-level-fight-write"
    private val arenaCheck = "forge1192-dragon-fight-arena-check"
    private val arena = """
        package example;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.dimension.end.EndDragonFight;
        public final class Query {
            static void attach(ServerLevel source, EndDragonFight selected) {
                ServerLevel level = source;
                EndDragonFight fight = selected;
                level.setDragonFight(fight);
                fight.skipArenaLoadedCheck();
            }
        }
    """.trimIndent()

    @Test fun reportsBothFightMutationsInOrderWithoutRewriting() {
        check(arena, 8 to fightWrite, 9 to arenaCheck)
        check(arena.replace("fight.skipArenaLoadedCheck();", ""), 8 to fightWrite)
        check(arena.replace("level.setDragonFight(fight);", ""), 9 to arenaCheck)
        check(arena.replace("level.setDragonFight(fight);", "level.getDragonFight();")
            .replace("fight.skipArenaLoadedCheck();", ""))
    }

    @Test fun fightBindingsMustBeOwnedAndExplicitlyImported() {
        check(arena.replace("net.minecraft.server.level.", "project."), 9 to arenaCheck)
        check(arena.replace("net.minecraft.world.level.dimension.end.", "project."))
        check(arena.replace("import net.minecraft.server.level.ServerLevel;", "import net.minecraft.server.level.*;"))
        check(arena.replace("EndDragonFight fight", "net.minecraft.world.level.dimension.end.EndDragonFight fight"))
        check(arena.replace("class Query", "class Query<EndDragonFight>"))
        check(arena.replace("class Query", "class Query extends Base"))
    }

    @Test fun unrelatedOverloadsAndComputedFightArgumentsAreNotSignatures() {
        check(arena.replace("setDragonFight(fight)", "setDragonFight(fight, true)")
            .replace("skipArenaLoadedCheck()", "skipArenaLoadedCheck(false)"))
        check(arena.replace("setDragonFight(fight)", "setDragonFight(select(fight))"), 9 to arenaCheck)
        check(arena.replace("level.setDragonFight(fight)", "source.setDragonFight(selected)")
            .replace("fight.skipArenaLoadedCheck()", "selected.skipArenaLoadedCheck()"))
        check(arena.replace("EndDragonFight fight", "var fight"))
    }

    @Test fun noAttributionAcrossOpenBindingsOrNestedStatements() {
        check(arena.replace(" = selected;", ";"))
        check(arena.replace("level.setDragonFight(fight);", "if (ready) level.setDragonFight(fight);")
            .replace("fight.skipArenaLoadedCheck();", "Runnable task = () -> fight.skipArenaLoadedCheck();"))
        check(arena.replace("class Query {", "class Query { static class EndDragonFight {}"))
        check(arena.replace("fight.skipArenaLoadedCheck();", "Object fight = null;"))
    }

    @Test fun projectFightOwnersAndNestedSourcesAreOnlyWitnesses() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = arena.replace("class Query", "class Peer")
        peer.writeText(other)
        check(arena, 8 to fightWrite, 9 to arenaCheck)
        assertEquals(other, peer.readText())
        val duplicate = "package net.minecraft.world.level.dimension.end; public class EndDragonFight {}"
        peer.writeText(duplicate)
        check(arena)
        assertEquals(duplicate, peer.readText())
        peer.writeText("package net.minecraft.server.level; public class ServerLevel {}")
        check(arena)
    }

    private val features = "forge1192-server-level-features"
    private val sequences = "forge1192-server-level-random-sequences"
    private val reads = """
        package example;
        import net.minecraft.server.level.ServerLevel;
        public final class Query {
            static Object flags(ServerLevel source) {
                ServerLevel level = source;
                return level.enabledFeatures();
            }
            static Object sequences(ServerLevel source) {
                ServerLevel level = source;
                return level.getRandomSequences();
            }
        }
    """.trimIndent()

    @Test fun reportsBothLevelReadsWithoutChoosingAReplacement() {
        check(reads, 6 to features, 10 to sequences)
        check(reads.replace("enabledFeatures()", "getRandom()"), 10 to sequences)
        check(reads.replace("getRandomSequences()", "getRandom()"), 6 to features)
    }

    @Test fun requiresTheExactServerLevelReadOwner() {
        check(reads.replace("net.minecraft.server.level", "nearby"))
        check(reads.replace("level.ServerLevel;", "level.*;"))
        check(reads.replace("class Query", "class Query<ServerLevel>"))
        check(reads.replace("class Query {", "class Query { static class ServerLevel {}"))
        check(reads.replace("class Query", "class Query extends Parent"))
    }

    @Test fun requiresDirectInitializedLevelLocals() {
        check(reads.replace("ServerLevel level", "var level"))
        check(reads.replace("level = source", "level"))
        check(reads.replace("return level.", "return source."))
        check(reads.replace("return level.", "return select(level)."))
        check(reads.replace("level = source;", "level = source, second = source;"))
    }

    @Test fun ignoresNonmatchingLevelReadOverloadsAndTypeArguments() {
        check(reads.replace("enabledFeatures()", "enabledFeatures(1)"), 10 to sequences)
        check(reads.replace("getRandomSequences()", "getRandomSequences(1)"), 6 to features)
        check(reads.replace("return level.", "return level.<Object>"))
        check(reads.replace("enabledFeatures()", "getRandom()").replace("getRandomSequences()", "getRandom()"))
    }

    @Test fun avoidsNestedAndIndirectLevelReads() {
        check(reads.replace("return level.", "if (ready) return level."))
        check(reads.replace("return level.", "return () -> level."))
        check(reads.replace("return level.", "return wrap(level.").replace("();", "());"))
    }

    @Test fun nestedLevelDeclarationsCanVetoButNotContributeReads() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = reads.replace("class Query", "class Peer")
        peer.writeText(other)
        check(reads, 6 to features, 10 to sequences)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraft.server.level; public class ServerLevel {}")
        check(reads)
        peer.writeText("package nearby; public class ServerLevel {}")
        check(reads, 6 to features, 10 to sequences)
    }

    @Test fun aPlayerShadowOnlyVetoesTravelOnAMixedServer() {
        val mixed = travel.substringBeforeLast("\n}") + reads.substringAfter("class Query {")
        check(mixed, 9 to teleport, 13 to features, 17 to sequences)
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        peer.writeText("package net.minecraft.server.level; public class ServerPlayer {}")
        check(mixed, 13 to features, 17 to sequences)
        peer.writeText("package net.minecraft.server.level; public class ServerLevel {}")
        check(mixed)
    }

    private val teleport = "forge1192-server-player-teleport"
    private val travel = """
        package example;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.server.level.ServerPlayer;
        import java.util.Set;
        public final class Query {
            static void visit(ServerPlayer from, ServerLevel to) {
                ServerPlayer player = from;
                ServerLevel destination = to;
                player.teleportTo(destination, 1.0D, 64, 3.0D, Set.of(), 90.0F, 0.0F);
            }
        }
    """.trimIndent()

    @Test fun reportsTheMissingOverloadWithoutDiscardingAnyArgument() {
        check(travel, 9 to teleport)
        val effect = travel.replace("Set.of()", "selectFlags()").replace("class Query {",
            "class Query { static int reads; static <T> Set<T> selectFlags() { reads++; return Set.of(); }")
        check(effect, 9 to teleport)
    }

    @Test fun ignoresOtherTeleportAritiesAndExplicitTypeArguments() {
        check(travel.replace("Set.of(), ", ""))
        check(travel.replace("destination, ", "").replace(", Set.of(), 90.0F, 0.0F", ""))
        check(travel.replace("Set.of()", "Set.of(), true"))
        check(travel.replace(".teleportTo(", ".<Object>teleportTo("))
    }

    @Test fun requiresExactPlayerAndWorldImportsForTravel() {
        check(travel.replace("net.minecraft.server.level.ServerPlayer", "nearby.ServerPlayer"))
        check(travel.replace("net.minecraft.server.level.ServerLevel", "nearby.ServerLevel"))
        check(travel.replace("level.ServerLevel;", "level.*;"))
        check(travel.replace("class Query", "class Query<ServerPlayer>"))
        check(travel.replace("class Query {", "class Query { static class ServerLevel {}"))
        check(travel.replace("class Query {", "class Query extends Base {"))
    }

    @Test fun requiresBothEarlierLocalBindingsForTravel() {
        check(travel.replace("ServerPlayer player", "var player"))
        check(travel.replace(" = to;", ";"))
        check(travel.replace("player.teleportTo", "from.teleportTo"))
        check(travel.replace("teleportTo(destination,", "teleportTo(to,"))
        check(travel.replace("player.teleportTo", "Object player = null; player.teleportTo"))
    }

    @Test fun avoidsComputedAndNestedTravelSites() {
        check(travel.replace("player.teleportTo", "select(player).teleportTo"))
        check(travel.replace("teleportTo(destination,", "teleportTo(select(destination),"))
        check(travel.replace("player.teleportTo", "Runnable task = () -> player.teleportTo"))
        check(travel.replace("player.teleportTo", "if (ready) player.teleportTo"))
    }

    @Test fun travelPeersCanVetoOwnershipButAreNotReported() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = travel.replace("class Query", "class Peer")
        peer.writeText(other)
        check(travel, 9 to teleport)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraft.server.level; public class ServerPlayer {}")
        check(travel)
        check(arena, 8 to fightWrite, 9 to arenaCheck)
        peer.writeText("package net.minecraft.server.level; public class ServerLevel {}")
        check(travel)
        peer.writeText("package nearby; public class ServerPlayer {}")
        check(travel, 9 to teleport)
    }

    private val originRead = "forge1192-ender-dragon-origin-read"
    private val originWrite = "forge1192-ender-dragon-origin-write"
    private val origin = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
        public final class Query {
            static BlockPos change(EnderDragon source, BlockPos supplied) {
                EnderDragon dragon = source;
                BlockPos next = supplied;
                BlockPos previous = dragon.getFightOrigin();
                dragon.setFightOrigin(next);
                return previous;
            }
        }
    """.trimIndent()

    @Test fun reportsOriginReadAndWriteIndependentlyWithoutSubstitution() {
        check(origin, 8 to originRead, 9 to originWrite)
        check(origin.replace("dragon.getFightOrigin()", "supplied"), 9 to originWrite)
        check(origin.replace("dragon.setFightOrigin(next);", ""), 8 to originRead)
    }

    @Test fun requiresTheExactDragonAndPositionOwners() {
        check(origin.replace("net.minecraft.world.entity.boss.enderdragon.", "standalone."))
        check(origin.replace("net.minecraft.core.", "standalone."))
        check(origin.replace("net.minecraft.core.BlockPos;", "net.minecraft.core.*;"))
        check(origin.replace("class Query {", "class Query<EnderDragon> {"))
        check(origin.replace("class Query {", "class Query { static class BlockPos {}"))
        check(origin.replace("class Query {", "class Query extends Base {"))
    }

    @Test fun requiresInitializedEarlierLocalsForOriginCalls() {
        check(origin.replace("EnderDragon dragon", "var dragon"))
        check(origin.replace(" = source;", ";"))
        check(origin.replace("dragon.get", "source.get").replace("dragon.set", "source.set"))
        check(origin.replace("BlockPos next", "var next"), 8 to originRead)
        check(origin.replace("setFightOrigin(next)", "setFightOrigin(supplied)"), 8 to originRead)
        check(origin.replace("return previous;", "Object dragon = null; return previous;"))
    }

    @Test fun avoidsUnrelatedOriginOverloadsAndNestedOrComputedCalls() {
        check(origin.replace("getFightOrigin()", "getFightOrigin(next)")
            .replace("setFightOrigin(next)", "setFightOrigin(next, true)"))
        check(origin.replace("dragon.getFightOrigin()", "select(dragon.getFightOrigin())")
            .replace("setFightOrigin(next)", "setFightOrigin(select(next))"))
        check(origin.replace("BlockPos previous", "var previous")
            .replace("dragon.setFightOrigin(next);", "if (ready) dragon.setFightOrigin(next);"))
        check(origin.replace("dragon.getFightOrigin()", "dragon.<BlockPos>getFightOrigin()")
            .replace("dragon.setFightOrigin(next);", "Runnable run = () -> dragon.setFightOrigin(next);"))
    }

    @Test fun onlyMainOriginCallsCanBeReportedAndPeerDeclarationsCanVeto() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = origin.replace("class Query", "class Peer")
        peer.writeText(other)
        check(origin, 8 to originRead, 9 to originWrite)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraft.core; public class BlockPos {}")
        check(origin)
        check(arena, 8 to fightWrite, 9 to arenaCheck)
        peer.writeText("package net.minecraft.world.entity.boss.enderdragon; public class EnderDragon {}")
        check(origin)
        peer.writeText("package net.minecraft.world.level.dimension.end; public class EndDragonFight {}")
        check(origin, 8 to originRead, 9 to originWrite)
    }

    private val buttonFactory = "forge1192-button-builder-factory"
    private val factory = """
        package example;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.network.chat.Component;
        public final class Query {
            private Query() {}
            public static Button make(Component label, Button.OnPress press, int x, int y) {
                return Button.builder(label, press).bounds(x, y, 120, 20).build();
            }
        }
    """.trimIndent()

    @Test fun identifiesTheTypedFactoryWithoutRewritingTheWidget() {
        check(factory, 7 to buttonFactory)
        check(factory.replace("press", "action").replace("make(", "other(int width, ")
            .replace("120, 20", "width, 24"), 7 to buttonFactory)
    }

    @Test fun unrelatedButtonImportsAndValueBindingsAreNotNativeFactories() {
        check(factory.replace("net.minecraft.client.gui.components.Button", "widgets.Button"))
        check(factory.replace("net.minecraft.network.chat.Component", "local.Component"))
        check(factory.replace("components.Button;", "components.*;"))
        check(factory.replace("private Query()", "private static Adapter Button; private Query()"))
        check(factory.replace("make(", "make(Adapter Button, "))
        check(factory.replace("class Query", "class Query<Button>"))
    }

    @Test fun avoidsScreensAndOpenBuilderShapes() {
        check(factory.replace("class Query", "class Query extends Screen"))
        check(factory.replace("class Query", "class Query implements Owner"))
        check(factory.replace("public static", "public"))
        check(factory.replace("Button.OnPress press", "Runnable press"))
        check(factory.replace("builder(label, press)", "builder(label, p -> run())"))
        check(factory.replace(".bounds(x", ".bounds(readX()"))
        check(factory.replace(".build()", ".tooltip(hover).build()"))
        check(factory.replace("return Button.", "touch(); return Button."))
        check(factory.replace("return Button.", "return widgets.Button."))
    }

    @Test fun theButtonOwnerCensusChecksPeersWithoutBlockingUnrelatedPackages() {
        val peer = root.resolve("src/main/java/widgets/Button.java")
        peer.parent.createDirectories()
        peer.writeText("package widgets; public class Button {}")
        check(factory, 7 to buttonFactory)
        peer.writeText("package net.minecraft.client.gui.components; public class Button {}")
        check(factory)
        check(sample, 7 to light, 8 to solid)
        assertEquals("package net.minecraft.client.gui.components; public class Button {}", peer.readText())
    }

    @Test fun nestedFactoriesOnlyDisproveNativeOwnership() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = factory.replace("Query", "Peer")
        peer.writeText(other)
        check(factory, 7 to buttonFactory)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraft.network.chat; interface Component {}")
        check(factory)
    }

    private val decorator = "forge1192-item-decorator-render"
    private val icon = """
        package example;

        import net.minecraft.client.gui.Font;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.world.item.ItemStack;
        import net.minecraftforge.client.IItemDecorator;

        public final class Query implements IItemDecorator {
            @Override
            public boolean render(GuiGraphics graphics, Font font, ItemStack stack, int left, int top, float layer) {
                return left == top && layer > 0.0F;
            }
        }
    """.trimIndent()

    @Test fun diagnosesTheGuiGraphicsOverloadWithoutDroppingItsContext() {
        check(icon, 10 to decorator)
        check(icon.replace("left == top", "graphics != null"), 10 to decorator)
        check(icon.replace("    @Override\n", ""), 9 to decorator)
    }

    @Test fun leavesTheTargetDecoratorMethodAndOverloadedImplementationsAlone() {
        val five = icon.replace("GuiGraphics graphics, ", "")
        check(five.replace("import net.minecraft.client.gui.GuiGraphics;\n", ""))
        check(five)
        check(icon.replace("    @Override", five.substringAfter("IItemDecorator {\n").substringBeforeLast("\n}")))
    }

    @Test fun requiresAConcreteDirectDecorator() {
        check(icon.replace("final class", "abstract class"))
        check(icon.replace("implements", "extends Parent implements"))
        check(icon.replace("implements IItemDecorator", "implements IItemDecorator, Other"))
        check(icon.replace("public final class", "@Generated public final class"))
    }

    @Test fun requiresTheExactInstanceDescriptor() {
        check(icon.replace("public boolean", "public static boolean"))
        check(icon.replace("public boolean", "public void"))
        check(icon.replace("float layer", "float... layer"))
        check(icon.replace("int left", "long left"))
        check(icon.replace("boolean render", "boolean draw"))
    }

    @Test fun decoratorNamesNeedUnambiguousNativeImports() {
        check(icon.replace("net.minecraftforge.client.IItemDecorator;", "other.IItemDecorator;"))
        check(icon.replace("net.minecraft.client.gui.Font;", "other.Font;"))
        check(icon.replace("net.minecraft.world.item.ItemStack;", "other.ItemStack;"))
        check(icon.replace("net.minecraft.client.gui.GuiGraphics;", "net.minecraft.client.gui.*;"))
        check(icon.replace("class Query ", "class Query<GuiGraphics> "))
        check(icon.replace("    @Override", "    class IItemDecorator {}"))
    }

    @Test fun usesOtherSourcesAsDecoratorWitnessesOnly() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = icon.replace("Query", "Peer")
        peer.writeText(other)
        check(icon, 10 to decorator)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraftforge.client; interface IItemDecorator {}")
        check(icon)
        check(sample, 7 to light, 8 to solid)
        peer.writeText("package net.minecraft.client.gui; class GuiGraphics {}")
        check(icon)
    }

    private val packet = "forge1192-entity-spawn-packet"
    private val entity = "net.minecraft.world.entity.Entity"
    private val concrete = """
        package example;

        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.network.protocol.Packet;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.Level;

        public final class Query extends Entity {
            private final Packet<?> declared;

            public Query(EntityType<?> type, Level level, Packet<?> declared) {
                super(type, level);
                this.declared = declared;
            }

            @Override protected void defineSynchedData() {}
            @Override protected void readAdditionalSaveData(CompoundTag tag) {}
            @Override protected void addAdditionalSaveData(CompoundTag tag) {}
        }
    """.trimIndent()

    @Test fun reportsOnlyTheMissingDirectEntityContract() {
        check(concrete, 9 to packet)
        check(concrete.replace("import $entity;\n", "").replace("extends Entity", "extends $entity"), 8 to packet)
    }

    @Test fun preservesAnExplicitImplementationWithoutInspectingItsPayload() {
        val supplied = concrete.replace("    private final",
            "    @Override public Packet<?> getAddEntityPacket() { return declared; }\n    private final")
        check(supplied)
        check(supplied.replace("@Override public Packet<?> getAddEntityPacket()", "public Packet<?> getAddEntityPacket(int id)"),
            9 to packet)
    }

    @Test fun leavesAbstractIndirectAndOpenOwnersAlone() {
        check(concrete.replace("final class", "abstract class"))
        check(concrete.replace("extends Entity", "extends OtherEntity"))
        check(concrete.replace("extends Entity", "extends Entity implements Marker"))
        check(concrete.replace("public final class", "@Generated public final class"))
        check("package example; class Outer { static class Inner extends $entity {} }")
    }

    @Test fun rejectsUnprovedEntityNamesAndShadows() {
        check(concrete.replace("import $entity;", "import example.other.Entity;"))
        check(concrete.replace("import $entity;", "import net.minecraft.world.entity.*;"))
        check(concrete.replace("import $entity;", ""))
        check(concrete.replace("class Query ", "class Query<Entity> "))
        check(concrete.replace("private final", "class Entity {} private final"))
    }

    @Test fun nativeOwnerConflictsAreIndependentForPacketsAndWorldCalls() {
        val peer = root.resolve("src/test/java/another/Peer.java")
        peer.parent.createDirectories()
        val impostor = "package net.minecraft.world.entity; abstract class Entity {}"
        peer.writeText(impostor)
        check(concrete)
        check(sample, 7 to light, 8 to solid)
        assertEquals(impostor, peer.readText())
        peer.writeText("package net.minecraft.world.level.chunk; class LevelChunk {}")
        check(concrete, 9 to packet)
    }

    @Test fun usesNestedSourcesOnlyAsWitnessesForTheEntityContract() {
        val peer = nestedUnit().resolve("src/main/java/example/Peer.java")
        val other = concrete.replace("Query", "Peer")
        peer.writeText(other)
        check(concrete, 9 to packet)
        assertEquals(other, peer.readText())
        peer.writeText("package net.minecraft.world.entity; class Entity {}")
        check(concrete)
    }
}
