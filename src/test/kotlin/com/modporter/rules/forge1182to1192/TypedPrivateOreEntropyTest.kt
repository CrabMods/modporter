package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class TypedPrivateOreEntropyTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val source = """
        package sample;
        import com.mojang.serialization.Codec;
        import java.util.Random;
        import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
        import net.minecraft.world.level.levelgen.feature.OreFeature;
        import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
        public final class Chance extends OreFeature {
            public Chance(Codec<OreConfiguration> config) { super(config); }
            @Override public boolean place(FeaturePlaceContext<OreConfiguration> ctx) {
                if (ctx.getClass()!=FeaturePlaceContext.class) { return false; }
                Random /* stream */ rng = ctx.random();
                return allow(rng, .5F) && super.place(ctx);
            }
            private static boolean allow(Random r, float chance) {
                return r.nextFloat() > chance || band(r);
            }
            private static boolean band(Random r) {
                return r.nextInt(11) != 0 && ridge(r);
            }
            private static boolean ridge(Random r) {
                return r.nextDouble() >= .25D;
            }
        }
    """.trimIndent().replace("\n","\r\n")
    private fun write(text: String): Path {
        val file = root.resolve("sample/Chance.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file,text)
    }
    private fun sha(path: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
    private fun manifests(): Pair<Path,Path> {
        val old = System.getProperty("modporter.test.privateOreEntropyOldManifest")
        val target = System.getProperty("modporter.test.privateOreEntropyTargetManifest")
        assumeTrue(old != null && target != null,"Supply the exact ore-entropy compiler manifests")
        return Path.of(old) to Path.of(target)
    }
    private fun proof(): TypedPrivateOreEntropyOptIn {
        val (old,target) = manifests()
        return TypedPrivateOreEntropyOptIn(listOf(sha(old),old,sha(target),target).joinToString("\t"))
    }

    @Test fun plainPassCannotInferAClosedDescriptorOrASeed() {
        val path = write(source)
        val normal = ForgeOreFeatureRandomGraph().apply(project)
        assertEquals(0,normal.changes.size)
        assertEquals(source,Files.readString(path))
    }

    @Test fun closedBorrowChangesOnlyFourTypesAndReattributesTheOriginalContinuation() {
        val engine = proof()
        val file = write(source)
        val graph = HistoricJavaAttribution.freezeAnchored(root)
        val plan = engine.inspect(root,graph)
        assertTrue(plan.review.refusals().isEmpty())
        val identity = plan.review.identities().single()
        assertEquals(4,identity.descriptors())
        assertEquals(3,identity.draws())
        val sorted = plan.review.edits().sortedByDescending { it.start() }
        assertEquals(4,sorted.size)
        val output = StringBuilder(source)
        for (edit in sorted) {
            assertEquals("Random",edit.before())
            assertEquals(edit.before(),output.substring(edit.start(),edit.end()))
            assertEquals("net.minecraft.util.RandomSource",edit.after())
            output.replace(edit.start(),edit.end(),edit.after())
        }
        val result = output.toString()
        assertEquals(source.replace("Random ","net.minecraft.util.RandomSource "), result)
        fun verify(text: String) = engine.verify(root,graph,plan,mapOf(
            sorted.first().path() to HistoricJavaAttribution.Postimage(sorted.first().sha(),text)))
        verify(result)
        for (bad in listOf(result.replace("nextInt(11)","nextInt(13)"),result.replace("super.place(ctx)","true"),
            result.replace("return allow(rng, .5F)", "return allow(rng, .1F)"),
            result.replace("r.nextFloat() > chance || band(r)", "band(r) || r.nextFloat() > chance"))) {
            assertThrows(IllegalArgumentException::class.java) { verify(bad) }
        }
        write(source.replace(".5F",".4F"))
        assertThrows(IllegalArgumentException::class.java) { verify(result) }
        assertEquals(source.replace(".5F",".4F"),Files.readString(file))
    }

    @Test fun exportedOpenRecursiveAndUnstableEntropyFailsClosedOnAnAttributedSource() {
        val (old,_) = manifests()
        val cp = HistoricRegistryAndTickClasspath.admitPrivateOreEntropy(old,sha(old),true)
        for (bad in listOf(
            source.replace("final class Chance","class Chance"),
            source.replace("private static boolean allow","public static boolean allow"),
            source.replace("if (ctx.getClass()!=FeaturePlaceContext.class) { return false; }",""),
            source.replace("ctx.random();","new Random(ctx.random().nextLong());"),
            source.replace("r.nextDouble()", "r.nextGaussian()"),
            source.replace("r.nextInt(11)", "r.nextInt(0)"),
            source.replace("r.nextDouble() >= .25D","ridge(r)"),
            source.replace("r.nextDouble() >= .25D","System.identityHashCode(r)>0"),
            source.replace("return allow(rng,", "Random escaped = rng; return allow(escaped,"),
            source.replace("|| band(r);","|| band(r) || band(r);"),
            source.replace("&& super.place(ctx);", "&& ctx.random().nextBoolean();")
        )) {
            val file = write(bad)
            val result = HistoricJavaAttribution.compile(root,cp,HistoricJavaAttribution.freezeAnchored(root),
                true,"Negative fixture must be a valid old program") { TypedPrivateOreEntropyReview.inspect(it,false) }
            assertTrue(result.refusals().isNotEmpty(),bad)
            assertTrue(result.edits().isEmpty())
            assertEquals(bad,Files.readString(file))
        }
    }

    @Test fun authenticButWrongRolesNeverCompose() {
        val (old,target) = manifests()
        for ((a,b,historical) in listOf(Triple(old,target,true),Triple(target,old,false))) {
            assertEquals(5,HistoricRegistryAndTickClasspath.admitPrivateOreEntropy(a,sha(a),historical).size)
            val wrong = Files.write(project.resolve("wrong.tsv"),Files.readAllLines(a).dropLast(1)+Files.readAllLines(b).last())
            assertThrows(IllegalArgumentException::class.java) {
                HistoricRegistryAndTickClasspath.admitPrivateOreEntropy(wrong,sha(wrong),historical)
            }
            assertThrows(IllegalArgumentException::class.java) {
                HistoricRegistryAndTickClasspath.admitPlayerInteractions(a,sha(a),historical)
            }
        }
        val file = write(source)
        Files.createDirectories(project.resolve("src/generated/java"))
        assertThrows(IllegalArgumentException::class.java) {
            proof().inspect(root,HistoricJavaAttribution.freezeAnchored(root))
        }
        assertEquals(source,Files.readString(file))
    }
}

