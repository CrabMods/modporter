package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1165ThornsFactoryTest {
    @TempDir lateinit var temp: Path
    private val project get() = temp.resolve("project")
    private val inputs get() = temp.resolve("inputs")

    private fun source(root: Path, fqcn: String, code: String): Path {
        val p = root.resolve(fqcn.replace('.', '/') + ".java")
        Files.createDirectories(p.parent)
        return Files.writeString(p, code.trimIndent())
    }

    private fun compile(files: List<Path>, output: Path, api: Path? = null) {
        Files.createDirectories(output)
        val args = listOf("--release", "17", "-d", output.toString()) +
            (if (api == null) emptyList() else listOf("-cp", api.toString())) + files.map(Path::toString)
        val err = ByteArrayOutputStream()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, err, *args.toTypedArray()), err.toString())
    }

    private fun api(target: Boolean, missingMark: Boolean = false, inputRoot: Path = inputs): Path {
        val side = if (target) "target" else "source"
        val entity = if (target) "net.minecraft.world.entity.Entity" else "net.minecraft.entity.Entity"
        val damage = if (target) "net.minecraft.world.damagesource.DamageSource" else "net.minecraft.util.DamageSource"
        val factory = if (target) "thorns" else "causeThornsDamage"
        val mark = if (target && missingMark) "notTheSame" else if (target) "setIsFire" else "setFireDamage"
        val dir = temp.resolve(inputRoot.fileName.toString()+"-"+side+"-fixture")
        val files=listOf(
            source(dir,entity,"""
                package ${entity.substringBeforeLast('.')};
                public class Entity { public final int id; public Entity(int id) {this.id=id;} }
            """),
            source(dir,damage,"""
                package ${damage.substringBeforeLast('.')};
                import $entity;
                public class DamageSource {
                    public final Entity actor;
                    public int flags=3;
                    public DamageSource(Entity actor) { this.actor=actor; }
                    public static DamageSource $factory(Entity actor) { return new DamageSource(actor); }
                    public DamageSource $mark() { flags |= 4; return this; }
                    public DamageSource unknown() { flags |= 8; return this; }
                    public String describe() { return actor.id + ":" + flags; }
                }
            """),
            source(dir,"api.Actors","""
                package api;
                import $entity;
                public class Actors {
                    public static int reads;
                    public static Entity selected() { reads++; return new Entity(19); }
                }
            """)
        )
        val classes=temp.resolve(inputRoot.fileName.toString()+"-"+side+"classes")
        compile(files,classes)
        val receipts=Files.createDirectories(inputRoot.resolve("forge1165to1182"))
        val jar=receipts.resolve(side+"-named.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { z ->
            Files.walk(classes).use { entries ->
                entries.filter { Files.isRegularFile(it) }.sorted().forEach { p ->
                    z.putNextEntry(JarEntry(classes.relativize(p).toString()))
                    Files.copy(p,z)
                    z.closeEntry()
                }
            }
        }
        Files.writeString(jar.resolveSibling(jar.fileName.toString()+".sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))))
        return jar
    }

    @Test fun movesPlainAndFireMarkedFactoriesWithoutChangingActorOrEvaluation() {
        val old=api(false); val new=api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Sample","""
            package fixture;
            import net.minecraft.util.DamageSource;
            import api.Actors;
            public class Sample {
                public static Object plain() { return DamageSource.causeThornsDamage(Actors.selected()); }
                public static Object fire() {
                    return DamageSource.causeThornsDamage(/* keep */ Actors.selected()).setFireDamage();
                }
            }
        """)
        fun invoke(api: Path, where: Path): List<String> {
            compile(listOf(s),where,api)
            return URLClassLoader(arrayOf(where.toUri().toURL(),api.toUri().toURL()),ClassLoader.getPlatformClassLoader()).use { l ->
                val c=l.loadClass("fixture.Sample")
                val count=l.loadClass("api.Actors").getField("reads")
                listOf("plain","fire").map { name ->
                    val d=c.getMethod(name).invoke(null)
                    d.javaClass.getMethod("describe").invoke(d).toString()+":"+count.getInt(null)
                }
            }
        }
        val before=invoke(old,temp.resolve("before"))
        assertEquals(listOf("19:3:1","19:7:2"),before)
        val p=Forge1165ThornsFactoryPass(inputs)
        val initial=Files.readString(s)
        assertEquals(2,p.analyze(project).changeCount)
        assertEquals(initial,Files.readString(s))
        val result=p.apply(project)
        assertEquals(2,result.changeCount,result.skipped.toString())
        val migrated=Files.readString(s)
        assertTrue(migrated.contains("net.minecraft.world.damagesource.DamageSource.thorns(/* keep */ Actors.selected()).setIsFire()"),migrated)
        assertTrue(!migrated.contains("import net.minecraft.util.DamageSource"),migrated)
        assertEquals(before,invoke(new,temp.resolve("after")))
        assertEquals(0,p.apply(project).changeCount)
    }

    @Test fun retainsLiveSourceTypeImportAndRefusesVirtualQualifierAndUnknownChain() {
        api(false); api(true)
        val s=source(project.resolve("src/main/java"),"fixture.Unsupported","""
            package fixture;
            import net.minecraft.util.DamageSource;
            import api.Actors;
            class Unsupported {
                Object exact(DamageSource original) { return DamageSource.causeThornsDamage(Actors.selected()); }
                Object shadowed(DamageSource DamageSource) { return DamageSource.causeThornsDamage(Actors.selected()); }
                DamageSource receiver() { return null; }
                Object dynamic() { return receiver().causeThornsDamage(Actors.selected()); }
                Object chain() { return DamageSource.causeThornsDamage(Actors.selected()).unknown(); }
            }
        """)
        val p=Forge1165ThornsFactoryPass(inputs)
        val dry=p.analyze(project)
        assertEquals(1,dry.changeCount,dry.skipped.toString())
        assertTrue(dry.skipped.any { it.contains("fluent chain") },dry.skipped.toString())
        val noFire = temp.resolve("input-without-native-fire-mark")
        api(false, inputRoot = noFire)
        api(true, missingMark = true, inputRoot = noFire)
        val before=Files.readString(s)
        val refused=Forge1165ThornsFactoryPass(noFire).apply(project)
        assertEquals(0,refused.changeCount)
        assertTrue(refused.skipped.any { it.contains("fire-mark") },refused.skipped.toString())
        assertEquals(before,Files.readString(s))
        assertEquals(1,p.apply(project).changeCount)
        val after=Files.readString(s)
        assertTrue(after.contains("import net.minecraft.util.DamageSource"),after)
        assertTrue(after.contains("receiver().causeThornsDamage"),after)
        assertTrue(after.contains("DamageSource.causeThornsDamage(Actors.selected()).unknown()"),after)
    }
}
