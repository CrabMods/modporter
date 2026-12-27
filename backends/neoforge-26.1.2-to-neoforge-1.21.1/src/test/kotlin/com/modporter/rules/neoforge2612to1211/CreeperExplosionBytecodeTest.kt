package com.modporter.rules.neoforge2612to1211

import javassist.bytecode.ClassFile
import javassist.bytecode.Opcode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataInputStream
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CreeperExplosionBytecodeTest {
    @TempDir
    lateinit var temp: Path

    // Compile independent Java signatures so neither descriptor is copied from the rule.
    private fun fixture(source: Boolean, body: String, parameters: String = ""): ClassFile {
        val root = temp.resolve("fixture-${System.nanoTime()}").createDirectories()
        fun java(name: String, declaration: String): String {
            val file = root.resolve(name.replace('.', '/') + ".java")
            file.parent.createDirectories()
            file.writeText("package ${name.substringBeforeLast('.')}; public $declaration")
            return file.toString()
        }
        val world = "net.minecraft.world.level"
        val entity = "net.minecraft.world.entity"
        val server = "net.minecraft.server.level.ServerLevel"
        val owner = if (source) server else "$world.Level"
        val result = if (source) "void" else "$world.Explosion"
        val overloads = listOf("float", "double").joinToString("\n") {
            "public native $result explode($entity.Entity e, double x, double y, double z, " +
                "$it power, $world.Level.ExplosionInteraction kind);"
        }
        val files = listOf(
            java("$entity.Entity", "class Entity {}"),
            java("$world.Explosion", "class Explosion {}"),
            java("$world.Level", "class Level { public enum ExplosionInteraction { MOB } ${if (source) "" else overloads} }"),
            java(server, "class ServerLevel extends $world.Level { ${if (source) overloads else ""} }"),
            java("$entity.monster.Creeper", """
                class Creeper extends $entity.Entity {
                    $owner level;
                    private void explodeCreeper($parameters) { $body }
                    private void unrelated() { $invoke }
                }
            """.trimIndent())
        )
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-proc:none", "-d", root.toString(), *files.toTypedArray()))
        val caller = root.resolve("net/minecraft/world/entity/monster/Creeper.class")
        return DataInputStream(caller.inputStream()).use { ClassFile(it) }
    }

    private val invoke = "level.explode(this, 0d, 1d, 2d, 3f, net.minecraft.world.level.Level.ExplosionInteraction.MOB);"

    private fun verify(file: ClassFile, source: Boolean) {
        val rule = NeoBackportExplosionInjection
        require(file.name == rule.CREEPER)
        val caller = requireNotNull(file.methods.singleOrNull { it.name == rule.CALLER })
        require(caller.descriptor == "()V")
        val pool = file.constPool
        val code = caller.codeAttribute.iterator()
        val calls = mutableListOf<String>()
        while (code.hasNext()) {
            val pc = code.next()
            if (code.byteAt(pc) != Opcode.INVOKEVIRTUAL) continue
            val ref = code.u16bitAt(pc + 1)
            if (pool.getMethodrefName(ref) != "explode") continue
            val owner = pool.getMethodrefClassName(ref).replace('.', '/')
            calls += "L$owner;explode${pool.getMethodrefType(ref)}"
            if (!source) require(code.byteAt(pc + 3) == Opcode.POP)
        }
        require(calls == listOf(if (source) rule.SOURCE else rule.TARGET)) { "Unexpected explosion calls: $calls" }
    }

    @Test
    fun pairedCreeperCallersRequireOneExactExplosion() {
        for (source in listOf(true, false)) {
            verify(fixture(source, invoke), source)
            for (body in listOf("", invoke + invoke, invoke.replace("3f", "3d"))) {
                val invalid = fixture(source, body)
                assertFailsWith<IllegalArgumentException> { verify(invalid, source) }
            }
            val overload = fixture(source, invoke, "int extra")
            assertFailsWith<IllegalArgumentException> { verify(overload, source) }
        }
    }
}
