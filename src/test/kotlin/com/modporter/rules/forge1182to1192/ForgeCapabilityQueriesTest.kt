package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeCapabilityQueriesTest {
    @TempDir lateinit var project: Path
    private val path = "src/main/java/orchard/StorageQueries.java"
    private val rule = "forge-native-capability-query"
    private val oldItem = "CapabilityItemHandler.ITEM_HANDLER_CAPABILITY"
    private val oldEnergy = "CapabilityEnergy.ENERGY"
    private val source = """
        package orchard;

        import net.minecraft.core.Direction;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.util.LazyOptional;
        import net.minecraftforge.energy.CapabilityEnergy;
        import net.minecraftforge.energy.IEnergyStorage;
        import net.minecraftforge.items.CapabilityItemHandler;
        import net.minecraftforge.items.IItemHandler;

        public final class StorageQueries {
            public static LazyOptional<IItemHandler> items(ICapabilityProvider provider, Direction side) {
                return provider.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side);
            }

            public static LazyOptional<IEnergyStorage> energy(ICapabilityProvider provider) {
                return provider.getCapability(CapabilityEnergy.ENERGY);
            }
        }
    """.trimIndent() + "\n"
    private val expected = """
        package orchard;

        import net.minecraft.core.Direction;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.util.LazyOptional;
        import net.minecraftforge.common.capabilities.ForgeCapabilities;
        import net.minecraftforge.energy.IEnergyStorage;

        import net.minecraftforge.items.IItemHandler;

        public final class StorageQueries {
            public static LazyOptional<IItemHandler> items(ICapabilityProvider provider, Direction side) {
                return provider.getCapability(ForgeCapabilities.ITEM_HANDLER, side);
            }

            public static LazyOptional<IEnergyStorage> energy(ICapabilityProvider provider) {
                return provider.getCapability(ForgeCapabilities.ENERGY);
            }
        }
    """.trimIndent() + "\n"
    private val onlyItem = """
        package orchard;

        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.util.LazyOptional;
        import net.minecraftforge.items.CapabilityItemHandler;
        import net.minecraftforge.items.IItemHandler;

        public final class StorageQueries {
            public static LazyOptional<IItemHandler> items(ICapabilityProvider inventory) {
                return inventory.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY);
            }
        }
    """.trimIndent() + "\n"
    private val onlyItemTarget = """
        package orchard;

        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.util.LazyOptional;
        import net.minecraftforge.common.capabilities.ForgeCapabilities;
        import net.minecraftforge.items.IItemHandler;

        public final class StorageQueries {
            public static LazyOptional<IItemHandler> items(ICapabilityProvider inventory) {
                return inventory.getCapability(ForgeCapabilities.ITEM_HANDLER);
            }
        }
    """.trimIndent() + "\n"

    private val terminals = """
        package orchard;

        import java.util.Optional;
        import net.minecraft.core.Direction;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.energy.CapabilityEnergy;
        import net.minecraftforge.energy.IEnergyStorage;
        import net.minecraftforge.items.CapabilityItemHandler;

        public final class StorageQueries {
            public static boolean storesItems(ICapabilityProvider owner, Direction side) {
                return owner.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side).isPresent();
            }

            public static Optional<IEnergyStorage> energy(ICapabilityProvider owner) {
                return owner.getCapability(CapabilityEnergy.ENERGY).resolve();
            }
        }
    """.trimIndent() + "\n"
    private val terminalsTarget = """
        package orchard;

        import java.util.Optional;
        import net.minecraft.core.Direction;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.capabilities.ForgeCapabilities;
        import net.minecraftforge.energy.IEnergyStorage;


        public final class StorageQueries {
            public static boolean storesItems(ICapabilityProvider owner, Direction side) {
                return owner.getCapability(ForgeCapabilities.ITEM_HANDLER, side).isPresent();
            }

            public static Optional<IEnergyStorage> energy(ICapabilityProvider owner) {
                return owner.getCapability(ForgeCapabilities.ENERGY).resolve();
            }
        }
    """.trimIndent() + "\n"
    private val presence = """
        package orchard;

        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.items.CapabilityItemHandler;

        public final class StorageQueries {
            public static boolean present(ICapabilityProvider inventory) {
                return inventory.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY).isPresent();
            }
        }
    """.trimIndent() + "\n"
    private val presenceTarget = """
        package orchard;

        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        import net.minecraftforge.common.capabilities.ForgeCapabilities;

        public final class StorageQueries {
            public static boolean present(ICapabilityProvider inventory) {
                return inventory.getCapability(ForgeCapabilities.ITEM_HANDLER).isPresent();
            }
        }
    """.trimIndent() + "\n"

    private fun context(version: String = "forge@1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate.parse(version), PlatformCoordinate.parse("forge@1.19.2")),
        allowExperimental = true
    )

    private fun stage() = requireNotNull(ForgeCapabilityQueries.select(context(), ForwardOutput(), false))

    private fun put(text: String, name: String = path): Path {
        val file = project.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun hold(text: String) {
        val file = put(text)
        val pass = stage()
        val result = pass.analyze(project)
        assertEquals(listOf("$path: unproved built-in capability query group"), result.skipped)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertEquals(text, Files.readString(file))
        assertEquals(result, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }

    private fun route(text: String, lines: List<Int>, after: String) {
        val file = put(text)
        val context = context()
        for (preview in listOf(true, false)) {
            val run = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = preview)
            assertEquals(0, run.totalSkipped)
            assertEquals(0, run.totalErrors)
            assertEquals(lines.size, run.totalChanges)
            val pass = run.passResults.single { rule in it.registeredRuleIds }
            assertEquals(lines, pass.changes.map { it.line })
            assertEquals(List(lines.size) { rule }, pass.acceptedMatches)
            assertTrue(pass.changes.all { it.ruleId == rule && it.confidence == Confidence.HIGH })
            assertEquals(if (preview) text else after, Files.readString(file))
        }
        val repeated = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = true)
        assertEquals(0, repeated.totalChanges)
        assertEquals(0, repeated.totalSkipped)
        assertEquals(0, repeated.totalErrors)
    }

    @Test fun presenceAndResolutionRetainTheirDifferentEvaluationPolicies() {
        route(terminals, listOf(6, 8, 12, 16), terminalsTarget)
    }

    @Test fun aBooleanReadNeedsNoExplicitPayloadOrWrapperImport() {
        route(presence, listOf(4, 8), presenceTarget)
    }

    @Test fun directAndResolvedReadsMayShareAnEnergyToken() {
        fun withLazy(text: String, token: String) = text
            .replace("import java.util.Optional;", "import java.util.Optional;\nimport net.minecraftforge.common.util.LazyOptional;")
            .replace("class StorageQueries {", "class StorageQueries {\n" +
                "    public static LazyOptional<IEnergyStorage> pending(ICapabilityProvider owner) {\n" +
                "        return owner.getCapability($token);\n    }\n")
        route(withLazy(terminals, oldEnergy), listOf(7, 9, 13, 17, 21),
            withLazy(terminalsTarget, "ForgeCapabilities.ENERGY"))
    }

    @Test fun resolutionAlsoSupportsTheDirectionalItemQuery() {
        fun item(text: String) = text.replace("net.minecraftforge.common.util.LazyOptional", "java.util.Optional")
            .replace("LazyOptional<IItemHandler>", "Optional<IItemHandler>")
            .replace("ICapabilityProvider inventory)", "ICapabilityProvider inventory, Direction face)")
            .replace("import java.util.Optional;", "import java.util.Optional;\nimport net.minecraft.core.Direction;")
            .replace(");", ", face).resolve();")
        route(item(onlyItem), listOf(6, 11), item(onlyItemTarget))
    }

    @Test fun aCommentBetweenLookupAndTerminalIsPreserved() {
        fun spaced(text: String) = text.replace(".isPresent();", " /* untouched */ .isPresent();")
            .replace("\n", "\r\n")
        route(spaced(presence), listOf(4, 8), spaced(presenceTarget))
    }

    @Test fun noUnwrappingAResolutionThenCheckingTheNewOptional() {
        hold(terminals.replace(".isPresent();", ".resolve().isPresent();"))
    }

    @Test fun wildcardPayloadCannotProveTheReturnContract() {
        hold(terminals.replace("Optional<IEnergyStorage>", "Optional<? extends IEnergyStorage>"))
    }

    @Test fun boxedPresenceIsNotThePrimitiveContract() {
        hold(presence.replace("boolean present", "Boolean present"))
    }

    @Test fun anUnusedStandardImportDoesNotBroadenTheDirectReadProfile() {
        hold(onlyItem.replace("package orchard;", "package orchard;\nimport java.util.Optional;"))
    }

    @Test fun aComputedDirectionBlocksTheTerminalGroup() {
        hold(terminals.replace(", side).isPresent()", ", side.getOpposite()).isPresent()"))
    }

    @Test fun aGeneratedPayloadOwnerCannotEstablishTheImplicitItemTokenType() {
        put("package net.minecraftforge.items; public interface IItemHandler {}",
            "src/generated/java/net/minecraftforge/items/IItemHandler.java")
        hold(presence)
    }

    @Test fun theQueryMustStillUseTheDeclaredProviderDirectly() {
        hold(terminals.replace("owner.getCapability", "((ICapabilityProvider) owner).getCapability"))
    }

    @Test fun bothQueriesKeepReceiverSideAndLazyResult() = route(source, listOf(6, 8, 13, 17), expected)

    @Test fun noDirectionParameterIsAddedToAnUnsidedLookup() = route(onlyItem, listOf(5, 10), onlyItemTarget)

    @Test fun theSameMethodNameMayHaveDistinctSidedAndUnsidedSignatures() {
        route(source.replace(" energy(", " items("), listOf(6, 8, 13, 17), expected.replace(" energy(", " items("))
    }

    @Test fun commentsAndCrlfOutsideTheEditsDoNotMove() {
        fun layout(text: String) = text.replace("return provider.", "return /* unchanged */ provider.")
            .replace("\n", "\r\n")
        route(layout(source), listOf(6, 8, 13, 17), layout(expected))
    }

    @Test fun anEmptyPrivateUtilityConstructorIsUntouched() {
        fun utility(text: String) = text.replace("class StorageQueries {", "class StorageQueries { private StorageQueries() {}")
        route(utility(source), listOf(6, 8, 13, 17), utility(expected))
    }

    @Test fun constructorUseOfASecondTokenCannotBeLeftBehind() {
        hold(source.replace("class StorageQueries {",
            "class StorageQueries { private StorageQueries() { Object token = $oldEnergy; }"))
    }

    @Test fun rejectAComputedDirectionWithoutEditingItsSibling() {
        hold(source.replace(", side);", ", side.getOpposite());"))
    }

    @Test fun preserveLazyMappingAsAnUnprovedCallChain() {
        hold(onlyItem.replace("$oldItem);", "$oldItem).lazyMap(value -> value);"))
    }

    @Test fun rejectACustomProviderReceiverEvenIfItHasTheSameMethod() {
        put("package orchard; interface CustomProvider extends net.minecraftforge.common.capabilities.ICapabilityProvider {}",
            "src/main/java/orchard/CustomProvider.java")
        hold(source.replace("ICapabilityProvider provider", "CustomProvider provider"))
    }

    @Test fun aParameterCannotSupplyTheOldHolder() {
        hold(onlyItem.replace("inventory", "CapabilityItemHandler"))
    }

    @Test fun aParameterCannotHideTheNewHolder() {
        hold(onlyItem.replace("inventory", "ForgeCapabilities"))
    }

    @Test fun unverifiedAncestorsMayIntroduceCompetingNames() {
        hold(onlyItem.replace("class StorageQueries", "class StorageQueries extends Base"))
    }

    @Test fun anExtraHolderUsePreventsImportConsolidation() {
        hold(source.replace("class StorageQueries {", "class StorageQueries { static final Object TOKEN = $oldEnergy;"))
    }

    @Test fun aCommentInsideAnAccessMustNotBeDeleted() {
        hold(source.replace(oldEnergy, "CapabilityEnergy./* note */ENERGY"))
    }

    @Test fun noWideningAnUnverifiedPayloadType() {
        hold(source.replace("LazyOptional<IItemHandler>", "LazyOptional<?>"))
    }

    @Test fun cannotSelectTwoMethodsWithTheSameErasedInputs() {
        hold(source.replace(" energy(ICapabilityProvider provider)", " items(ICapabilityProvider provider, Direction side)")
            .replace("$oldEnergy);", "$oldEnergy, side);"))
    }

    @Test fun generatedTargetDeclarationHoldsBothLookups() {
        put("package net.minecraftforge.common.capabilities; public final class ForgeCapabilities {}",
            "src/generated/java/net/minecraftforge/common/capabilities/ForgeCapabilities.java")
        hold(source)
    }

    @Test fun aProjectOwnedProviderCannotProveTheStockOverload() {
        put("package net.minecraftforge.common.capabilities; public interface ICapabilityProvider {}",
            "src/main/java/net/minecraftforge/common/capabilities/ICapabilityProvider.java")
        hold(source)
    }

    @Test fun unclosedSourcesCannotEstablishTheHolder() {
        put("package other; class Pending {", "src/generated/java/other/Pending.java")
        hold(source)
    }

    @Test fun aForeignHolderWithTheSameSimpleNameDoesNotClaimTheStockApi() {
        put("package other; class ForgeCapabilities {}", "src/main/java/other/ForgeCapabilities.java")
        route(source, listOf(6, 8, 13, 17), expected)
    }

    @Test fun extraProductionLanguagesPreventOwnerProof() {
        put("package other\nclass Pending", "src/main/kotlin/other/Pending.kt")
        hold(source)
    }

    @Test fun mutableFluidFieldsAndUnrelatedImportsAreNotCandidates() {
        val fluids = onlyItem.replace("net.minecraftforge.items.", "net.minecraftforge.fluids.capability.")
            .replace("IItemHandler", "IFluidHandler").replace("CapabilityItemHandler", "CapabilityFluidHandler")
            .replace("ITEM_HANDLER_CAPABILITY", "FLUID_HANDLER_CAPABILITY")
        for (text in listOf(fluids, onlyItem.replace("net.minecraftforge.items.", "other."), expected)) {
            val file = put(text)
            val pass = stage()
            val result = pass.analyze(project)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(0, result.errorCount)
            assertEquals(result, pass.apply(project))
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun aPrivateGraphOrCommonRouteCannotSelectThisPass() {
        val output = ForwardOutput()
        assertNull(ForgeCapabilityQueries.select(context(), output, claimed = true))
        assertNull(ForgeCapabilityQueries.select(context("forge@1.18.1"), output, claimed = false))
    }

    private fun nativeStack(text: String) =
        text.replace("import net.minecraftforge.common.capabilities.ICapabilityProvider;",
            "import net.minecraft.world.item.ItemStack;")
            .replace("ICapabilityProvider ", "ItemStack ")

    @Test fun nativeItemStackKeepsTheUnsidedLazyQuery() {
        route(nativeStack(onlyItem), listOf(5, 10), nativeStack(onlyItemTarget))
    }

    @Test fun nativeItemStackKeepsThePrimitivePresenceQuery() {
        route(nativeStack(presence), listOf(4, 8), nativeStack(presenceTarget))
    }

    @Test fun itemStackAndTheInterfaceKeepTheirOwnReceiverAndSide() {
        fun mixed(text: String) = text
            .replace("import net.minecraft.core.Direction;",
                "import net.minecraft.core.Direction;\nimport net.minecraft.world.item.ItemStack;")
            .replace("items(ICapabilityProvider ", "items(ItemStack ")
        route(mixed(source), listOf(7, 9, 14, 18), mixed(expected))
    }

    @Test fun aForeignItemStackStillDoesNotProveTheNativeOverload() {
        hold(nativeStack(onlyItem).replace("net.minecraft.world.item.ItemStack", "orchard.inspect.ItemStack"))
    }

    @Test fun aGeneratedItemStackCannotAuthorizeAStockReceiver() {
        put("package net.minecraft.world.item; public final class ItemStack {}",
            "src/generated/java/net/minecraft/world/item/ItemStack.java")
        hold(nativeStack(onlyItem))
    }

    @Test fun aGeneratedItemStackDoesNotAffectTheOldInterfacePath() {
        val generated = "package net.minecraft.world.item; public final class ItemStack {}"
        val leaf = put(generated, "src/generated/java/net/minecraft/world/item/ItemStack.java")
        route(onlyItem, listOf(5, 10), onlyItemTarget)
        assertEquals(generated, Files.readString(leaf))
    }

    @Test fun anUnusedItemStackImportDoesNotAuthorizeAGroup() {
        hold(onlyItem.replace("import net.minecraftforge.common.util.LazyOptional;",
            "import net.minecraftforge.common.util.LazyOptional;\nimport net.minecraft.world.item.ItemStack;"))
    }

    @Test fun plainMentionOfItemStackDoesNotMakeATokenReferenceAQuery() {
        val text = """
            package orchard;
            import net.minecraftforge.items.CapabilityItemHandler;
            public final class StorageQueries {
                public static Object token(Object ignored) {
                    // An ItemStack can use getCapability, but this method never does.
                    return CapabilityItemHandler.ITEM_HANDLER_CAPABILITY;
                }
            }
        """.trimIndent() + "\n"
        val file = put(text)
        val pass = stage()
        val result = pass.analyze(project)
        assertTrue(result.changes.isEmpty() && result.skipped.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(0, result.errorCount)
        assertEquals(result, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }
}
