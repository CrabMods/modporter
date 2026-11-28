package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612AnimalVariantsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }
    private fun apply(root: Path, api: Path, widenings: Neo2612AccessWidenings): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver(); val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, widenings = widenings).apply(root)
    }
    private fun fixture(label: String): Pair<Path, Path> {
        val root = temp.resolve(label).createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        put(api, "net/minecraft/world/entity/animal/Fox.java", fox(false))
        put(api, "net/minecraft/world/entity/animal/Rabbit.java", rabbit(false))
        return root to api
    }

    @Test fun `fox constants nested types static imports and class literals retain enum data in executable printed source`() {
        val (root, api) = fixture("fox")
        val original = """
            package example;
            import net.minecraft.world.entity.animal.Fox;
            import static net.minecraft.world.entity.animal.Fox.Type.SNOW;
            public class Foxes {
                public static String run(){
                    Fox.Type red=Fox.Type.RED;
                    return red.name()+":"+red.ordinal()+":"+red.getId()+":"+red.getSerializedName()+":"+
                        (new Fox().getVariant()==Fox.Type.SNOW)+":"+(SNOW==Fox.Type.SNOW)+":"+Fox.Type.class.getSimpleName();
                }
            }
        """.trimIndent()
        val path = put(root, "src/main/java/example/Foxes.java", original)
        val result = apply(root, api, Neo2612AccessWidenings())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = path.readText()
        assertFalse(printed.contains("Fox.Type"), printed)
        assertTrue(printed.contains("Fox.Variant.SNOW"), printed)
        val old = execute("fox-old", original, mapOf("net/minecraft/world/entity/animal/Fox.java" to fox(false)), "example.Foxes")
        val target = execute("fox-target", printed, mapOf("net/minecraft/world/entity/animal/fox/Fox.java" to fox(true)), "example.Foxes")
        assertEquals("RED:0:0:red:true:true:Type", old)
        assertEquals(old.replace(":Type", ":Variant"), target)
    }

    @Test fun `rabbit source calls references and overrides request only the private native setter widening`() {
        val (root, api) = fixture("rabbit")
        val original = """
            package example;
            import net.minecraft.world.entity.animal.Rabbit;
            public class Rabbits extends Rabbit {
                @Override public void setVariant(Rabbit.Variant value){super.setVariant(value);}
                static void set(Rabbit rabbit){rabbit.setVariant(Rabbit.Variant.BROWN);}
                static java.util.function.Consumer<Rabbit.Variant> reference(Rabbit rabbit){return rabbit::setVariant;}
            }
        """.trimIndent()
        val path = put(root, "src/main/java/example/Rabbits.java", original)
        val widenings = Neo2612AccessWidenings(); val result = apply(root, api, widenings)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(path.readText().contains("rabbit::setVariant"), path.readText())
        assertTrue(path.readText().contains("super.setVariant(value)"), path.readText())
        assertEquals(listOf("public net.minecraft.world.entity.animal.rabbit.Rabbit setVariant(Lnet/minecraft/world/entity/animal/rabbit/Rabbit\$Variant;)V"), widenings.entries(root).map { it.line })
        assertTrue(result.notes.any { it.text.contains("21eaea25312350015eae814447a66f00a5b8d3206a94483aa28ff87fcfc34dbd") })
    }

    @Test fun `unrelated values remain unchanged and enum value receivers or target package shadowing refuse atomically`() {
        val (root, api) = fixture("unrelated")
        val other = "package example; class Other {static final int SNOW=1;int get(){return Other.SNOW;}}"
        val file = put(root, "src/main/java/example/Other.java", other)
        assertTrue(apply(root, api, Neo2612AccessWidenings()).errors.isEmpty()); assertEquals(other, file.readText())
        for ((label, body) in listOf(
            "value" to "Fox.Type value(){return Fox.Type.RED;} Object read(){return value().SNOW;}",
            "shadow" to "Object read(Object net){return Fox.Type.SNOW;}"
        )) {
            val (bad, badApi) = fixture(label)
            val original = "package example;import net.minecraft.world.entity.animal.Fox;class Bad {$body}"
            val path = put(bad, "src/main/java/example/Bad.java", original)
            val result = apply(bad, badApi, Neo2612AccessWidenings())
            assertTrue(result.errors.any { it.contains(if(label=="value")"through a value" else "shadowed") }, result.errors.joinToString())
            assertEquals(original, path.readText())
        }
    }

    private fun execute(label: String, source: String, api: Map<String, String>, type: String): String {
        val root = temp.resolve(label).createDirectories(); val sources = api.map { (p, text) -> put(root, p, text).toString() } +
            put(root, "${type.replace('.', '/')}.java", source).toString()
        val classes = root.resolve("classes").createDirectories(); val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-proc:none", "-d", classes.toString()) + sources).toTypedArray()), diagnostics.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass(type).getMethod("run").invoke(null) as String }
    }
    private fun fox(target: Boolean): String {
        val pkg = if(target)"net.minecraft.world.entity.animal.fox" else "net.minecraft.world.entity.animal"
        val kind = if(target)"Variant" else "Type"
        return """
            package $pkg;
            public class Fox {public $kind getVariant(){return $kind.SNOW;}
                public enum $kind {RED(0,"red"),SNOW(1,"snow");private final int id;private final String name;
                    $kind(int i,String n){id=i;name=n;} public int getId(){return id;} public String getSerializedName(){return name;}}
            }
        """
    }
    private fun rabbit(target: Boolean): String {
        val pkg = if(target)"net.minecraft.world.entity.animal.rabbit" else "net.minecraft.world.entity.animal"
        return "package $pkg; public class Rabbit {public enum Variant {BROWN} public void setVariant(Variant value){}}"
    }
}
