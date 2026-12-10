package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativePlayerPositionAliasTest {
    @TempDir lateinit var scratch: Path

    private fun targeted(): Forge1122EntityPositionPass {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(source != null && target != null,"This typed test needs the two authenticated native Forge ABIs")
        return Forge1122EntityPositionPass(source,null,target)
    }
    private fun write(parent: Path, name: String, body: String): Path {
        val f=parent.resolve("src/main/java/$name")
        Files.createDirectories(f.parent)
        Files.writeString(f,body.trimIndent())
        return f
    }

    @Test fun `native type and read usages cross a proved authored declaration without rewriting old writes`() {
        val stage = targeted()
        val project=Files.createDirectory(scratch.resolve("producer-and-reader"))
        val producer=write(project,"Supplier.java","""
            import net.minecraft.entity.player.EntityPlayerMP;
            class Supplier {
                static EntityPlayerMP get() { return null; }
                static EntityPlayerMP field;
            }
        """)
        val use=write(project,"Probe.java","""
            import net.minecraft.entity.player.EntityPlayerMP;
            class Probe {
                double read(EntityPlayerMP p, EntityPlayerMP q) {
                    p.posX = 4;
                    q.posY += 3;
                    ++p.posZ;
                    return p.posX + q.posY + Supplier.get().posZ + Supplier.field.posY + ((EntityPlayerMP) q).posX;
                }
            }
        """)
        val result=stage.apply(project)
        check(result.errors.isEmpty()) { result.errors }
        val output=Files.readString(use)
        check("ServerPlayerEntity p, ServerPlayerEntity q" in output) { output }
        check("p.getPosX() + q.getPosY() + Supplier.get().getPosZ() + Supplier.field.getPosY() + ((ServerPlayerEntity) q).getPosX()" in output) { output }
        check("p.posX = 4" in output && "q.posY += 3" in output && "++p.posZ" in output) { output }
        check("static ServerPlayerEntity get()" in Files.readString(producer) &&
            "static ServerPlayerEntity field" in Files.readString(producer))
        check(result.skipped.count { "native position mutation" in it } == 3) { result.skipped }
        check(stage.apply(project).changes.isEmpty())
    }

    @Test fun `authored same simple names and hidden position field are not native getter candidates`() {
        val stage=targeted()
        val project=Files.createDirectory(scratch.resolve("unrelated"))
        val src=write(project,"Probe.java","""
            class EntityPlayerMP { double posX; }
            class Probe { double read(EntityPlayerMP p) { return p.posX; } }
        """)
        val before=Files.readString(src)
        check(stage.apply(project).changes.isEmpty() && Files.readString(src)==before)
        val native=Files.createDirectory(scratch.resolve("hidden"))
        val shadow=write(native,"Probe.java","""
            import net.minecraft.entity.player.EntityPlayerMP;
            abstract class Hidden extends EntityPlayerMP { public double posX; }
            class Probe { double read(Hidden hidden,EntityPlayerMP p) { return hidden.posX + p.posY; } }
        """)
        val migrated=stage.apply(native)
        check(migrated.errors.isEmpty() && "hidden.posX + p.getPosY()" in Files.readString(shadow))
    }

    @Test fun `an ambiguous target type withholds the entire project alias transaction`() {
        val stage=targeted()
        val project=Files.createDirectory(scratch.resolve("conflict"))
        val first=write(project,"Another.java","""
            import net.minecraft.entity.player.EntityPlayerMP;
            class Another { double read(EntityPlayerMP p) { return p.posX; } }
        """)
        val conflict=write(project,"Probe.java","""
            import net.minecraft.entity.player.EntityPlayerMP;
            class ServerPlayerEntity {}
            class Probe { double read(EntityPlayerMP p) { return p.posX; } }
        """)
        val a=Files.readString(first)
        val b=Files.readString(conflict)
        val held=stage.apply(project)
        check(held.errors.isEmpty() && held.skipped.any { "shadows native" in it })
        check(Files.readString(first)==a && Files.readString(conflict)==b)
    }
}
