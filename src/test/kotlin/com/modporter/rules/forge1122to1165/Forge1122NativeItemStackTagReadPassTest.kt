
package com.modporter.rules.forge1122to1165

import javassist.bytecode.Opcode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.net.URLClassLoader
import javax.tools.ToolProvider

class Forge1122NativeItemStackTagReadPassTest {
    @TempDir lateinit var project: Path

    private fun pins(): Pair<String,String> {
        val old=System.getProperty("modporter.test.forge1122.namedJar")
            ?: System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val next=System.getProperty("modporter.test.forge1165.stockItemStackNamedJar")
            ?: System.getenv("MODPORTER_FORGE1165_TARGET_ABI")
        assumeTrue(old!=null && next!=null,"authenticated old and target Forge ABI files required")
        return requireNotNull(old) to requireNotNull(next)
    }

    private fun javaSource(text: String, name: String="Probe.java"): Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve(name),text)

    @Test fun actualRawGetterCompilesForClosedNullAndNativeIdentityOnBothSides() {
        val (old,next)=pins()
        val before="""
            import net.minecraft.item.ItemStack;
            public class Probe {
                static int probe(ItemStack a,ItemStack b) {
                    if(a.getTagCompound()==null) return 0;
                    return a.getTagCompound()==b.getTagCompound() ? 1 : 2;
                }
            }
        """.trimIndent()
        val f=javaSource(before)
        val runner=Forge1122NativeItemStackTagReadPass(old,next,null)
        val dry=runner.analyze(project)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(),dry.toString())
        assertEquals(3,dry.changes.size)
        assertEquals(before,Files.readString(f))
        compile8(old,f,"old-output")
        val applied=runner.apply(project)
        assertTrue(applied.errors.isEmpty() && applied.refusals.isEmpty(),applied.toString())
        assertEquals(3,applied.acceptedMatches.size)
        assertEquals(before.replace("getTagCompound","getTag"),Files.readString(f))
        compile8(next,f,"target-output")
        assertEquals(0,runner.apply(project).changes.size)
        Files.list(f.parent).use {assertEquals(1L,it.count())}
    }

    private fun compile8(abi: String, source: Path, namedOutput: String) {
        val out=Files.createDirectory(project.resolve(namedOutput))
        val rc=requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null,null,null,
            "--release","8","-proc:none","-classpath",abi,"-d",out.toString(),source.toString())
        assertEquals(0,rc)
        assertTrue(Files.isRegularFile(out.resolve("Probe.class")))
    }

    @Test fun exactNativePredicateAndSetterDivergencesAreNotSilentlyMigrated() {
        val (old,next)=pins()
        val oldPath=Forge1122StatePropertiesPass.verifyAbi(old)
        val newPath=Path.of(next)
        fun virtualInvocations(path: Path, member: String): List<String> {
            val owner=NativeItemStackTagAbi.read(path)
            val method=owner.methods.single {it.name==member}
            val sites=method.codeAttribute.iterator()
            val calls=mutableListOf<String>()
            while(sites.hasNext()) {
                val at=sites.next()
                if(sites.byteAt(at)==Opcode.INVOKEVIRTUAL) {
                    val ref=sites.u16bitAt(at+1)
                    calls += method.constPool.getMethodrefClassName(ref)+"#"+method.constPool.getMethodrefName(ref)
                }
            }
            return calls
        }
        assertTrue(virtualInvocations(oldPath,"hasTagCompound").isEmpty())
        assertTrue("net.minecraft.nbt.CompoundNBT#isEmpty" in virtualInvocations(newPath,"hasTag"))
        assertTrue(virtualInvocations(oldPath,"setTagCompound").isEmpty())
        assertTrue("net.minecraft.item.Item#isDamageable" in virtualInvocations(newPath,"setTag"))
        assertThrows(IllegalArgumentException::class.java) {
            NativeItemStackTagAbi.proveBackingRead(newPath,"getOrCreateTag","tag","net.minecraft.nbt.CompoundNBT")
        }
        val original="""
            import net.minecraft.item.ItemStack;
            class Probe {
                boolean oldPresence(ItemStack s){return s.hasTagCompound();}
                void clear(ItemStack s){s.setTagCompound(null);}
                boolean eligibleRead(ItemStack s){return s.getTagCompound()!=null;}
            }
        """.trimIndent()
        val file=javaSource(original)
        val refusal=Forge1122NativeItemStackTagReadPass(old,next,null).apply(project)
        assertTrue(refusal.errors.isEmpty(),refusal.toString())
        assertTrue(refusal.changes.isEmpty() && refusal.acceptedMatches.isEmpty(),refusal.toString())
        assertTrue(refusal.refusals.any { "empty compound" in it.reason })
        assertTrue(refusal.refusals.any { "normalize durability" in it.reason })
        assertEquals(3,refusal.refusals.size,refusal.toString())
        assertEquals(original,Files.readString(file))
    }


    @Test fun overloadedAndNativeCompoundConsumersAreHeldUntouched() {
        val (old,next)=pins()
        val original="""
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            class Probe {
                static int consume(Object tag) {return 1;}
                static int consume(NBTTagCompound tag) {return 2;}
                static int call(ItemStack stack) {return consume(stack.getTagCompound());}
                static long dynamic(ItemStack stack) {return stack.getTagCompound().getLong("value");}
                static NBTTagCompound concrete(ItemStack stack){return stack.getTagCompound();}
            }
        """.trimIndent()
        val f=javaSource(original)
        val held=Forge1122NativeItemStackTagReadPass(old,next,null).apply(project)
        assertTrue(held.errors.isEmpty(),held.toString())
        assertTrue(held.changes.isEmpty() && held.acceptedMatches.isEmpty(),held.toString())
        assertEquals(3,held.refusals.count {"Compound/overload flow needs separate proof" in it.reason},held.toString())
        assertEquals(original,Files.readString(f))
    }


    @Test fun executableObjectEscapeObservesTheChangedNativeClassAndIsRefused() {
        val (old,next)=pins()
        val observer=javaSource("""
            public class Observer {
                public static String observe(Object tag) {
                    return tag==null ? "none" : tag.getClass().getName();
                }
            }
        """.trimIndent(),"Observer.java")
        val original="""
            import net.minecraft.item.ItemStack;
            public class Probe {
                public static Object expose(ItemStack s){ return s.getTagCompound(); }
                public static String local(ItemStack s){ Object tag=s.getTagCompound(); return Observer.observe(tag); }
                public static String external(ItemStack s){ return Observer.observe(s.getTagCompound()); }
            }
        """.trimIndent()
        val source=javaSource(original)
        val rule=Forge1122NativeItemStackTagReadPass(old,next,null)
        val result=rule.apply(project)
        assertTrue(result.errors.isEmpty(),result.toString())
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty(),result.toString())
        assertEquals(3,result.refusals.count {"escapes a proved null or native reference identity" in it.reason},result.toString())
        assertEquals(original,Files.readString(source))

        val out=Files.createDirectory(project.resolve("observer-classes"))
        val javac=requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0,javac.run(null,null,null,"--release","8","-proc:none","-d",out.toString(),observer.toString()))
        val libraries=System.getenv("MODPORTER_TEST_ITEMSTACK_NATIVE_LIBRARIES").orEmpty()
            .split(java.io.File.pathSeparator).filter(String::isNotBlank).map {Path.of(it).toUri().toURL()}
        fun observeNative(abi: String, owner: String): String {
            val from=Path.of(abi)
            val paths=listOf(out.toUri().toURL(),from.toUri().toURL())+libraries
            return URLClassLoader(paths.toTypedArray(),ClassLoader.getPlatformClassLoader()).use { loader ->
                val nativeType=loader.loadClass(owner)
                assertEquals(from,Path.of(nativeType.protectionDomain.codeSource.location.toURI()))
                val actualCompound=nativeType.getConstructor().newInstance()
                loader.loadClass("Observer").getMethod("observe",Any::class.java).invoke(null,actualCompound) as String
            }
        }
        assertEquals("net.minecraft.nbt.NBTTagCompound",observeNative(old,"net.minecraft.nbt.NBTTagCompound"))
        assertEquals("net.minecraft.nbt.CompoundNBT",observeNative(next,"net.minecraft.nbt.CompoundNBT"))
    }

    @Test fun foreignSameSpellingIsNotTouchedAndForeignNativeOwnerIsRejectedFirst() {
        val (old,next)=pins()
        val f=javaSource("class Probe { Object getTagCompound(){return this;} Object keep(){return this.getTagCompound();} }")
        val pass=Forge1122NativeItemStackTagReadPass(old,next,null)
        val before=Files.readString(f)
        val foreign=pass.apply(project)
        assertTrue(foreign.errors.isEmpty() && foreign.refusals.isEmpty() && foreign.changes.isEmpty(),foreign.toString())
        assertEquals(before,Files.readString(f))
        val good=javaSource("import net.minecraft.item.ItemStack; class Call { Object tag(ItemStack s){return s.getTagCompound();} }","Call.java")
        val unchanged=Files.readString(good)
        javaSource("""package net.minecraft.item; class ItemSt\u0061ck {}""","Unexpected.java")
        val result=pass.apply(project)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.errors.any { "protected native owner" in it },result.toString())
        assertEquals(unchanged,Files.readString(good))
    }

    @Test fun absentAndWrongTargetPinsNeverReportAcceptedOrEdit() {
        val (old,_)=pins()
        val original="import net.minecraft.item.ItemStack; class Probe { Object tag(ItemStack s){return s.getTagCompound();} }"
        val file=javaSource(original)
        val missing=Forge1122NativeItemStackTagReadPass(old,null,null).apply(project)
        assertTrue(missing.errors.isEmpty() && missing.changes.isEmpty() && missing.acceptedMatches.isEmpty())
        val impostor=Files.writeString(project.resolve("wrong.jar"),"not authentic")
        val wrong=Forge1122NativeItemStackTagReadPass(old,impostor.toString(),null).apply(project)
        assertTrue(wrong.errors.any {"Unknown ItemStack target ABI" in it})
        assertTrue(wrong.changes.isEmpty() && wrong.acceptedMatches.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}

