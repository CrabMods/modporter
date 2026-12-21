package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider

class Forge1122PrivateStringEnumPassTest {
    @TempDir lateinit var project: Path

    private data class Pinned(val old:String,val target:String,val guava:String?) {
        fun pass()=Forge1122PrivateStringEnumPass(old,target,guava,null)
    }

    private fun inputs(withGuava:Boolean=false):Pinned {
        val old=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val target=System.getenv(Forge1122PrivateStringEnumPass.TARGET_ENV)
        val guava=System.getenv(Forge1122PrivateStringEnumPass.GUAVA_ENV)
        assumeTrue(old!=null && target!=null && (!withGuava || guava!=null),"verified source, canonical target and optional Guava are required")
        return Pinned(requireNotNull(old),requireNotNull(target),guava)
    }

    private fun write(filename:String,text:String): Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve(filename),text)

    private val decl="private enum Mode implements IStringSerializable { IDLE, WAIT; @Override public String getName(){return name();} }"
    private val type="import net.minecraft.util.IStringSerializable;"
    private val positive="$type class Probe { $decl String read(){return Mode.WAIT.getName();} }"
    private val property="private static final PropertyEnum<Mode> OWNED=PropertyEnum.create(\"mode\",Mode.class);"
    private val importedProperty="$type import net.minecraft.block.properties.PropertyEnum;"

    @Test fun noOptInIsStable() {
        val file=write("Probe.java",positive)
        assertTrue(Forge1122PrivateStringEnumPass(null,null,null,null).apply(project).changes.isEmpty())
        assertEquals(positive,Files.readString(file))
    }

    @Test fun nativePrivateEnumAndExactConcreteReadsKeepEveryOtherByte() {
        val p=inputs()
        val file=write("Probe.java",positive)
        val pass=p.pass()
        val t=pass.analyze(project)
        assertEquals(1,t.changes.size,t.toString())
        assertEquals(positive,Files.readString(file))
        val a=pass.apply(project)
        assertEquals(1,a.acceptedMatches.size,a.toString())
        assertTrue(a.errors.isEmpty() && a.refusals.isEmpty(),a.toString())
        assertEquals(positive.replace("getName","getString"),Files.readString(file))
        assertTrue(pass.apply(project).changes.isEmpty())
    }

    @Test fun exactPrivateEnumPropertyDeclarationKeepsLiteralAndValuePayload() {
        val p=inputs(true)
        val original="$importedProperty class Probe { $decl $property String read(){return Mode.WAIT.getName();} }"
        val file=write("Probe.java",original)
        val result=p.pass().apply(project)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty(),result.toString())
        assertEquals(original.replace("net.minecraft.block.properties.PropertyEnum","net.minecraft.state.EnumProperty")
            .replace("PropertyEnum","EnumProperty").replace("getName","getString"),Files.readString(file))
    }

    @Test fun legacyLegalUnclosedValueFlowsAndConsumersAreHeld() {
        val p=inputs(true)
        val inputs=mapOf(
            "Alias" to "$type class Alias { $decl Object escape(){Object x=Mode.WAIT;return x;} }",
            "Direct" to "$type class Direct { $decl public Object escape(){return Mode.WAIT;} }",
            "PrivateReturn" to "$type class PrivateReturn { $decl private Enum<?> escape(){return Mode.WAIT;} }",
            "Conditional" to "$type class Conditional { $decl Object branch(boolean t){return t?Mode.WAIT:\"other\";} }",
            "Ctor" to "$type class Ctor { $decl static class Sink {Sink(Object o){}} Object escape(){return new Sink(Mode.WAIT);} }",
            "ArraySink" to "$type class ArraySink { $decl Object[] escape(){return new Object[]{Mode.WAIT};} }",
            "LambdaSink" to "$type class LambdaSink { $decl java.util.function.Supplier<Object> escape(){return ()->Mode.WAIT;} }",
            "Reference" to "$type class Reference { $decl java.util.function.Function<String,Object> escape(){return Mode::valueOf;} }",
            "ClassLiteral" to "$type class ClassLiteral { $decl Object escape(){return Mode.class;} }",
            "Reflection" to "$type class Reflection { $decl Object ref() throws ReflectiveOperationException{return Mode.class.getDeclaredMethod(\"getName\");} }",
            "Peer" to "$importedProperty class Peer { $decl $property int count(){return OWNED.getAllowedValues().size();} }"
        )
        val files=inputs.map { (name,text)->write("$name.java",text) to text }
        val old=Files.createDirectory(project.resolve("old-compiled"))
        val classpath=listOf(p.old,requireNotNull(p.guava)).joinToString(java.io.File.pathSeparator)
        assertEquals(0,requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null,null,null,"--release","8","-proc:none",
            "-classpath",classpath,"-d",old.toString(),*files.map {it.first.toString()}.toTypedArray()))
        val r=p.pass().apply(project)
        assertTrue(r.errors.isEmpty() && r.changes.isEmpty(),r.toString())
        assertEquals(inputs.size,r.refusals.size,r.toString())
        files.forEach { (path,oldText)-> assertEquals(oldText,Files.readString(path)) }
    }
}
