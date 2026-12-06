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
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ProjectileConstructorsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private val original = """
        package example;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
        import net.minecraft.world.level.Level;
        public class Pebble extends ThrowableItemProjectile {
            public Pebble(EntityType<? extends ThrowableItemProjectile> type,Level level){super(type,level);probe.Trace.add("child");}
            public Pebble(EntityType<? extends ThrowableItemProjectile> type,double x,double y,double z,Level level){super(type,x,y,z,level);probe.Trace.add("child");}
            public Pebble(EntityType<? extends ThrowableItemProjectile> type,LivingEntity owner,Level level){super(type,owner,level);probe.Trace.add("child");}
            @Override public void setItem(String item){probe.Trace.add("unexpected-set-item");super.setItem(item);}
        }
    """.trimIndent()

    private fun apply(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }

    @Test fun `printed migrated subclasses retain constructor argument order virtual initialization and default stack without setItem`() {
        val root = temp.resolve("project").createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api"); files(false).forEach { (path, source) -> put(api, path, source) }
        val source = put(root, "src/main/java/example/Pebble.java", original)
        val result = apply(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = source.readText()
        assertTrue(printed.contains("extends com.modporter.generated.example.v2612.entity.LegacyThrowableItemProjectile"), printed)
        assertTrue(printed.contains("EntityType<? extends net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile>"), printed)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyThrowableItemProjectile.java").readText()
        val before = execute("old", false, original, null)
        val after = execute("new", true, printed, helper)
        assertEquals(before, after)
        assertTrue(after.contains("type,owner,level,x,y,z,stack,base,pos:2.0:3.899999998509884:6.0,owner-set,child"), after)
        assertTrue(after.endsWith("null:type,owner,level"), after)
        assertFalse(after.contains("unexpected-set-item"), after)
    }

    @Test fun `unhandled anonymous old-arity construction refuses without partial writes`() {
        val root = temp.resolve("anonymous").createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("anonymous-api"); files(false).forEach { (path, text) -> put(api, path, text) }
        val text = """
            package example;
            class Factory {Object make(net.minecraft.world.entity.EntityType type, net.minecraft.world.entity.LivingEntity owner,
                net.minecraft.world.level.Level level){return new net.minecraft.world.entity.projectile.ThrowableItemProjectile(type,owner,level){};}}
        """.trimIndent()
        val source = put(root, "src/main/java/example/Factory.java", text)
        val result = apply(root, api)
        assertTrue(result.errors.any { "legacy item-projectile construction" in it }, result.errors.joinToString())
        assertEquals(text, source.readText())
    }

    private fun execute(name: String, target: Boolean, source: String, helper: String?): String {
        val root = temp.resolve(name).createDirectories(); val sources = files(target).toMutableMap()
        sources["example/Pebble.java"] = source
        if (helper != null) sources["com/modporter/generated/example/v2612/entity/LegacyThrowableItemProjectile.java"] = helper
        val paths = sources.map { (path, text) -> put(root, path, text).toString() }
        val classes = root.resolve("classes").createDirectories(); val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), diagnostics.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
    }

    private fun files(target: Boolean): Map<String, String> = buildMap {
        put("probe/Trace.java", "package probe; public class Trace {public static final java.util.List<String> values=new java.util.ArrayList<>(); public static void add(String value){values.add(value);}}")
        put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put("net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T> {}")
        put("net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity {public double getX(){probe.Trace.add("x");return 2;} public double getEyeY(){probe.Trace.add("y");return 4;} public double getZ(){probe.Trace.add("z");return 6;}}
        """)
        val pkg = if (target) "net.minecraft.world.entity.projectile.throwableitemprojectile" else "net.minecraft.world.entity.projectile"
        val removed = if (target) "" else """
            public ThrowableItemProjectile(EntityType<? extends ThrowableItemProjectile> type,double x,double y,double z,Level level){this(type,level);setPos(x,y,z);}
            public ThrowableItemProjectile(EntityType<? extends ThrowableItemProjectile> type,LivingEntity owner,Level level){this(type,owner.getX(),owner.getEyeY()-0.1F,owner.getZ(),level);setOwner(owner);}
        """
        put("${pkg.replace('.', '/')}/ThrowableItemProjectile.java", """
            package $pkg;
            import net.minecraft.world.entity.*; import net.minecraft.world.level.Level;
            public abstract class ThrowableItemProjectile {
                public String item=init(); private String init(){probe.Trace.add("stack");return "default";}
                public ThrowableItemProjectile(EntityType<? extends ThrowableItemProjectile> type,Level level){probe.Trace.add("base");}
                $removed
                public void setPos(double x,double y,double z){probe.Trace.add("pos:"+x+":"+y+":"+z);}
                public void setOwner(LivingEntity owner){probe.Trace.add("owner-set");}
                public void setItem(String value){item=value;}
            }
        """)
        put("probe/Driver.java", """
            package probe;
            import net.minecraft.world.entity.*; import net.minecraft.world.level.Level;
            public class Driver {
                static EntityType type(){Trace.add("type");return new EntityType();}
                static LivingEntity owner(boolean absent){Trace.add("owner");return absent?null:new LivingEntity();}
                static Level level(){Trace.add("level");return new Level();}
                static double coord(int v){Trace.add("coord"+v);return v;}
                public static String run(){
                    Trace.values.clear();new example.Pebble(type(),level());String out=String.join(",",Trace.values);
                    Trace.values.clear();new example.Pebble(type(),coord(1),coord(2),coord(3),level());out+="|"+String.join(",",Trace.values);
                    Trace.values.clear();new example.Pebble(type(),owner(false),level());out+="|"+String.join(",",Trace.values);
                    Trace.values.clear();try{new example.Pebble(type(),owner(true),level());throw new AssertionError();}catch(NullPointerException expected){}
                    return out+"|null:"+String.join(",",Trace.values);
                }
            }
        """)
    }
}
