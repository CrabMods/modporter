package com.modporter.rules

import com.github.javaparser.JavaParser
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

class Neo2612BatchA21ContractsTest {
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

    @Test fun `batch A21 migrates VillagerMetaDataSection, MetadataSectionSerializer, and EventHooks canEntityGrief without SafeTypeRewriter NPE`() {
        val project = temp.resolve("proj-a21").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/VillagerLayer.java", """
            package example;
            import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
            import net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection;
            public class VillagerLayer {
                private final Object2ObjectMap<String, VillagerMetaDataSection.Hat> cache = null;
                public VillagerMetaDataSection.Hat read(VillagerMetaDataSection section) {
                    var fn = (java.util.function.Function<VillagerMetaDataSection, VillagerMetaDataSection.Hat>) VillagerMetaDataSection::getHat;
                    Object s = VillagerMetaDataSection.SERIALIZER;
                    return fn.apply(section);
                }
            }
        """)
        put(project, "src/main/java/example/CustomPack.java", """
            package example;
            import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
            public class CustomPack {
                public <T> T getMetadataSection(MetadataSectionSerializer<T> deserializer) {
                    return deserializer.getMetadataSectionName().equals("pack") ? null : null;
                }
            }
        """)
        put(project, "src/main/java/example/GriefCheck.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.EventHooks;
            public class GriefCheck {
                static boolean canDestroy(Level level, ServerLevel sl, Entity e) {
                    return EventHooks.canEntityGrief(level, e) && EventHooks.canEntityGrief(sl, e);
                }
            }
        """)

        runPass(project, mapOf(
            "it/unimi/dsi/fastutil/objects/Object2ObjectMap.java" to "package it.unimi.dsi.fastutil.objects; public interface Object2ObjectMap<K, V> {}",
            "net/minecraft/client/resources/metadata/animation/VillagerMetaDataSection.java" to """
                package net.minecraft.client.resources.metadata.animation;
                public class VillagerMetaDataSection {
                    public static final Object SERIALIZER = null;
                    public enum Hat { NONE }
                    public Hat getHat() { return Hat.NONE; }
                }
            """,
            "net/minecraft/server/packs/metadata/MetadataSectionSerializer.java" to """
                package net.minecraft.server.packs.metadata;
                public interface MetadataSectionSerializer<T> { String getMetadataSectionName(); }
            """,
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/neoforged/neoforge/event/EventHooks.java" to "package net.neoforged.neoforge.event; public class EventHooks { public static boolean canEntityGrief(net.minecraft.world.level.Level l, net.minecraft.world.entity.Entity e) { return true; } }"
        ))

        val layer = project.resolve("src/main/java/example/VillagerLayer.java").readText()
        assertTrue(layer.contains("VillagerMetadataSection.Hat"), layer)
        assertTrue(layer.contains("VillagerMetadataSection::hat"), layer)
        assertTrue(layer.contains("VillagerMetadataSection.TYPE"), layer)

        val pack = project.resolve("src/main/java/example/CustomPack.java").readText()
        assertTrue(pack.contains("MetadataSectionType<T> deserializer"), pack)
        assertTrue(pack.contains("deserializer.name()"), pack)

        val grief = project.resolve("src/main/java/example/GriefCheck.java").readText()
        assertTrue(grief.contains("LegacyServerCompat.canEntityGrief(level, e)"), grief)
        assertTrue(grief.contains("EventHooks.canEntityGrief(sl, e)"), grief)

        val compat = project.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerCompat.java").readText()
        assertTrue(compat.contains("public static boolean canEntityGrief(Level level, @Nullable Entity entity)"), compat)
    }

    @Test fun `type parameter upper bound with migrated type rewrites cleanly under LexicalPreservingPrinter`() {
        val project = temp.resolve("proj-type-param-bound").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/WeightedHelper.java", """
            package example;
            import java.util.Collection;
            import net.minecraft.util.random.WeightedEntry;
            public class WeightedHelper {
                public static <T extends WeightedEntry> T pick(Collection<T> entries) {
                    return entries.iterator().next();
                }
            }
        """)
        runPass(project, mapOf(
            "net/minecraft/util/random/WeightedEntry.java" to "package net.minecraft.util.random; public interface WeightedEntry { }"
        ))
        val out = project.resolve("src/main/java/example/WeightedHelper.java").readText()
        assertTrue(out.contains("WeightedHelper") && out.contains("Collection<T> entries"), out)
    }

    @Test fun `platform class loader solver handles HttpHandler and unresolved interface in Neo2612NotifySounds`() {
        val project = temp.resolve("proj-http-handler").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/ServerEndpoint.java", """
            package example;
            import com.sun.net.httpserver.HttpExchange;
            import com.sun.net.httpserver.HttpHandler;
            public class ServerEndpoint implements HttpHandler, missing.external.MissingMarker {
                @Override public void handle(HttpExchange exchange) {}
            }
        """)
        val stubs = temp.resolve("stubs-http").createDirectories()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        solver.add(ClassLoaderTypeSolver(ClassLoader.getPlatformClassLoader()))
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }
}
