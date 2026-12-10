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
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

/** Package moves reach every printed position of a type, including class literals inside annotation values. */
class Neo2612TypeMoveContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    @Test fun `a moved type in a mixin target class literal is printed with its target package`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/entity/npc/Villager.java", "package net.minecraft.world.entity.npc; public class Villager {}")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }")
        put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }")
        val file = put(source, "src/main/java/example/mixin/VillagerInvoker.java", """
            package example.mixin;

            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;

            import net.minecraft.world.entity.npc.Villager;

            @Mixin(value = Villager.class)
            public interface VillagerInvoker {
                @Invoker(value = "hungry")
                public boolean hungryInvoker();
                static Class<?> type() { return Villager.class; }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("import net.minecraft.world.entity.npc.Villager;"), output)
        assertTrue(Regex("""@Mixin\(value = (net\.minecraft\.world\.entity\.npc\.villager\.)?Villager\.class\)""").containsMatchIn(output), output)
        assertTrue(output.contains("net.minecraft.world.entity.npc.villager.Villager"), output)
        // A class literal outside an annotation is printed with the moved type as well.
        assertTrue(Regex("""return (net\.minecraft\.world\.entity\.npc\.villager\.)?Villager\.class;""").containsMatchIn(output), output)
    }

    @Test fun `record accessors and the registry key identifier take their target names`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/core/Rotations.java", "package net.minecraft.core; public class Rotations { public float getX() { return 0; } public float getY() { return 0; } public float getZ() { return 0; } }")
        // Authlib 6.0.54 getName and 7.0.63 record name both compile to aload_0; getfield name:String; areturn.
        // Source GameProfile.class sha256 b7290c63605940fc71e0d0c6155d572f9b1879d271b9ab20e52f88bd3f9b04e7;
        // target GameProfile.class sha256 34d29b4d4ee465a90a18ab7662f83e90d753cbfab617f818310b5e740ef644f4.
        put(api, "com/mojang/authlib/GameProfile.java", "package com.mojang.authlib; public class GameProfile {public String getName(){return null;}}")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation { public String getPath() { return null; } }")
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public class ResourceKey<T> { public ResourceLocation location() { return null; } }")
        val file = put(source, "src/main/java/example/Poses.java", """
            package example;
            import net.minecraft.core.Rotations;
            import net.minecraft.resources.ResourceKey;
            class Poses {
                float sum(Rotations pose) { return pose.getX() + pose.getY() + pose.getZ(); }
                String path(ResourceKey<?> key) { return key.location().getPath(); }
                String playerName(com.mojang.authlib.GameProfile profile) { return profile.getName(); }
                java.util.function.Supplier<String> playerNameGetter(com.mojang.authlib.GameProfile profile) { return profile::getName; }
                String getName() { return "own"; }
                String ownName() { return getName(); }
                float location() { return 0; }
                float own() { return location(); }
                double unknown() { return Missing.POS.getX(); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("pose.x() + pose.y() + pose.z()"), output)
        assertTrue(output.contains("key.identifier().getPath()"), output)
        assertTrue(output.contains("return profile.name();"), output)
        assertTrue(output.contains("return profile::name;"), output)
        assertTrue(output.contains("String ownName() { return getName(); }"), output)
        // A project method of the same name is not the registry key's accessor.
        assertTrue(output.contains("float own() { return location(); }"), output)
        // An untypable receiver is left alone: no 26.1.2 owner keeps getX(), so a missed rename cannot compile silently.
        assertTrue(output.contains("return Missing.POS.getX();"), output)
    }

    @Test fun `package moves retain pattern bindings wildcard types and one operand evaluation in printed executable source`() {
        val root = temp.resolve("patterns").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("patterns-api")
        val moved = mapOf(
            "net.minecraft.world.entity.monster.Zombie" to "net.minecraft.world.entity.monster.zombie.Zombie",
            "net.minecraft.world.entity.monster.WitherSkeleton" to "net.minecraft.world.entity.monster.skeleton.WitherSkeleton",
            "net.minecraft.world.entity.projectile.ThrownTrident" to "net.minecraft.world.entity.projectile.arrow.ThrownTrident")
        fun stub(type: String) = "package ${type.substringBeforeLast('.')}; public class ${type.substringAfterLast('.')} {public int value(){return 7;}}"
        moved.keys.forEach { type -> put(api, type.replace('.', '/') + ".java", stub(type)) }
        val original = """
            package example;
            import net.minecraft.world.entity.monster.*;
            public class Patterns {
                static int calls;
                static Object operand(Object value){calls++;return value;}
                static int zombie(Object value){return operand(value) instanceof Zombie zombie && zombie.value()==7 ? 1 : 0;}
                static boolean skeleton(Object value){return value instanceof WitherSkeleton;}
                static boolean trident(Object value){return value instanceof net.minecraft.world.entity.projectile.ThrownTrident trident && trident.value()==7;}
                public static int run(Object zombie,Object skeleton,Object trident){calls=0;return zombie(zombie)*1000 + (skeleton(skeleton)?100:0) + (trident(trident)?10:0) + calls;}
            }
        """.trimIndent()
        val file = put(root, "src/main/java/example/Patterns.java", original)
        val shadow = put(root, "src/main/java/shadow/Checks.java", """
            package shadow;
            import net.minecraft.world.entity.monster.*;
            class Checks {boolean check(Object value){return value instanceof Zombie zombie;}}
            class Zombie {}
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = file.readText()
        assertTrue(printed.contains("instanceof net.minecraft.world.entity.monster.zombie.Zombie zombie"), printed)
        assertTrue(printed.contains("instanceof net.minecraft.world.entity.monster.skeleton.WitherSkeleton"), printed)
        assertTrue(printed.contains("instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident trident"), printed)
        assertTrue(shadow.readText().contains("instanceof Zombie zombie"), shadow.readText())
        fun execute(label: String, text: String, target: Boolean): Int {
            val folder = temp.resolve(label).createDirectories()
            val types = if (target) moved.values.toList() else moved.keys.toList()
            val sources = types.map { type -> put(folder, type.replace('.', '/') + ".java", stub(type)).toString() } +
                put(folder, "net/minecraft/world/entity/monster/Marker.java", "package net.minecraft.world.entity.monster; class Marker {}").toString() +
                put(folder, "example/Patterns.java", text).toString()
            val classes = folder.resolve("classes").createDirectories()
            val diagnostics = java.io.ByteArrayOutputStream()
            assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
                *(listOf("-proc:none", "-d", classes.toString()) + sources).toTypedArray()), diagnostics.toString())
            return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
                val values = types.map { loader.loadClass(it).getConstructor().newInstance() }
                loader.loadClass("example.Patterns").getMethod("run", Any::class.java, Any::class.java, Any::class.java)
                    .invoke(null, *values.toTypedArray()) as Int
            }
        }
        assertEquals(1111, execute("patterns-source-run", original, false))
        assertEquals(1111, execute("patterns-target-run", printed, true))
    }

    @Test fun `a pattern whose runtime type needs a separate contract refuses before changing source or imports`() {
        val root = temp.resolve("renamed-pattern").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("renamed-pattern-api")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        val original = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            class Check {boolean check(Object value){return value instanceof ResourceLocation id;}}
        """.trimIndent()
        val file = put(root, "src/main/java/example/Check.java", original)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.any { "separate runtime identity contract" in it }, result.errors.joinToString())
        assertEquals(original, file.readText())
    }

    @Test fun `a complete nested type move owns its pattern scope before the outer class rename`() {
        val root = temp.resolve("nested-pattern").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("nested-pattern-api")
        put(api, "net/minecraft/world/entity/vehicle/Boat.java", "package net.minecraft.world.entity.vehicle; public class Boat {public enum Status {IN_WATER}}")
        val file = put(root, "src/main/java/example/StatusCheck.java", """
            package example;
            import net.minecraft.world.entity.vehicle.Boat;
            public class StatusCheck {public boolean check(Object value){return value instanceof Boat.Status status && status != null;}}
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = file.readText()
        assertTrue(printed.contains("instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat.Status status"), printed)
        val target = temp.resolve("nested-pattern-target").createDirectories()
        val stub = put(target, "net/minecraft/world/entity/vehicle/boat/AbstractBoat.java", "package net.minecraft.world.entity.vehicle.boat; public class AbstractBoat {public enum Status {IN_WATER}}")
        val classes = target.resolve("classes").createDirectories(); val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            "-proc:none", "-d", classes.toString(), stub.toString(), file.toString()), diagnostics.toString())
    }
}
