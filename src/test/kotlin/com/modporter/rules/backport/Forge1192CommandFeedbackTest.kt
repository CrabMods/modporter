package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192CommandFeedbackTest {
    @TempDir lateinit var dir: Path
    private val rule = Forge1192CommandFeedback
    private val original = """
        package sample;
        import net.minecraft.commands.CommandSourceStack;
        import com.mojang.brigadier.context.CommandContext;
        public class Calls {
            static void use(CommandContext<CommandSourceStack> context, CommandSourceStack sender) {
                sender /* before */ .sendSuccess(() -> message(1), admin());
                context.getSource().sendSuccess(() -> message(2), true);
                CommandSourceStack local = context.getSource();
                if (active()) local.sendSuccess(() -> { return message(3); }, false);
            }
        }
    """.trimIndent()
    private fun source(file: String, text: String) = dir.resolve("src/main/java/sample/$file.java").also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    @Test fun preservesSupplierAndReceiverOnce() {
        val body = original.replace("\n", "\r\n").replace("    ", "\t")
        val file = source("Calls", body)
        val dry = rule.analyze(dir)
        assertEquals(4, dry.changeCount)
        assertEquals(body, file.readText())
        assertEquals(dry, rule.apply(dir))
        val out = file.readText()
        assertTrue("modporter\$sendSuccess(sender /* before */ , () -> message(1), admin());" in out)
        assertTrue("modporter\$sendSuccess(context.getSource(), () -> message(2), true);" in out)
        assertTrue("modporter\$sendSuccess(local, () -> { return message(3); }, false);" in out)
        assertEquals(2, "context.getSource()".toRegex(RegexOption.LITERAL).findAll(out).count())
        assertFalse("\n" in out.replace("\r\n", ""))
        assertTrue(out.indexOf("acceptsSuccess()") < out.indexOf("shouldInformAdmins()"))
        assertTrue(out.indexOf("shouldInformAdmins()") < out.indexOf("message.get()"))
        assertTrue(out.indexOf("message.get()") < out.indexOf("source.sendSystemMessage(value)"))
        assertTrue("player != source" in out && "source != server" in out)
        assertTrue(rule.apply(dir).changes.isEmpty())
    }

    private fun held(body: String) {
        val good = source("AA", original.replace("class Calls", "class AA"))
        val before = good.readText()
        val file = source("Calls", body)
        val dry = rule.analyze(dir)
        assertEquals(dry, rule.apply(dir))
        assertEquals(0, dry.changeCount, body)
        assertEquals(1, dry.refusals.size, body)
        assertEquals(body, file.readText())
        assertEquals(before, good.readText())
    }

    private val qualified = """
        package sample;
        public final class Calls {
            static void reply(net.minecraft.commands.CommandSourceStack sender) {
                sender /* original */ .sendSuccess(() -> message(1), admin());
            }
        }
    """.trimIndent()

    @Test fun bindsQualifiedParameterWithoutInferringASimpleImport() {
        val file = source("Calls", qualified)
        val dry = rule.analyze(dir)
        assertEquals(2, dry.changeCount)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(qualified, file.readText())
        assertEquals(dry, rule.apply(dir))
        val text = file.readText()
        assertTrue("modporter\$sendSuccess(sender /* original */ , () -> message(1), admin());" in text)
        assertTrue("private static void modporter\$sendSuccess(net.minecraft.commands.CommandSourceStack stack," in text)
        assertFalse("import " in text)
        assertTrue(rule.apply(dir).changes.isEmpty())
    }

    @Test fun qualifiedReceiverDoesNotLicenseAnotherUnboundReceiver() {
        for (body in listOf(
            qualified.replace("package sample;", "package sample;\nimport foreign.net;"),
            qualified.replace("Stack sender", "Stack sender, CommandSourceStack unbound")
                .replace("admin());", "admin()); unbound.sendSuccess(() -> message(2), false);"),
            qualified.replace("sender /*", "sender = another(); sender /*"),
            qualified.replace("class Calls", "class Calls extends Parent"),
            qualified.replace("class Calls", "class Calls<net>"),
            qualified.replace("package sample;", "package sample;\nimport other.*;")
        )) held(body)
    }

    @Test fun rejectsSamePackageRootEvenForQualifiedSpelling() {
        val peer = source("Names", "package sample; class net {}")
        held(qualified)
        assertEquals("package sample; class net {}", peer.readText())
    }

    @Test fun rejectsAmbiguousOrReassignedScopeWithoutPartialWrites() {
        for (body in listOf(
            original.replace("CommandContext<CommandSourceStack>", "CommandContext<Other>"),
            original.replace("com.mojang.brigadier.context.CommandContext", "other.CommandContext"),
            original.replace("class Calls", "class Calls extends Base"),
            original.replace("class Calls", "class Calls<CommandSourceStack>"),
            original.replace("class Calls", "class Calls implements Shadow"),
            original.replace("CommandSourceStack local", "var local"),
            original.replace("CommandSourceStack sender", "Other sender"),
            original.replace("if (active())", "local = changed(); if (active())"),
            original.replace("if (active())", "(local) = changed(); if (active())"),
            original.replace("sender /* before */", "sender = changed(); sender /* before */"),
            original.replace("context.getSource().sendSuccess", "pick().sendSuccess"),
            original.replace("static void use", "void use"),
            original.replace("() -> message(1)", "supplier"),
            original.replace("() -> message(1)", "this::message"),
            original.replace("class Calls {", "class Calls { Object net;"),
            original.replace("class Calls {", "class Calls { void modporter\$sendSuccess() {}"),
            original.replace("class Calls {", "class Calls { Object ref = sender::sendSuccess;"),
        )) held(body)
    }

    @Test fun holdsForeignSdkAndOverridingSubclasses() {
        for (extra in listOf(
            "package net.minecraft.commands; class CommandSourceStack {}",
            "package net.minecraft.commands; class CommandSource {}",
            "package net.minecraft.network.chat; class Component {}",
            "package com.mojang.brigadier.context; class CommandContext {}",
            "package unrelated; class Other extends CommandSourceStack {}",
            "package unrelated; class More { Object value = new CommandSourceStack() {}; }",
            "package sample; class net {}",
            "package unrelated; class Child extends Foreign { void sendSuccess(Supplier s, boolean admin) {} }",
            "package unrelated; class Child extends Foreign { Object withSource(Object source) { return null; } }",
            "package unrelated; class Child { Object x = new Foreign() { Object withSuppressedOutput() { return null; } }; }",
        )) {
            source("Owner", extra)
            held(original)
        }
    }

    @Test fun doesNotTreatForeignNamesOrAlreadyEagerArgumentsAsNewEvidence() {
        val body = original.replace("net.minecraft.commands.CommandSourceStack", "other.CommandSourceStack")
        val file = source("Calls", body)
        val result = rule.apply(dir)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.refusals.size)
        assertEquals(body, file.readText())
        held(original.replace("() -> message(1)", "message(1)"))
    }

    private val inferred = """
        package feedback;
        import com.mojang.brigadier.CommandDispatcher;
        import com.mojang.brigadier.arguments.FloatArgumentType;
        import net.minecraft.commands.CommandSourceStack;
        import net.minecraft.commands.Commands;
        import net.minecraft.network.chat.Component;
        import java.util.Optional;
        import java.util.function.Supplier;

        public final class Actions {
            public static void bind(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<Component> message) {
                dispatcher.register(Commands.literal("status")
                    .then(Commands.literal("read")
                        .executes(context -> {
                            return Optional.of(7).map(data -> {
                                context.getSource().sendSuccess(() -> message.get(), false);
                                return data;
                            }).orElse(-1);
                        }))
                    .then(Commands.literal("write")
                        .then(Commands.argument("value", FloatArgumentType.floatArg(0.0f, 1.0f))
                            .executes(context -> {
                                float value = FloatArgumentType.getFloat(context, "value");
                                return Optional.of(value).map(data -> {
                                    context.getSource().sendSuccess(() -> message.get(), true);
                                    return Math.round(100 * data);
                                }).orElse(-1);
                            })))
                    .then(Commands.literal("absent")
                        .executes(context -> {
                            return Optional.<Integer>empty().map(data -> {
                                context.getSource().sendSuccess(() -> message.get(), true);
                                return data;
                            }).orElse(-1);
                        })));
            }
        }
    """.trimIndent()

    @Test fun reconstructsOnlyTheFactoryBoundBrigadierCallbackAcrossNestedLambdas() {
        val file = source("Actions", inferred)
        val helper = dir.resolve("src/widgetChecks/java/peer/Other.java")
        helper.parent.createDirectories()
        val passive = inferred.replace("package feedback;", "package peer;").replace("class Actions", "class Other")
        helper.writeText(passive)
        val dry = rule.analyze(dir)
        assertEquals(4, dry.changeCount, dry.toString())
        assertEquals(inferred, file.readText())
        assertEquals(dry, rule.apply(dir))
        val out = file.readText()
        val inserted = "modporter\$sendSuccess(context.getSource(), "
        assertEquals(3, Regex(Regex.escape(inserted)).findAll(out).count())
        assertTrue("Commands.argument(\"value\", FloatArgumentType.floatArg(0.0f, 1.0f))" in out)
        assertTrue("Optional.<Integer>empty().map(data ->" in out)
        assertEquals(passive, helper.readText())
    }

    @Test fun keepsUnknownCommandBuildersAndCallbackTypesClosed() {
        for (bad in listOf(
            inferred.replace("net.minecraft.commands.Commands;", "other.Commands;"),
            inferred.replace("import net.minecraft.commands.Commands;", "import net.minecraft.commands.Commands;\nimport other.Commands;"),
            inferred.replace("Commands.literal(\"read\")", "make(\"read\")"),
            inferred.replace("Commands.literal(\"read\")", "Commands.literal(\"read\").otherBuilder()"),
            inferred.replace("Commands.argument(", "other.argument("),
            inferred.replace(".executes(context ->", ".executes((Other context) ->"),
            inferred.replace(".executes(context ->", ".nonCommand(context ->"),
            inferred.replace("class Actions {", "class Actions { static Object Commands;"),
            inferred.replace("class Actions {", "class Actions { class Commands {}"),
            inferred.replace("return Optional.of(7)", "context = make(); return Optional.of(7)"),
        )) held(bad)
    }

    private fun nestedPeer(): Path {
        val nested = dir.resolve("src/tools/extra")
        val helper = nested.resolve("src/main/java/witness/Helper.java")
        helper.parent.createDirectories()
        helper.writeText("package witness; class Helper {}")
        nested.resolve("settings.gradle").writeText("rootProject.name = 'extra'")
        nested.resolve("build.gradle").writeText("// source layout only")
        val peer = nested.resolve("src/test/java/witness/Peer.java")
        peer.parent.createDirectories()
        peer.writeText("package witness; class Peer {}")
        return peer
    }

    @Test fun includesNestedDispatchWitnessesButOnlyPortsMain() {
        val main = source("Calls", original)
        val peer = nestedPeer()
        val witness = original.replace("package sample;", "package witness;").replace("class Calls", "class Peer")
        peer.writeText(witness)
        val dry = rule.analyze(dir)
        assertEquals(4, dry.changeCount)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(original, main.readText())
        assertEquals(dry, rule.apply(dir))
        assertTrue("modporter\$sendSuccess(local, () -> { return message(3); }, false);" in main.readText())
        assertEquals(witness, peer.readText())
        assertTrue(rule.apply(dir).changes.isEmpty())
    }

    @Test fun nestedSdkShadowsAndVirtualSlotsStillHoldTheWholeGroup() {
        val main = source("Calls", original)
        val peer = nestedPeer()
        for (witness in listOf(
            "package net.minecraft.commands; class CommandSourceStack {}",
            "package sample; class net {}",
            "package witness; class Peer extends Base { void sendSuccess(Object value, boolean visible) {} }",
            "package witness; class Peer { Object value = new Base() { Object getServer() { return null; } }; }",
        )) {
            peer.writeText(witness)
            val dry = rule.analyze(dir)
            assertEquals(1, dry.refusals.size)
            assertTrue(dry.changes.isEmpty())
            assertEquals(dry, rule.apply(dir))
            assertEquals(original, main.readText())
            assertEquals(witness, peer.readText())
        }
    }

    @Test fun nestedWitnessMutationAndUnknownLanguagesCannotBePublishedThrough() {
        val main = source("Calls", original)
        val peer = nestedPeer()
        val saw = requireNotNull(Forge1192JavaSources.coordinateWitness(dir))
        assertFalse(Forge1192JavaSources.publishCoordinates(dir, saw, mapOf(peer to "class Changed {}")))
        peer.writeText("package witness; class Moved {}")
        assertFalse(Forge1192JavaSources.publishCoordinates(dir, saw, mapOf(main to "class Changed {}")))
        peer.resolveSibling("Other.kt").writeText("package witness; class Other")
        assertEquals(1, rule.apply(dir).refusals.size)
        assertEquals("package witness; class Moved {}", peer.readText())
        assertEquals(original, main.readText())
    }

    @Test fun includesReadOnlyPeerDeclarationsAndRefusesMutationOfThosePeers() {
        val main = source("Actions", inferred)
        val other = dir.resolve("src/checks/java/peer/Other.java")
        other.parent.createDirectories()
        other.writeText("package net.minecraft.commands; class Commands {}")
        assertEquals(1, rule.apply(dir).refusals.size)
        assertEquals(inferred, main.readText())
        other.writeText("package p; class Child extends Unknown { void sendSuccess(Object value, boolean visible) {} }")
        assertEquals(1, rule.apply(dir).refusals.size)
        assertEquals(inferred, main.readText())
        other.writeText("package p; class Other {}")
        val graph = requireNotNull(Forge1192JavaSources.snapshotWithPeers(dir))
        assertFalse(Forge1192JavaSources.publishMainWithPeers(dir, graph, mapOf(other to "class Changed {}")))
        other.writeText("package p; class Moved {}")
        assertFalse(Forge1192JavaSources.publishMainWithPeers(dir, graph, mapOf(main to "class Changed {}")))
        assertEquals(inferred, main.readText())
        val unknown = dir.resolve("src/other/Loose.java")
        unknown.parent.createDirectories()
        unknown.writeText("class Loose {}")
        assertEquals(1, rule.apply(dir).refusals.size)
    }

    private val argumentUse = """
        package sample;
        import com.mojang.brigadier.arguments.*;
        import net.minecraft.commands.arguments.*;
        import net.minecraft.commands.CommandSourceStack;
        import net.minecraft.network.chat.Component;
        public class Calls {
            static void run(CommandSourceStack sender, Component text) {
                sender.sendSuccess(() -> text, false);
            }
        }
    """.trimIndent()

    private fun demand(body: String, sites: Int = 1): String {
        val file = source("Calls", body)
        val first = rule.analyze(dir)
        assertEquals(body, file.readText())
        assertEquals(sites + 1, first.changeCount, first.toString())
        assertEquals(first, rule.apply(dir))
        val output = file.readText()
        assertEquals(1, "private static void modporter\$sendSuccess(".toRegex(RegexOption.LITERAL).findAll(output).count())
        assertEquals(1, "message.get()".toRegex(RegexOption.LITERAL).findAll(output).count())
        assertTrue(output.indexOf("source.acceptsSuccess()") < output.indexOf("if (!deliver && !inform) return;"))
        assertTrue(output.indexOf("if (!deliver && !inform) return;") < output.indexOf("message.get()"))
        assertTrue(output.indexOf("probe.withSuppressedOutput() == probe") < output.indexOf("message.get()"))
        assertTrue(output.indexOf("message.get()") < output.indexOf("source.sendSystemMessage(value)"))
        assertTrue(rule.apply(dir).changes.isEmpty())
        assertEquals(output, file.readText())
        return output
    }

    @Test fun twoArgumentPackagesDoNotChangeTheExplicitParameter() {
        assertTrue("modporter\$sendSuccess(sender, () -> text, false);" in demand(argumentUse))
    }

    @Test fun keepsBrigadierArgumentsAndFinalParameter() {
        demand(argumentUse.replace("import net.minecraft.commands.arguments.*;", "")
            .replace("run(CommandSourceStack", "run(final CommandSourceStack"))
    }

    @Test fun keepsGameArgumentsAndCrLfBytes() {
        val out = demand(argumentUse.replace("import com.mojang.brigadier.arguments.*;", "")
            .replace("\n", "\r\n").replace("sender.", "sender /* keep */ ."))
        assertTrue("modporter\$sendSuccess(sender /* keep */ , " in out)
        assertFalse("\n" in out.replace("\r\n", ""))
    }

    @Test fun keepsPotentiallyThrowingSuppliersInTheLambda() {
        val out = demand(argumentUse.replace("() -> text", "() -> { if (bad()) throw crash(); return text; }"))
        assertTrue("() -> { if (bad()) throw crash(); return text; }, false" in out)
    }

    @Test fun sharesOneBridgeWithoutMergingDeliverySites() {
        val out = demand(argumentUse.replace(", false);", ", false); sender.sendSuccess(() -> later(), false);"), 2)
        assertTrue(out.indexOf("() -> text") < out.indexOf("() -> later()"))
    }

    @Test fun argumentStarsRequireAnExplicitStackImport() =
        held(argumentUse.replace("import net.minecraft.commands.CommandSourceStack;", "")
            .replace("run(CommandSourceStack", "run(net.minecraft.commands.CommandSourceStack"))

    @Test fun argumentStarsDoNotSupplyContextOwnership() =
        held(original.replace("package sample;", "package sample; import net.minecraft.commands.arguments.*;"))

    @Test fun directOnlyPathDoesNotInferALocal() =
        held(argumentUse.replace("sender.send", "CommandSourceStack copy = sender; copy.send"))

    @Test fun argumentStarsDoNotOpenAdminDelivery() =
        held(argumentUse.replace(", false);", ", true);"))

    @Test fun argumentStarsDoNotAcceptAnExpressionForTheChannel() =
        held(argumentUse.replace(", false);", ", decide());"))

    @Test fun unfamiliarOrRepeatedDemandPackagesRemainHeld() {
        for (name in listOf("foreign.arguments", "com.mojang.brigadier.arguments", "java.util")) {
            held(argumentUse.replace("net.minecraft.commands.arguments.*", "$name.*"))
        }
    }

    @Test fun staticStarsStillHoldTheCompletePlan() =
        held(argumentUse.replace("import net.minecraft.commands.arguments.*;", "import static sample.Other.*;"))

    @Test fun aSingleMixedChannelPreventsEveryEdit() =
        held(argumentUse.replace(", false);", ", false); sender.sendSuccess(() -> text, true);"))

    @Test fun anArgumentPackageCannotSilentlyTurnIntoAType() {
        source("Owner", "package net.minecraft.commands; class arguments { public static class net {} }")
        held(argumentUse)
    }

    @Test fun theInjectedInterfaceIsAlsoAnOwner() {
        source("Owner", "package net.minecraftforge.common.extensions; interface IForgeCommandSourceStack {}")
        held(argumentUse)
    }

    @Test fun argumentCasesStillExcludeUnknownVirtualDispatch() {
        source("Owner", "package helper; class Other extends Foreign { Object withSource(Object data){return null;} }")
        held(argumentUse)
    }

    @Test fun argumentImportsNeedTheDeclaredSourceLocation() =
        held(argumentUse.replace("package sample;", "package other;"))

}
