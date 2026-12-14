package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import javassist.bytecode.*
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import javassist.bytecode.annotation.Annotation
import javassist.bytecode.annotation.ArrayMemberValue
import javassist.bytecode.annotation.EnumMemberValue
import javassist.bytecode.annotation.StringMemberValue
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class H1JavaFmlTest {
    @TempDir lateinit var temp: Path
    private val id = "relocated"
    private val owner = "org.example.Ship"
    private val bus = "Lnet/neoforged/bus/api/IEventBus;"
    private val metadata = "modLoader=\"javafml\"\n[[mods]]\nmodId=\"$id\"\n"
    private val both = setOf("CLIENT","DEDICATED_SERVER")
    private val contract = H1JavaFml.Contract(id,metadata,setOf(owner,"org.example.Work"),mapOf(owner to both))

    private fun item(name: String = owner, marker: String? = id,
                     constructors: List<String> = listOf("(${bus}Lnet/neoforged/fml/ModContainer;)V"),
                     flags: Int = AccessFlag.PUBLIC, sides: List<String>? = null,
                     tag: String = AnnotationsAttribute.visibleTag, version: Int = 65): ByteArray {
        val cls = ClassFile(false,name,"java.lang.Object")
        cls.majorVersion = version
        cls.accessFlags = flags
        val pool = cls.constPool
        if (marker != null) {
            val attribute = AnnotationsAttribute(pool,tag)
            val mod = Annotation("net.neoforged.fml.common.Mod",pool)
            mod.addMemberValue("value",StringMemberValue(marker,pool))
            if (sides != null) {
                mod.addMemberValue("dist",ArrayMemberValue(pool).apply {
                    value = sides.map { v -> EnumMemberValue(pool).apply {
                        type = "net.neoforged.api.distmarker.Dist"
                        value = v
                    } }.toTypedArray()
                })
            }
            attribute.addAnnotation(mod)
            cls.addAttribute(attribute)
        }
        constructors.forEach { descriptor ->
            val body = Bytecode(pool,2,6)
            body.addAload(0)
            body.addInvokespecial("java.lang.Object","<init>","()V")
            body.addOpcode(Opcode.RETURN)
            cls.addMethod(MethodInfo(pool,"<init>",descriptor).apply {
                accessFlags = AccessFlag.PUBLIC
                codeAttribute = body.toCodeAttribute()
            })
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { cls.write(it) }
        return out.toByteArray()
    }

    private fun inventory(entry: ByteArray = item()) = mapOf(owner to entry, "org.example.Work" to item("org.example.Work",null))

    private fun jar(classes: Map<String,ByteArray> = inventory(), text: String = metadata, extra: String? = null,
                    attr: String? = null, includeMetadata: Boolean = true, before: String? = null,
                    after: String? = null, directoryData: ByteArray = byteArrayOf()): Path {
        val file = Files.createTempFile(temp,"fixture-",".jar")
        val manifest = Manifest()
        manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        if (attr != null) manifest.mainAttributes.putValue(attr,"true")
        JarOutputStream(Files.newOutputStream(file),manifest).use { jar ->
            fun add(path: String, data: ByteArray) {
                jar.putNextEntry(JarEntry(path))
                jar.write(data)
                jar.closeEntry()
            }
            if (before != null) add(before,directoryData)
            if (includeMetadata) add("META-INF/neoforge.mods.toml",text.toByteArray())
            if (extra != null) add(extra,if (extra.endsWith('/')) byteArrayOf() else byteArrayOf(1))
            for ((name,data) in classes) add(name.replace('.','/') + ".class",data)
            if (after != null) add(after,byteArrayOf())
        }
        return file
    }

    @Test fun metadataIsAVerifiedFileNeverADirectoryOrItsChild() {
        val path = "META-INF/neoforge.mods.toml"
        H1JavaFml.artifact(jar(before="META-INF/"), contract)
        assertFails { H1JavaFml.artifact(jar(includeMetadata=false),contract) }
        assertFails { H1JavaFml.artifact(jar(text=""),contract) }
        for (alias in listOf("$path/","$path/embedded","${path.uppercase()}/","${path.lowercase()}/implicit","META-INF")) {
            assertFails { H1JavaFml.artifact(jar(includeMetadata=false,extra=alias),contract) }
            assertFails { H1JavaFml.artifact(jar(extra=alias),contract) }
            assertFails { H1JavaFml.artifact(jar(before=alias),contract) }
        }
    }

    @Test fun archiveOwnersAreFilesNotImplicitOrExplicitDirectories() {
        val name = "org/example/Ship.class"
        H1JavaFml.artifact(jar(before="org/",extra="$name-",after="org/example/"),contract)
        H1JavaFml.artifact(jar(extra="$name-other/index"),contract)
        for (alias in listOf("$name/","$name/child","$name/sub/index","org","org/example")) {
            for (f in listOf(jar(extra="$name-",before=alias),jar(extra="$name-",after=alias))) {
                assertContains(assertFailsWith<IllegalArgumentException> {
                    H1JavaFml.artifact(f,contract)
                }.message.orEmpty(),"also names a directory")
            }
        }
    }

    @Test fun noDirectoryMasqueradesAsAManifestOrCarriesData() {
        for (alias in listOf("META-INF/MANIFEST.MF/","meta-inf/manifest.mf/child")) {
            val f = jar(after=alias)
            assertContains(assertFailsWith<IllegalArgumentException> {
                H1JavaFml.artifact(f,contract)
            }.message.orEmpty(),"manifest path")
        }
        val f = jar(before="org/",directoryData=byteArrayOf(1))
        assertContains(assertFailsWith<IllegalArgumentException> {
            H1JavaFml.artifact(f,contract)
        }.message.orEmpty(),"payload on directory")
    }

    @Test fun acceptsActualOwnerContractAndExactInjections() {
        for (signature in listOf("()V","($bus)V","(Lnet/neoforged/fml/javafmlmod/FMLModContainer;)V",
            "(Lnet/neoforged/api/distmarker/Dist;$bus)V")) {
            val ok = H1JavaFml.artifact(jar(inventory(item(constructors=listOf(signature)))),contract)
            assertContains(ok,"owner=relocated")
            assertContains(ok,"declarations=2")
            assertContains(ok,"not a launch")
        }
    }

    @Test fun prefixAndFlatTomlDoNotMintAnArchiveReceipt() {
        val files = listOf(jar(inventory() - "org.example.Work"),jar(inventory() - owner),
            jar(inventory(item(marker=null))),jar(inventory(item(marker="other"))),
            jar(inventory(item(tag=AnnotationsAttribute.invisibleTag))),
            jar(inventory(item(version=69))),jar(inventory(item("org.example.Others"))),
            jar(inventory() + ("org.example.Work" to item("org.example.Work"))),
            jar(inventory() + ("org.example.Work\$Extra" to item("org.example.Work\$Extra",null))),
            jar(text = metadata.replace(id,"other")), jar(extra="META-INF/NEOFORGE.MODS.TOML"),
            jar(extra="META-INF/versions/21/org/example/Ship.class"),
            jar(extra="META-INF/versions/21/ignored"),jar(extra="../rogue.class"),
            jar(attr="Class-Path"),jar(attr="Multi-Release"),jar(attr="ModPorter-Inspection-Only"))
        for (file in files) assertFails { H1JavaFml.artifact(file,contract) }
    }

    @Test fun rejectsUnexpectedConstructorOrDistributionChange() {
        val invalid = listOf(item(constructors = emptyList()),item(constructors=listOf("($bus)V","()V")),
            item(constructors=listOf("($bus$bus)V")),item(constructors=listOf("(Ljava/lang/Object;)V")),
            item(flags=AccessFlag.ABSTRACT or AccessFlag.PUBLIC),item(flags=0),
            item(sides=listOf("CLIENT")),item(sides=emptyList()),item(sides=listOf("UNKNOWN")))
        for (entry in invalid) assertFails { H1JavaFml.check(contract,inventory(entry)) }
    }

    @Test fun sharedAndSeparateSideOwnersAreDistinguished() {
        val split = contract.copy(entries = mapOf(owner to setOf("DEDICATED_SERVER"),
            "org.example.Work" to setOf("CLIENT")))
        val classes = mapOf(owner to item(sides=listOf("DEDICATED_SERVER")),
            "org.example.Work" to item("org.example.Work",sides=listOf("CLIENT")))
        assertContains(H1JavaFml.check(split,classes),"entrypoints=2")
        assertFails { H1JavaFml.check(contract, classes) }
        assertFails { H1JavaFml.check(split,inventory()) }
    }

    @Test fun sourceEntryMustBeAnExplicitNativeTopLevelType() {
        fun entry(source: String): Boolean {
            val unit = JavaParser().parse(source).result.orElseThrow()
            return H1JavaFml.declared(unit,unit.types.single(),"x") != null
        }
        assertTrue(entry("@net.neoforged.fml.common.Mod(\"x\") class Entry {}"))
        assertTrue(entry("import net.neoforged.fml.common.Mod; @Mod(\"x\") class Entry {}"))
        assertTrue(entry("import net.neoforged.fml.common.*; @Mod(\"x\") class Entry {}"))
        assertFalse(entry("import other.Mod; @Mod(\"x\") class Entry {}"))
        assertFalse(entry("class Entry { @net.neoforged.fml.common.Mod(\"x\") class Nested {} }"))
    }

    @Test fun recordsTheOrdinarySourceSetAndRejectsAStaleOrForeignProposal() {
        val toml = temp.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        val source = temp.resolve("src/main/java/org/example/Ship.java")
        Files.createDirectories(toml.parent)
        Files.createDirectories(source.parent)
        Files.writeString(toml,metadata)
        val change = Change(toml,1,"translate","old",metadata,Confidence.HIGH,"backport-literal-mod-metadata")
        val approval = PassResult("translate", listOf(change), notes = listOf(ReportNote("backport-javafml-owner",id)))
        fun write(marker: String) {
            Files.writeString(source, """
                package org.example;
                import net.neoforged.fml.common.Mod;
                import net.neoforged.api.distmarker.Dist;
                @Mod($marker) public class Ship {}
                class Work {}
            """.trimIndent())
        }
        write("\"$id\"")
        val captured = H1JavaFml.capture(temp,approval)
        assertEquals(contract,captured)
        assertContains(H1JavaFml.artifact(jar(),captured),"entrypoints=1")
        assertFails { H1JavaFml.capture(temp,approval.copy(notes=emptyList())) }
        assertFails { H1JavaFml.capture(temp,approval.copy(skipped=listOf("unbound"))) }
        write("value = \"$id\", dist = Dist.CLIENT")
        val client = H1JavaFml.capture(temp,approval)
        assertEquals(setOf("CLIENT"),client.entries.getValue(owner))
        assertContains(H1JavaFml.artifact(jar(inventory(item(sides=listOf("CLIENT")))),client),"sides=[CLIENT]")
        assertFails { H1JavaFml.artifact(jar(),client) }
        write("value = \"$id\", dist = {Dist.DEDICATED_SERVER, Dist.CLIENT}")
        assertEquals(captured,H1JavaFml.capture(temp,approval))
        write("value = \"$id\", dist = {}")
        assertFails { H1JavaFml.capture(temp,approval) }
        write("\"foreign\"")
        assertFails { H1JavaFml.capture(temp,approval) }
        write("\"$id\"")
        Files.writeString(toml,"changed")
        assertFails { H1JavaFml.capture(temp,approval) }
    }
}
