package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Synthetic shape regression for the matcher only; real native SDK/behavior is a separate receipt. */
class Forge1165NativeTooltipTextRuleTest {
    @TempDir lateinit var temp: Path

    private data class Versions(val old: Path, val target: Path)

    private fun sdk(old: Boolean, missingPlain: Boolean = false): Path {
        val tag = if(old) "old" else if(missingPlain) "target-without-plain" else "target"
        val dir = Files.createDirectories(temp.resolve(tag))
        val classes = Files.createDirectory(dir.resolve("classes"))
        val pkg = if (old) "net.minecraft.util.text" else "net.minecraft.network.chat"
        val stylePackage = if (old) pkg else "net.minecraft"
        val std = if (old) "ITextComponent" else "Component"
        val mutable = if (old) "IFormattableTextComponent" else "MutableComponent"
        val base = if (old) "TextComponent" else "BaseComponent"
        val literal = if (old) "StringTextComponent" else "TextComponent"
        val translate = if (old) "TranslationTextComponent" else "TranslatableComponent"
        val fmt = if(old) "TextFormatting" else "ChatFormatting"
        val appendString = if(old) "appendString" else "append"
        val appendSibling = if(old) "appendSibling" else "append"
        val merge = if(old) "mergeStyle" else "withStyle"
        val plain = if(missingPlain) "" else "default String getString(){return \"fixture\";}"
        val model = listOf(
            Triple(pkg,std,"""public interface $std {
                $plain
                public static class Serializer {public static String toJson($std x){return "";}}
            }"""),
            Triple(pkg,mutable,"""public interface $mutable extends $std {
                default $mutable $appendString(String x){return this;}
                $mutable $appendSibling($std x);
                default $mutable $merge($stylePackage.$fmt f){return this;}
            }"""),
            Triple(pkg,base,"""public abstract class $base implements $mutable {
                public $mutable $appendSibling($std x){return this;}
            }"""),
            Triple(pkg,literal,"""public class $literal extends $base { public $literal(String x){} }"""),
            Triple(pkg,translate,"""public class $translate extends $base {
                public $translate(String key,Object... rest){}
            }"""),
            Triple(stylePackage,fmt,"""public enum $fmt { GREEN, BOLD, RESET }""")
        )
        val source = model.map { (p,n,body) ->
            val destination = dir.resolve(p.replace('.','/')).resolve(n+".java")
            Files.createDirectories(destination.parent)
            Files.writeString(destination,"package $p;\n$body")
        }
        val warnings = ByteArrayOutputStream()
        val args = listOf("-proc:none","-d",classes.toString()) + source.map(Path::toString)
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null,null,warnings,*args.toTypedArray()),warnings.toString())
        val jar=dir.resolve("native-shape-fixture.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            Files.walk(classes).use { paths ->
                paths.filter { Files.isRegularFile(it) }.sorted().forEach { p ->
                    val e=JarEntry(classes.relativize(p).toString().replace('\\','/'))
                    e.time=315532800000
                    out.putNextEntry(e);Files.copy(p,out);out.closeEntry()
                }
            }
        }
        return jar
    }

    private fun versions()=Versions(sdk(true),sdk(false))
    private fun plan(ds:Versions, text:String,vararg other:String): Forge1165NativeTooltipTextRule.TextResult {
        fun types(jar:Path)=CombinedTypeSolver(ReflectionTypeSolver(),JarTypeSolver(jar))
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(types(ds.old))))
        val units=(listOf(text)+other).map { parser.parse(it).result.orElseThrow() }
        return Forge1165NativeTooltipTextRule(types(ds.old),types(ds.target)).plan(text,units.first(),units)
    }

    private val oldImports = """
        package reports.demo;
        import net.minecraft.util.text.ITextComponent;
        import net.minecraft.util.text.StringTextComponent;
        import net.minecraft.util.text.TranslationTextComponent;
        import net.minecraft.util.text.TextFormatting;
    """.trimIndent()

    @Test fun localizedComponentJsonAndLiteralPlainStringHaveClosedNativeSinks() {
        val ds=versions()
        val code=oldImports+"""
          class Messages {
            static String token(String x){ return x; }
            String json() {
              return ITextComponent.Serializer.toJson(new StringTextComponent(token("雪😀")).mergeStyle(TextFormatting.GREEN)
                .appendString(token(" ")).appendSibling(new TranslationTextComponent(token("d.key"),new StringTextComponent(token("Ω")))));
            }
            String plain() {
              return new StringTextComponent(token("文😀")).mergeStyle(TextFormatting.BOLD).appendString(token(" Ω")).getString();
            }
          }
        """.trimIndent()
        val result=plan(ds,code)
        assertEquals(16,result.edits.size,result.skipped.toString())
        assertEquals(0,plan(ds,result.output).edits.size)
        assertContains(result.output,"net.minecraft.network.chat.Component.Serializer.toJson")
        assertContains(result.output,"token(\"文😀\")).withStyle(net.minecraft.ChatFormatting.BOLD).append(token(\" Ω\")).getString()")
        assertContains(result.output,"new net.minecraft.network.chat.TranslatableComponent(token(\"d.key\"),new net.minecraft.network.chat.TextComponent(token(\"Ω\")))")
        assertFalse(result.output.contains("import net.minecraft.util.text."))
        assertTrue(result.skipped.isEmpty())
    }

    @Test fun runtimeLanguageAndOtherComponentUseNeverHalfEditACompilationUnit() {
        val ds=versions()
        val runtime=oldImports+"""
          class RuntimeLanguage {
            String plain(){return new TranslationTextComponent("external.key").getString();}
          }
        """.trimIndent()
        val escaping=oldImports+"""
          class Escape {
            String safe(){ return ITextComponent.Serializer.toJson(new StringTextComponent("safe")); }
            ITextComponent escape(){ return new StringTextComponent("unchanged").appendString(" unchanged"); }
          }
        """.trimIndent()
        for (code in listOf(runtime,escaping)) {
            val r=plan(ds,code)
            assertEquals(code,r.output)
            assertTrue(r.edits.isEmpty())
            assertTrue(r.skipped.isNotEmpty())
        }
    }

    @Test fun sameNamesAndNativeShadowsAreRefused() {
        val ds=versions()
        val unrelated="""
            package reports.demo;
            class Foreign {
              Foreign appendString(String s){ return this; }
              String getString(){ return ""; }
              String run(){ return new Foreign().appendString("雪").getString(); }
            }
        """.trimIndent()
        assertEquals(unrelated,plan(ds,unrelated).output)
        val native=oldImports+"class Valid { String run(){ return new StringTextComponent(\"hi\").getString(); } }"
        val forged="package net.minecraft.util.text; public interface ITextComponent {}"
        val refused=plan(ds,native,forged)
        assertEquals(native,refused.output)
        assertContains(refused.skipped.toString(),"Authored shadow")
        val lexicalPrefix="package reports.demo; class Scoped { int net; }"
        assertEquals(native,plan(ds,native,lexicalPrefix).output)
    }

    @Test fun absentTargetPlainAbiFailsClosed() {
        val ds=Versions(sdk(true),sdk(false,missingPlain=true))
        val code=oldImports+"class Valid { String run(){ return new StringTextComponent(\"hi\").getString(); } }"
        val r=plan(ds,code)
        assertEquals(code,r.output)
        assertContains(r.skipped.toString(),"ABI pair not established")
    }
}
