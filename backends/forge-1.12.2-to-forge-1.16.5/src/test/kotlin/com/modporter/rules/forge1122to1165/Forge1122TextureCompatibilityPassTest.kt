package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122TextureCompatibilityPassTest {
    @TempDir lateinit var project: Path

    private fun pins(): Pair<String, String> {
        val source = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(source != null && target != null)
        return checkNotNull(source) to checkNotNull(target)
    }

    private val history = """
        import net.minecraft.client.renderer.texture.AbstractTexture;
        class History {
            boolean preserve(AbstractTexture t) {
                boolean previous = t.blurLast;
                t.blurLast = previous;
                return previous;
            }
        }
    """.trimIndent()
    private val atlas = """
        import net.minecraft.client.renderer.texture.TextureMap;
        class Atlas { Object id() { return TextureMap.LOCATION_BLOCKS_TEXTURE; } }
    """.trimIndent()
    private val oldAt = """
        public net.minecraft.client.renderer.texture.AbstractTexture field_174938_d # previous blur
        public net.minecraft.client.renderer.texture.AbstractTexture field_174939_e # previous mipmap
    """.trimIndent()
    fun fixture(writeAt: Boolean = true): Triple<Path, Path, Path> {
        val java = Files.createDirectories(project.resolve("src/main/java"))
        val res = Files.createDirectories(project.resolve("src/main/resources"))
        val a = Files.writeString(java.resolve("History.java"), history)
        val b = Files.writeString(java.resolve("Atlas.java"), atlas)
        if (writeAt) Files.writeString(res.resolve("legacy_at.cfg"), oldAt)
        return Triple(a, b, res.resolve("META-INF/accesstransformer.cfg"))
    }
    private fun unchanged(a:Path,b:Path,t:Path) {
        check(Files.readString(a) == history && Files.readString(b) == atlas && !Files.exists(t))
    }
    @Test fun analysisAndSuccessCommitBothJavaFilesAndAt() {
        val (source,target)=pins()
        val (a,b,t)=fixture()
        val pass=Forge1122TextureCompatibilityPass(source,target)
        val dry=pass.analyze(project)
        check(dry.errors.isEmpty() && dry.changeCount==3) { dry.toString() }
        unchanged(a,b,t)
        val run=pass.apply(project)
        check(run.errors.isEmpty()&&run.changeCount==3) { run.toString() }
        check(Files.readString(a).contains("t.lastBlur = previous;"))
        check(Files.readString(b).contains("AtlasTexture.LOCATION_BLOCKS_TEXTURE"))
        check(Files.readString(t).contains("Texture lastBlur # previous blur"))
        check(Files.readString(t.parent.parent.resolve("legacy_at.cfg"))==oldAt)
        val rerun=pass.apply(project)
        check(rerun.errors.isEmpty() && rerun.changeCount==0) { rerun.toString() }
    }
    @Test fun missingOrConflictingAtCannotLeaveAtlasOrHistoryHalfWritten() {
        val (source,target)=pins()
        val (a,b,t)=fixture(writeAt = false)
        val pass=Forge1122TextureCompatibilityPass(source,target)
        val missing=pass.apply(project)
        check(missing.errors.size==1&&missing.changeCount==0) { missing.toString() }
        unchanged(a,b,t)
        Files.writeString(t.parent.parent.resolve("legacy_at.cfg"),oldAt)
        Files.createDirectory(t.parent)
        Files.writeString(t,"# Unrelated preexisting target config")
        val conflict=pass.apply(project)
        check(conflict.errors.size==1&&conflict.changeCount==0) { conflict.toString() }
        check(Files.readString(a)==history&&Files.readString(b)==atlas)
        check(Files.readString(t)=="# Unrelated preexisting target config")
    }
    @Test fun failureAfterAtAndFirstJavaRollsBackBoth() {
        val (source,target)=pins()
        val (a,b,t)=fixture()
        var writes=0
        val pass=Forge1122TextureCompatibilityPass(source,target) { p,bytes ->
            writes++
            if (writes==3) error("forced later file failure")
            Files.write(p,bytes)
        }
        val r=pass.apply(project)
        check(writes==3&&r.errors.single().contains("forced later file failure")&&r.changeCount==0) { r.toString() }
        unchanged(a,b,t)
        check(!Files.exists(t.parent))
    }
}
