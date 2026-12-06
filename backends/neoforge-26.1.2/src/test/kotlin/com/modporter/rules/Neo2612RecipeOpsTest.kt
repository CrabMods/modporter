package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeOps
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeOpsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories();it.writeText(value.trimIndent()) }

    @Test fun `map codec methods and stream lambdas retain source operations with nested registry context`() {
        val root=temp.resolve("project").createDirectories();put(root,"gradle.properties","mod_id=example\n")
        val api=temp.resolve("api")
        mapOf(
            "com/mojang/serialization/DynamicOps.java" to "package com.mojang.serialization; public interface DynamicOps<T> {}",
            "com/mojang/serialization/JsonOps.java" to "package com.mojang.serialization; public class JsonOps implements DynamicOps<Object> { public static final JsonOps INSTANCE=new JsonOps(); }",
            "com/mojang/serialization/DataResult.java" to "package com.mojang.serialization; public class DataResult<T> {}",
            "com/mojang/serialization/RecordBuilder.java" to "package com.mojang.serialization; public class RecordBuilder<T> {}",
            "com/mojang/serialization/MapLike.java" to "package com.mojang.serialization; public interface MapLike<T> {}",
            "com/mojang/serialization/Codec.java" to """
                package com.mojang.serialization;
                public interface Codec<T> {
                    default <O> DataResult<O> encodeStart(DynamicOps<O> ops,T value){return null;}
                    default <O> DataResult<T> parse(DynamicOps<O> ops,O value){return null;}
                }
            """,
            "com/mojang/serialization/MapCodec.java" to """
                package com.mojang.serialization;
                public abstract class MapCodec<T> {
                    public abstract <O> RecordBuilder<O> encode(T value,DynamicOps<O> ops,RecordBuilder<O> prefix);
                    public abstract <O> DataResult<T> decode(DynamicOps<O> ops,MapLike<O> input);
                }
            """,
            "net/minecraft/network/RegistryFriendlyByteBuf.java" to "package net.minecraft.network; public class RegistryFriendlyByteBuf {}",
            "net/minecraft/network/codec/StreamCodec.java" to """
                package net.minecraft.network.codec;
                public interface StreamCodec<B,T> { static <B,T> StreamCodec<B,T> of(java.util.function.BiConsumer<B,T> encoder,java.util.function.Function<B,T> decoder){return null;} }
            """
        ).forEach { (path,value)->put(api,path,value) }
        val file=put(root,"src/main/java/example/Ser.java","""
            package example;
            import com.mojang.serialization.*;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            class Ser {
                static Codec<Object> CODEC;
                MapCodec<Object> codec() { return new MapCodec<>() {
                    public <O> RecordBuilder<O> encode(Object value,DynamicOps<O> ops,RecordBuilder<O> prefix) {
                        CODEC.encodeStart(JsonOps.INSTANCE,value);return prefix;
                    }
                    public <O> DataResult<Object> decode(DynamicOps<O> ops,MapLike<O> input) { return CODEC.parse(JsonOps.INSTANCE,null); }
                }; }
                StreamCodec<RegistryFriendlyByteBuf,Object> stream() {
                    return StreamCodec.of((buf,value)->CODEC.encodeStart(JsonOps.INSTANCE,value),buf->CODEC.parse(JsonOps.INSTANCE,null));
                }
            }
        """)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(root.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val parser=JavaParser(config);val unit=parser.parse(file).result.orElseThrow();LexicalPreservingPrinter.setup(unit)
        val rule=Neo2612RecipeOps(root,listOf(unit),solver);rule.plan(unit).forEach { it() }
        val text=LexicalPreservingPrinter.print(unit)
        assertTrue(JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(text).isSuccessful,text)
        assertTrue(text.contains("LegacyRecipeOps.push(ops)"),text)
        assertTrue(text.contains("LegacyRecipeOps.push(buf)"),text)
        assertTrue(text.contains("LegacyRecipeOps.context(JsonOps.INSTANCE)"),text)
        assertTrue(text.contains("return CODEC.parse("),text)
        assertTrue(text.contains("return prefix;"),text)
        assertTrue(rule.generated().keys.any { it.fileName.toString()=="LegacyRecipeOps.java" })
    }
}
