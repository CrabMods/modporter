package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** Compile the complete initializer against the two different Products arities. */
internal class LootCodecFixture(private val root: Path) {
    val solver = CombinedTypeSolver()
    val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
    val source = """
        package example;
        import net.neoforged.neoforge.common.loot.LootModifier;
        import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
        import com.mojang.serialization.MapCodec;
        import com.mojang.serialization.codecs.RecordCodecBuilder;
        class Extra extends LootModifier {
            static final MapCodec<Extra> CODEC = RecordCodecBuilder.mapCodec(i ->
                codecStart(i).apply(i, Extra::new));
            Extra(LootItemCondition[] tests, int rank) { super(tests, rank); }
        }
    """.trimIndent()

    private fun sdk(target: Boolean): Path {
        val dir = root.resolve(if (target) "target-sdk" else "source-sdk")
        fun stub(pkg: String, name: String, code: String) {
            val path = dir.resolve(pkg.replace('.', '/')).createDirectories().resolve("$name.java")
            path.writeText("package $pkg;\n" + code.trimIndent())
        }
        val serial = "com.mojang.serialization"
        val kinds = "com.mojang.datafixers.kinds"
        val condition = "net.minecraft.world.level.storage.loot.predicates"
        stub(condition, "LootItemCondition", "public interface LootItemCondition {}")
        stub("net.minecraft.resources", "Identifier", "public class Identifier {}")
        stub("other", "RecordCodecBuilder", "public class RecordCodecBuilder<O,F> {}")
        stub("other", "LootModifier", "public class LootModifier {}")
        stub(kinds, "App", "public interface App<F,A> {}")
        stub(kinds, "Applicative", "public interface Applicative<F,M> {}")
        stub("com.mojang.datafixers", "Products", """
            import $kinds.*;
            import java.util.function.*;
            public interface Products {
                interface P1<F,A> {
                    <B> P2<F,A,B> and(App<F,B> b);
                    <R> App<F,R> apply(Applicative<F,?> i, Function<A,R> f);
                }
                interface P2<F,A,B> {
                    <R> App<F,R> apply(Applicative<F,?> i, BiFunction<A,B,R> f);
                }
            }
        """)
        stub("$serial.codecs", "RecordCodecBuilder", """
            import $kinds.*;
            import $serial.MapCodec;
            import java.util.function.Function;
            public final class RecordCodecBuilder<O,F> implements App<RecordCodecBuilder.Mu<O>,F> {
                public static final class Mu<O> {}
                public static final class Instance<O> implements Applicative<Mu<O>,Object> {}
                public static <O> MapCodec<O> mapCodec(Function<Instance<O>,? extends App<Mu<O>,O>> f) { return null; }
            }
        """)
        stub(serial, "Codec", """
            public interface Codec<A> {
                static Codec<Integer> intRange(int min, int max) { return null; }
                MapCodec<A> optionalFieldOf(String name, A defaultValue);
            }
        """)
        stub(serial, "MapCodec", """
            import $serial.codecs.RecordCodecBuilder;
            import java.util.function.Function;
            public abstract class MapCodec<A> {
                public abstract <O> RecordCodecBuilder<O,A> forGetter(Function<O,A> getter);
            }
        """)
        val params = if (target) "LootItemCondition[] tests" else "LootItemCondition[] tests, int priority"
        val product = if (target) "P1<Mu<T>,LootItemCondition[]>" else "P2<Mu<T>,LootItemCondition[],Integer>"
        stub("net.neoforged.neoforge.common.loot", "LootModifier", """
            import com.mojang.datafixers.Products;
            import $serial.codecs.RecordCodecBuilder.*;
            import $condition.LootItemCondition;
            public abstract class LootModifier {
                protected LootModifier($params) {}
                protected static <T extends LootModifier> Products.$product codecStart(Instance<T> i) { return null; }
            }
        """)
        return dir
    }

    private val original = sdk(false)
    private val destination = sdk(true)

    init {
        solver.add(JavaParserTypeSolver(original, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java").createDirectories(), config))
        solver.add(ReflectionTypeSolver())
    }

    fun compiles(text: String, target: Boolean): Boolean {
        val dir = if (target) destination else original
        val out = Files.createTempDirectory(root, "attribution")
        val file = out.resolve("Extra.java")
        file.writeText(text)
        val files = Files.walk(dir).use { paths -> paths.filter { it.toString().endsWith(".java") }.toList() }
        val args = listOf("-proc:none", "-d", out.toString(), file.toString()) + files.map(Path::toString)
        val errors = ByteArrayOutputStream()
        val result = ToolProvider.getSystemJavaCompiler().run(null, null, errors, *args.toTypedArray())
        if (result != 0) println(errors)
        return result == 0
    }
}
