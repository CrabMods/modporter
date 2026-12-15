package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeMappingReadTest {
    @TempDir lateinit var root: Path
    private val pass = NativeMissingMappings()
    private val before = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.ForgeRegistries;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class MappingAudit {
            @SubscribeEvent(receiveCanceled = true)
            public static void missing(RegistryEvent.MissingMappings<Item> event) {
                for (final RegistryEvent.MissingMappings.Mapping<Item> mapping : event.getAllMappings()) {
                    if (mapping.id >= 0 && !mapping.registry.containsKey(mapping.key)) {
                        mapping.warn();
                    }
                }
            }
        }
    """.trimIndent() + "\n"
    private val after = """
        package orchard;

        import net.minecraft.world.item.Item;

        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.ForgeRegistries;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class MappingAudit {
            @SubscribeEvent(receiveCanceled = true)
            public static void missing(net.minecraftforge.registries.MissingMappingsEvent event) {
                for (final net.minecraftforge.registries.MissingMappingsEvent.Mapping<Item> mapping : event.getAllMappings(ForgeRegistries.Keys.ITEMS)) {
                    if (mapping.getId() >= 0 && !mapping.getRegistry().containsKey(mapping.getKey())) {
                        mapping.warn();
                    }
                }
            }
        }
    """.trimIndent() + "\n"

    private fun write(text: String, path: String = "src/main/java/orchard/MappingAudit.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun checkFile(text: String, expected: String? = null) {
        val file = write(text)
        val preview = pass.analyze(root)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertEquals(if (expected == null) 1 else 0, preview.skipped.size, text)
        assertEquals(if (expected == null) 0 else 1, preview.changeCount, text)
        assertEquals(expected ?: text, Files.readString(file))
    }

    @Test fun ordinaryRouteMigratesAllThreeReadsAsOneSubscriber() {
        val file = write(before)
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(route, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(before, Files.readString(file))
        val applied = MigrationEngine.run(root, context, options)
        for (result in listOf(preview, applied)) {
            assertEquals(0, result.totalErrors)
            assertEquals(0, result.totalSkipped)
            assertEquals(1, result.totalChanges)
            val change = result.passResults.flatMap { it.changes }.single()
            assertEquals("forge-keyed-missing-mappings", change.ruleId)
            assertEquals(12, change.line)
        }
        assertEquals(after, Files.readString(file))
        val again = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, again.totalChanges + again.totalSkipped + again.totalErrors)
    }

    @Test fun existingBlockAndEntityKeysKeepTheirPayloads() {
        for ((name, qualified, key) in listOf(
            Triple("Block", "net.minecraft.world.level.block.Block", "BLOCKS"),
            Triple("EntityType<?>", "net.minecraft.world.entity.EntityType", "ENTITY_TYPES")
        )) {
            fun variant(text: String) = text.replace("import net.minecraft.world.item.Item;", "import " + qualified + ";")
                .replace("<Item>", "<" + name + ">").replace("Keys.ITEMS", "Keys." + key)
            checkFile(variant(before), variant(after))
        }
    }

    @Test fun eitherFieldCanBeReadAloneWithoutReorderingTheAction() {
        val from = "mapping.id >= 0 && !mapping.registry.containsKey(mapping.key)"
        val to = "mapping.getId() >= 0 && !mapping.getRegistry().containsKey(mapping.getKey())"
        checkFile(before.replace(from, "(mapping.id) > 2"), after.replace(to, "(mapping.getId()) > 2"))
        checkFile(before.replace(from, "mapping.registry != null"), after.replace(to, "mapping.getRegistry() != null"))
    }

    @Test fun triviaAndUnrelatedFieldsRemainByteExact() {
        fun decorated(text: String) = text.replace("mapping.", "entry.")
            .replace(" mapping :", " entry :")
            .replace("entry.id", "entry /* old id */ .id")
            .replace("entry.getId()", "entry /* old id */ .getId()")
            .replace("entry.warn();", "entry.warn(); // mapping.id mapping.registry")
            .replace("class MappingAudit {", "class MappingAudit {\n    static int id;\n    static int unrelated() { return MappingAudit.id; }")
            .replace("\n", "\r\n")
        checkFile(decorated(before), decorated(after))
    }

    @Test fun noNamespaceGuessAndNoInferredLocal() {
        for (method in listOf("getMappings()", "getMappings(\"orchard\")"))
            checkFile(before.replace("getAllMappings()", method))
        checkFile(before.replace("RegistryEvent.MissingMappings.Mapping<Item>", "var"))
        checkFile(before.replace("Mapping<Item> mapping", "Mapping<?> mapping"))
        checkFile(before.replace("mapping.warn();", "Object escaped = mapping;"))
    }

    @Test fun subscriberAndNativeImportsMustBeExact() {
        checkFile(before.replace("Bus.FORGE", "Bus.MOD"))
        checkFile(before.replace("public static void", "public void"))
        checkFile(before.replace("class MappingAudit", "class MappingAudit extends Parent"))
        checkFile(before.replace("net.minecraftforge.fml.common.Mod;", "other.Mod;"))
        checkFile(before.replace("net.minecraft.world.item.Item;", "other.Item;"))
        checkFile(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGH)"))
    }

    @Test fun ordinaryDeliveryNeedsAnExistingTrueLiteralForEveryRegistry() {
        val subscribed = "@SubscribeEvent(receiveCanceled = true)"
        for (name in listOf("Item", "Block", "EntityType<?>")) {
            val payload = when (name) {
                "Item" -> "net.minecraft.world.item.Item"
                "Block" -> "net.minecraft.world.level.block.Block"
                else -> "net.minecraft.world.entity.EntityType"
            }
            val source = before.replace("net.minecraft.world.item.Item", payload).replace("<Item>", "<" + name + ">")
            for (listener in listOf("@SubscribeEvent", "@SubscribeEvent()", "@SubscribeEvent(receiveCanceled = false)",
                "@SubscribeEvent(receiveCanceled = !false)", "@SubscribeEvent(receiveCanceled = true, priority = net.minecraftforge.eventbus.api.EventPriority.HIGH)")) {
                val input = source.replace(subscribed, listener)
                checkFile(input)
                assertEquals(listOf("src/main/java/orchard/MappingAudit.java: unverified canceled-event delivery for " +
                    "RegistryEvent.MissingMappings; subscribers unchanged"), pass.analyze(root).skipped)
            }
        }
    }

    @Test fun oneDefaultListenerKeepsTheEntireFileIncludingActionOnlyHandlers() {
        val action = before.replace("mapping.id >= 0 && !mapping.registry.containsKey(mapping.key)", "true")
        val afterAction = after.replace("mapping.getId() >= 0 && !mapping.getRegistry().containsKey(mapping.getKey())", "true")
        checkFile(action, afterAction)
        val marker = action.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent")
        checkFile(marker)
        val second = marker.substringAfter("public final class MappingAudit {").substringBeforeLast("}")
            .replace("void missing(", "void second(")
        checkFile(before.substringBeforeLast("}") + second + "}\n")
        checkFile(action.replace("class MappingAudit", "class MappingAudit extends Parent"))
    }

    @Test fun onlyDirectReadsInTheCurrentExecutable() {
        for (statement in listOf(
            "mapping.id++;", "(mapping.registry) = null;", "++(mapping.id);",
            "java.util.function.IntSupplier later = () -> mapping.id;",
            "Object later = new Object() { int read() { return mapping.id; } };",
            "class Later { int read() { return mapping.id; } }"
        )) checkFile(before.replace("mapping.warn();", statement))
    }

    @Test fun anUnprovenSecondHandlerPreventsPartialMigration() {
        val other = before.substringAfter("public final class MappingAudit {").substringBeforeLast("}")
            .replace("void missing(", "void second(").replace("getAllMappings()", "getMappings()")
        checkFile(before.substringBeforeLast("}") + other + "}\n")
    }

    @Test fun generatedOwnersAndIncompleteCensusesKeepTheWholeFile() {
        val file = "src/generated/java/claim/Declaration.java"
        for (qualified in listOf(
            "net.minecraft.world.item.Item", "net.minecraftforge.event.RegistryEvent",
            "net.minecraftforge.registries.MissingMappingsEvent", "net.minecraftforge.registries.ForgeRegistries",
            "net.minecraftforge.eventbus.api.SubscribeEvent", "net.minecraftforge.fml.common.Mod",
            "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.eventbus.api.GenericEvent",
            "net.minecraftforge.eventbus.api.IGenericEvent", "net.minecraftforge.fml.event.IModBusEvent"
        )) {
            val declaration = "package " + qualified.substringBeforeLast('.') +
                "; class " + qualified.substringAfterLast('.') + " {}"
            write(declaration, file)
            checkFile(before)
        }
        write("package claim; class Incomplete {", file)
        checkFile(before)
    }

    @Test fun unrelatedNamesDoNotPreventMigration() {
        write("package other; class Item {} class RegistryEvent {} class MissingMappingsEvent {}",
            "src/generated/java/other/Types.java")
        checkFile(before, after)
    }
}
