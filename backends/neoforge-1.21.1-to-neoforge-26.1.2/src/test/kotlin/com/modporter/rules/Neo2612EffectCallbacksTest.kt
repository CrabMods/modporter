package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612EffectCallbacks
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EffectCallbacksTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private data class Bound(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver, val parser: JavaParser)
    private fun bind(name: String, source: String): Bound {
        val root = temp.resolve(name).createDirectories();put(root,"gradle.properties","mod_id=example\n")
        val api=root.resolve("api");files(false).forEach{(p,s)->put(api,p,s)};val path=put(root,"src/main/java/example/Removal.java",source)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(root.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val parser=JavaParser(config);return Bound(root,listOf(LexicalPreservingPrinter.setup(parser.parse(path).result.orElseThrow())),solver,parser)
    }
    private val source="""
        package example;
        import net.minecraft.world.effect.MobEffect;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.level.Level;
        public class Removal extends MobEffect {
            @Override public void onMobRemoved(LivingEntity entity,int amplifier,Entity.RemovalReason reason) {
                Level level=entity.level();
                if(!level.isClientSide()) {
                    probe.Trace.add("body:"+amplifier);
                    if(amplifier==0)return;
                }
                super.onMobRemoved(entity,amplifier,reason);
            }
            public void callBase(LivingEntity entity){super.onMobRemoved(first(entity),second(),third());}
            private LivingEntity first(LivingEntity e){probe.Trace.add("entity");return e;}
            private int second(){probe.Trace.add("amplifier");return 7;}
            private Entity.RemovalReason third(){probe.Trace.add("reason");return Entity.RemovalReason.KILLED;}
        }
    """.trimIndent()

    @Test fun `native server entry keeps old virtual body direct client calls and empty super argument order`() {
        val bound=bind("positive",source);val rule=Neo2612EffectCallbacks(bound.root,bound.units,bound.solver)
        bound.units.forEach{u->rule.plan(u).forEach{it()}}
        val unit=bound.units.single();val printed=Neo2612PrintedSource.restoreLostComments(unit,LexicalPreservingPrinter.print(unit),bound.parser).first
        Neo2612PrintedSource.verify(unit,printed,bound.parser)
        assertTrue(printed.contains("onMobRemoved(net.minecraft.server.level.ServerLevel"),printed)
        assertTrue(printed.contains("LegacyEffectCallbacks.emptyRemovalSuper(first(entity),second(),third())")||printed.contains("LegacyEffectCallbacks.emptyRemovalSuper(first(entity), second(), third())"),printed)
        val before=execute(false,source,emptyMap());val after=execute(true,printed,rule.generated())
        assertEquals(before,after)
        assertTrue(after.contains("body:1,body:0,body:2,entity,amplifier,reason"),after)
    }

    @Test fun `client side effects refuse before any source changes`() {
        val bad=source.replace("Level level=entity.level();","probe.Trace.add(\"clientWork\");Level level=entity.level();")
        val bound=bind("bad",bad);val before=bound.units.single().toString()
        val error=assertFailsWith<IllegalArgumentException>{Neo2612EffectCallbacks(bound.root,bound.units,bound.solver)}
        assertTrue(error.message.orEmpty().contains("client-visible work"),error.message)
        assertEquals(before,bound.units.single().toString())
    }

    @Test fun `self-entity dimension refresh onMobRemoved bridges native server entry and client leave hook`() {
        val dimSource = """
            package example;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.*;
            public class Removal extends MobEffect {
                @Override public void onMobRemoved(LivingEntity entity, int amplifier, Entity.RemovalReason reason) {
                    super.onMobRemoved(entity, amplifier, reason);
                    entity.refreshDimensions();
                }
            }
        """.trimIndent()
        val bound = bind("dim-refresh", dimSource)
        val rule = Neo2612EffectCallbacks(bound.root, bound.units, bound.solver)
        bound.units.forEach { u -> rule.plan(u).forEach { it() } }
        val unit = bound.units.single()
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), bound.parser).first
        Neo2612PrintedSource.verify(unit, printed, bound.parser)
        assertTrue(printed.contains("LegacyClientEffectRemovalHook.Callback"), printed)
        assertTrue(printed.contains("onMobRemoved(net.minecraft.server.level.ServerLevel"), printed)
        assertTrue(rule.generated().keys.any { it.fileName.toString() == "LegacyClientEffectRemovalHook.java" })
    }

    private fun execute(target:Boolean,source:String,generated:Map<Path,String>):String {
        val root=temp.resolve(if(target)"target-run" else "source-run").createDirectories();val all=files(target).toMutableMap();all["example/Removal.java"]=source
        for((path,text)in generated)all["com/modporter/generated/example/v2612/effects/${path.fileName}"]=text
        val paths=all.map{(p,s)->put(root,p,s).toString()};val classes=root.resolve("classes").createDirectories();val output=java.io.ByteArrayOutputStream()
        assertEquals(0,assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,output,output,*(listOf("-proc:none","-d",classes.toString())+paths).toTypedArray()),output.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()),null).use{it.loadClass("probe.Driver").getMethod("run").invoke(null) as String}
    }

    private fun files(target:Boolean):Map<String,String> = buildMap {
        put("net/minecraft/world/level/Level.java","package net.minecraft.world.level; public class Level {public final boolean isClientSide;public Level(boolean c){isClientSide=c;}public boolean isClientSide(){return isClientSide;}}")
        put("net/minecraft/server/level/ServerLevel.java","package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {public ServerLevel(){super(false);}}")
        put("net/minecraft/world/entity/Entity.java","package net.minecraft.world.entity; public class Entity {public enum RemovalReason {KILLED} protected final net.minecraft.world.level.Level level;public Entity(net.minecraft.world.level.Level l){level=l;}public net.minecraft.world.level.Level level(){return level;}public void refreshDimensions(){}}")
        put("net/minecraft/world/entity/LivingEntity.java","package net.minecraft.world.entity; public class LivingEntity extends Entity {public LivingEntity(net.minecraft.world.level.Level l){super(l);}}")
        val parameter=if(target)"net.minecraft.server.level.ServerLevel level," else ""
        put("net/minecraft/world/effect/MobEffect.java","package net.minecraft.world.effect; public class MobEffect {public void onMobRemoved(${parameter}net.minecraft.world.entity.LivingEntity e,int a,net.minecraft.world.entity.Entity.RemovalReason r){}}")
        put("probe/Trace.java","package probe; public class Trace {public static final java.util.List<String> values=new java.util.ArrayList<>();public static void add(String s){values.add(s);}}")
        val nativeCall=if(target)"nativeEffect.onMobRemoved(server,serverEntity,2,reason);" else "nativeEffect.onMobRemoved(serverEntity,2,reason);"
        put("probe/Driver.java","""
            package probe;
            public class Driver {public static String run(){
                Trace.values.clear();var server=new net.minecraft.server.level.ServerLevel();var serverEntity=new net.minecraft.world.entity.LivingEntity(server);
                var clientEntity=new net.minecraft.world.entity.LivingEntity(new net.minecraft.world.level.Level(true));
                var effect=new example.Removal();var reason=net.minecraft.world.entity.Entity.RemovalReason.KILLED;
                effect.onMobRemoved(serverEntity,1,reason);effect.onMobRemoved(serverEntity,0,reason);effect.onMobRemoved(clientEntity,3,reason);
                net.minecraft.world.effect.MobEffect nativeEffect=effect;$nativeCall
                effect.callBase(clientEntity);return String.join(",",Trace.values);
            }}
        """)
    }
}
