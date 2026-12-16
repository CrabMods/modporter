package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192BlockPosContainingTest {
    @TempDir lateinit var project: Path
    private val rule = Forge1192BlockPosContaining

    private fun add(name: String, text: String) = project.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test fun restoresBothNativeConstructorsAndEvaluatesPositionOnceBeforeAllocation() {
        val file = add("Coordinates", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Position;
            import net.minecraft.client.particle.TextureSheetParticle;
            class Coordinates extends TextureSheetParticle {
                BlockPos f(double x, double y, double z) {
                    return BlockPos.containing(x, y, z);
                }
                BlockPos g() { return BlockPos.containing(next() /* retain */); }
                Position next() { return null; }
            }
        """)
        val before = file.readText().replace("\n", "\r\n")
        file.writeText(before)
        val expected = before.replace("BlockPos.containing(x, y, z)", "new BlockPos(x, y, z)")
            .replace("BlockPos.containing(next() /* retain */)", "modporterFloorPosition(next() /* retain */)")
            .removeSuffix("}") + "\r\n    private static BlockPos modporterFloorPosition(net.minecraft.core.Position value) {\r\n" +
            "        return new BlockPos(value);\r\n    }\r\n}"
        val dry = rule.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(before, file.readText())
        assertEquals(dry, rule.apply(project))
        assertEquals(expected, file.readText())
        assertTrue(rule.apply(project).changes.isEmpty())
    }

    private val particle = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Position;
        import net.minecraft.client.particle.TextureSheetParticle;
        abstract class Speck extends TextureSheetParticle {
            private int reads;
            private final Position anchor;
            protected Speck(net.minecraft.client.multiplayer.ClientLevel level, Position anchor) {
                super(level, 0.0, 0.0, 0.0);
                this.anchor = anchor;
            }
            private Position point() { reads++; return anchor; }
            BlockPos sample() { return BlockPos.containing(point() /* once */); }
        }
    """.trimIndent()

    @Test fun sideEffectingParticleGetterKeepsInvocationOrderAndReturnType() {
        val file = add("Speck", particle)
        val dry = rule.analyze(project)
        assertTrue(dry.refusals.isEmpty() && dry.errors.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(particle, file.readText())
        assertEquals(dry, rule.apply(project))
        val expected = particle.replace("BlockPos.containing(", "modporterFloorPosition(").removeSuffix("}") +
            "\n    private static BlockPos modporterFloorPosition(net.minecraft.core.Position value) {\n" +
            "        return new BlockPos(value);\n    }\n}"
        assertEquals(expected, file.readText())
        assertTrue(rule.apply(project).changes.isEmpty())
    }

    @Test fun particleGetterDoesNotAuthorizeAnUnknownOrConflictingBridge() {
        val file = add("Speck", particle)
        for (before in listOf(
            particle.replace("class Speck", "class Speck<T>"),
            particle.replace("abstract class", "@Deprecated abstract class"),
            particle.replace("private int reads;", "private int reads, modporterFloorPosition;"),
            particle.replace("private Position", "private <T> Position"),
            particle.replace("point() /* once */", "this.point() /* once */"),
            particle.replace("point() /* once */", "unknown() /* once */"),
            particle.replace("private int reads;", "private int reads; Position point(int i) { return null; }"),
            particle.replace("private int reads;", "private int reads; static BlockPos modporterFloorPosition(Position p) { return null; }"),
        )) {
            file.writeText(before)
            val preview = rule.analyze(project)
            assertEquals(1, preview.refusals.size, before)
            assertTrue(preview.changes.isEmpty() && preview.errors.isEmpty(), before)
            assertEquals(preview, rule.apply(project))
            assertEquals(before, file.readText())
        }
    }

    @Test fun particleGetterDoesNotPermitWildcardsOrOtherSuperclasses() {
        val file = add("Speck", particle)
        for (before in listOf(
            particle.replace("import net.minecraft.core.Position;", "import net.minecraft.core.*;"),
            particle.replace("import net.minecraft.client.particle.TextureSheetParticle;", "import net.minecraft.client.particle.*;"),
            particle.replace("extends TextureSheetParticle", "extends AnotherParticle"),
        )) {
            file.writeText(before)
            val preview = rule.analyze(project)
            assertTrue(preview.changes.isEmpty() && preview.errors.isEmpty(), before)
            assertEquals(preview, rule.apply(project))
            assertEquals(before, file.readText())
        }
    }

    @Test fun particleGetterNeedsBothNativeAncestors() {
        val file = add("Speck", particle)
        for (owner in listOf("SingleQuadParticle", "Particle")) {
            extra("package net.minecraft.client.particle; public class $owner {}")
            val preview = rule.analyze(project)
            assertEquals(1, preview.refusals.size, owner)
            assertTrue(preview.changes.isEmpty() && preview.errors.isEmpty(), owner)
            assertEquals(preview, rule.apply(project))
            assertEquals(particle, file.readText())
        }
    }

    @Test fun leavesExternalAliasesUnknownInheritanceAndShadowedNamesUnchanged() {
        val files = listOf(
            add("Foreign", """
                package example;
                import other.BlockPos;
                class Foreign { void f() { BlockPos.containing(1, 2, 3); } }
            """),
            add("Inheritance", """
                package example;
                import net.minecraft.core.BlockPos;
                class Inheritance extends External {
                    class Inner { void f() { BlockPos.containing(1, 2, 3); } }
                }
            """),
            add("Shadow", """
                package example;
                import net.minecraft.core.BlockPos;
                class Shadow { void f(Factory BlockPos) { BlockPos.containing(1, 2, 3); } }
            """),
            add("PositionShadow", """
                package example;
                import net.minecraft.core.BlockPos;
                class PositionShadow<net> { void f() { BlockPos.containing(next()); } }
            """),
            add("ArgumentAndTrivia", """
                package example;
                import net.minecraft.core.BlockPos;
                class ArgumentAndTrivia {
                    void f() {
                        BlockPos.containing(1, 2);
                        BlockPos /* retained */ .containing(1, 2, 3);
                    }
                }
            """),
        )
        val before = files.map { it.readText() }
        val result = rule.apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, files.map { it.readText() })
    }

    @Test fun brokenAuditedCandidateRefusesPartialWrites() {
        val good = add("Good", """
            package example;
            import net.minecraft.core.BlockPos;
            class Good { void f() { BlockPos.containing(1, 2, 3); } }
        """)
        add("ZUnparsed", "package example; import net.minecraft.core.BlockPos; class ZUnparsed { void f() { BlockPos.containing( } }")
        val prior = good.readText()
        val result = rule.apply(project)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "ZUnparsed.java")
        assertEquals(prior, good.readText())
    }

    @Test fun leavesSameFqnOwnerDeclaredInAnotherSourceUntouched() {
        val caller = add("Read", """
            package example;
            import net.minecraft.core.BlockPos;
            class Read { Object f() { return BlockPos.containing(1.25, 2.0, 3.0); } }
        """)
        // Java packages need not follow directory layout, and a nonpublic
        // top-level name need not even agree with its file basename.
        add("DifferentFilename", """
            package net /* keep */ . minecraft . core;
            public class Other {}
            class BLOCK_NAME {}
        """.replace("BLOCK_NAME", "Bl" + "\\" + "u006fckPos"))
        val original = caller.readText()
        assertTrue(rule.analyze(project).changes.isEmpty())
        val result = rule.apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(original, caller.readText())
    }

    @Test fun authoredPositionOnlyHoldsCastButNotIndependentPrimitiveFactory() {
        val caller = add("Caller", """
            package example;
            import net.minecraft.core.BlockPos;
            class Caller {
                Object read() { return BlockPos.containing(next()); }
                Object triple() { return BlockPos.containing(1.1, 2.2, 3.3); }
            }
        """)
        add("Position", "package net.minecraft.core; public interface Position {}")
        val before = caller.readText()
        val preview = rule.analyze(project)
        assertEquals(before, caller.readText())
        val result = rule.apply(project)
        assertEquals(preview, result)
        assertEquals(1, result.refusals.size)
        assertTrue(result.errors.isEmpty())
        assertEquals(1, result.changes.size)
        assertContains(caller.readText(), "BlockPos.containing(next())")
        assertContains(caller.readText(), "new BlockPos(1.1, 2.2, 3.3)")
    }

    @Test fun reportTopLevelPackageRootCollisionWithoutEmittingThePositionHelper() {
        val caller = add("Projection", """
            package example;
            import java.util.function.UnaryOperator;
            import net.minecraft.core.BlockPos;
            final class Projection {
                interface Source { <V> V map(UnaryOperator<V> transform); }
                BlockPos cell(Source s) {
                    return BlockPos.containing(s.map(p -> p.x() < 0 ? p : null));
                }
            }
        """)
        val peer = add("OtherFile", "package example; final class net {}")
        val before = listOf(caller, peer).map { it.readText() }
        val preview = rule.analyze(project)
        assertTrue(preview.changes.isEmpty() && preview.errors.isEmpty())
        assertEquals(1, preview.refusals.size)
        assertEquals(before, listOf(caller, peer).map { it.readText() })
        assertEquals(preview, rule.apply(project))
        assertEquals(before, listOf(caller, peer).map { it.readText() })
    }

    private val entityCaller = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.Entity;
        import java.util.function.IntSupplier;
        abstract class Cursor extends Entity {
            BlockPos read(IntSupplier cap) {
                BlockPos p = BlockPos.containing(this.getX(), this.getY() + 1.0, this.getZ());
                if (p.getY() >= cap.getAsInt()) {
                    p = BlockPos.containing(this.getX(), cap.getAsInt() /* cap */ - 1, this.getZ());
                }
                return p;
            }
        }
    """.trimIndent()

    @Test fun keepNativeEntityReadsAndConversionAtTheCallBoundary() {
        val path = add("Cursor", entityCaller)
        val prior = entityCaller.replace("\n", "\r\n")
        path.writeText(prior)
        assertTrue("\r\n" in path.readText())
        val dry = rule.analyze(project)
        assertEquals(2, dry.changes.size)
        assertEquals(prior, path.readText())
        assertEquals(dry, rule.apply(project))
        val next = path.readText()
        assertTrue(next.replace("\r\n", "").contains('\n').not())
        assertEquals(2, next.split("modporterFloorCoordinates(this.getX(),").size - 1)
        assertEquals(1, next.split("private static BlockPos modporterFloorCoordinates(").size - 1)
        assertContains(next, "cap.getAsInt() /* cap */ - 1, this.getZ()")
        assertContains(next, "return new BlockPos(x, y, z);")
        assertTrue(rule.apply(project).changes.isEmpty())
    }

    private fun extra(source: String) = project.resolve("src/extension/java/foreign/Other.java").also {
        it.parent.createDirectories()
        it.writeText(source)
    }

    @Test fun aDifferentSourceSetCanOwnTheStaticFactory() {
        val f = add("Invoke", """
            package example;
            import net.minecraft.core.BlockPos;
            class Invoke { int f() { return BlockPos.containing(1.25, -4.0, 0.75); } }
        """)
        val g = add("Cursor", entityCaller)
        val a = f.readText()
        val foreign = extra("package net.minecraft.core; class BlockPos {}")
        for (owner in listOf(
            "package net.minecraft.core; public class BlockPos { public static int containing(double a, double b, double c) {return 17;} }",
            "package net /* package */ .minecraft.core; class Bl" + "\\" + "u006fckPos {}",
            "package net.minecraft; class core { static class BlockPos {} }",
            "package net.minecraft.core; class BlockPos {",
        )) {
            foreign.writeText(owner)
            assertTrue(rule.analyze(project).changes.isEmpty())
            assertTrue(rule.apply(project).changes.isEmpty())
            assertEquals(owner, foreign.readText())
            assertEquals(a, f.readText())
            assertEquals(entityCaller, g.readText())
        }
    }

    @Test fun anAuthoredBaseClassCannotProveAnEntityRead() {
        val f = add("Cursor", entityCaller)
        val foreign = extra("package net.minecraft.world.entity; class Entity {}")
        for (owner in listOf(
            "package net.minecraft.world.entity; class Entity {}",
            "package net.minecraftforge.common.extensions; interface IForgeEntity {}",
            "package net.minecraftforge.common.capabilities; class CapabilityProvider<T> {}",
        )) {
            foreign.writeText(owner)
            assertTrue(rule.apply(project).changes.isEmpty())
            assertEquals(entityCaller, f.readText())
        }
    }

    @Test fun anEntityImportDoesNotProveTheReceiver() {
        val f = add("Cursor", entityCaller)
        val variants = listOf(
            entityCaller.replace("extends Entity", "extends External"),
            entityCaller.replace("extends Entity", "extends Entity implements Extra"),
            entityCaller.replace("world.entity.Entity", "other.Entity"),
            entityCaller.replace("this.getX()", "other.getX()"),
            entityCaller.replace("this.getZ()", "super.getZ()"),
            entityCaller.replace("abstract class", "@Mixin(Entity.class) abstract class"),
            entityCaller.replace("BlockPos read", "Object BlockPos; BlockPos read"),
            entityCaller.replace("BlockPos read", "double getX(){return 0;} BlockPos read"),
            entityCaller.replace("BlockPos read", "int modporterFloorCoordinates; BlockPos read"),
            entityCaller.replace("BlockPos read", "static BlockPos read"),
            entityCaller.replace("BlockPos read", "class Inner { BlockPos read") + "\n}",
            entityCaller.replace("BlockPos read", "Object attr = new Object(){ BlockPos read").dropLast(1) + "}; }",
            entityCaller.replace("import java.util.function.IntSupplier;", "import java.util.function.*;"),
        )
        for (variant in variants) {
            f.writeText(variant)
            assertTrue(rule.apply(project).changes.isEmpty(), variant)
            assertEquals(variant, f.readText())
        }
    }

    @Test fun rejectOpenAndEncodedGraphsWithoutPublishingEarlierUnits() {
        val f = add("Cursor", entityCaller)
        val sibling = extra("package ok; class Plain {}")
        sibling.resolveSibling("Foreign.kt").writeText("package net.minecraft.core\nclass BlockPos")
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals(entityCaller, f.readText())
    }

    @Test fun keepPeerUnchangedAndHoldUnknownWriters() {
        val extra = extra("package tools; class BlockPos {}")
        val f = add("Caller", """
            package example;
            import net.minecraft.core.BlockPos;
            class Caller { Object f() { return BlockPos.containing(1.25, -4.0, 0.75); } }
        """)
        val before = f.readText()
        assertEquals(1, rule.analyze(project).changes.size)
        extra.resolveSibling("Foreign.kt").writeText("package net.minecraft.core\nclass BlockPos")
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals(before, f.readText())
        assertEquals("package tools; class BlockPos {}", extra.readText())
    }

    private val readPosition = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Position;
        public class Sample {
            BlockPos cell(Position value) { return BlockPos.containing(value); }
        }
    """.trimIndent()

    private fun nested(path: String = "packs/second.project"): Path {
        val root = project.resolve("src").resolve(path)
        val source = root.resolve("src/main/java/remote/Other.java")
        source.parent.createDirectories()
        root.resolve("build.gradle").writeText("// opaque build descriptor")
        root.resolve("settings.gradle").writeText("// no evaluation")
        source.writeText("package remote; class Other {}")
        return source
    }

    @Test fun positionParametersHaveAnIndependentClosedNestedWitness() {
        val nested = nested("samples/unrelated-3.2")
        val prior = readPosition.replace("package example;", "package remote;").replace("Sample", "Other")
        nested.writeText(prior)
        val f = add("Sample", readPosition)
        val second = add("Follow", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.phys.Vec3;
            class Follow {
                java.util.function.Supplier<BlockPos> capture(Vec3 input) {
                    return () -> BlockPos.containing(input);
                }
                static BlockPos point(net.minecraft.world.phys.Vec3 p) {
                    return BlockPos.containing(p);
                }
            }
        """)
        val untouched = second.readText()
        assertEquals(null, Forge1192JavaSources.snapshotWithPeers(project))
        val preview = rule.analyze(project)
        assertEquals(3, preview.changes.size)
        assertEquals(readPosition, f.readText())
        assertEquals(untouched, second.readText())
        assertEquals(prior, nested.readText())
        val actual = rule.apply(project)
        assertEquals(preview.changes, actual.changes)
        assertTrue(actual.refusals.isEmpty())
        assertContains(f.readText(), "new BlockPos(value)")
        assertContains(second.readText(), "new BlockPos((net.minecraft.core.Position) (input))")
        assertContains(second.readText(), "new BlockPos((net.minecraft.core.Position) (p))")
        assertEquals(prior, nested.readText())
        assertTrue(rule.apply(project).changes.isEmpty())
    }

    @Test fun allNestedJavaRootsRemainOwnerWitnesses() {
        val f = add("Sample", readPosition)
        val nested = nested()
        val extra = nested.parent.parent.parent.parent.resolve("test/java/different/Shadow.java")
        extra.parent.createDirectories()
        for (declaration in listOf(
            "package net.minecraft.core; class BlockPos {}",
            "package net.minecraft.core; interface Position {}",
            "package net.minecraft.world.phys; class Vec3 {}",
            "package shadow; class net {}",
            "package net.minecraft.core; class Block\\u0050os {}",
        )) {
            extra.writeText(declaration)
            val result = rule.apply(project)
            assertTrue(result.changes.isEmpty(), declaration)
            assertTrue(result.refusals.isNotEmpty())
            assertEquals(readPosition, f.readText())
            assertEquals(declaration, extra.readText())
        }
    }

    @Test fun aDescriptorOrDirectoryNameCannotProveAnArchiveOrForeignLanguage() {
        val f = add("Sample", readPosition)
        val other = nested("includes/standalone")
        val root = project.resolve("src/includes/standalone")
        for (name in listOf("gradle/wrapper/gradle-wrapper.jar", "src/main/java/Other.class",
            "src/main/kotlin/Claim.kt", "lib/extra.JAR", "assets/stuff.zip", "unexpected/Extra.java")) {
            val foreign = root.resolve(name)
            foreign.parent.createDirectories()
            java.nio.file.Files.write(foreign, ByteArray(62076))
            assertTrue(rule.apply(project).changes.isEmpty(), name)
            assertEquals(readPosition, f.readText())
            java.nio.file.Files.delete(foreign)
            if (name.endsWith(".kt")) java.nio.file.Files.delete(foreign.parent)
            assertEquals(1, rule.analyze(project).changes.size)
        }
        java.nio.file.Files.delete(root.resolve("settings.gradle"))
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals("package remote; class Other {}", other.readText())
    }

    @Test fun aNestedSourceGraphIsNotAuthorityForOtherCoordinateOverloads() {
        nested()
        val f = add("Sample", readPosition)
        for (changed in listOf(
            readPosition.replace("core.Position;", "other.Position;"),
            readPosition.replace("class Sample", "class Sample extends Unknown"),
            readPosition.replace("Position value", "Position... value"),
            readPosition.replace("Position value", "Object value"),
            readPosition.replace("Position value", "double value").replace("(value)", "(value, 1, 2)"),
            readPosition.replace("containing(value)", "containing(value())"),
            readPosition.replace("class Sample", "class Sample<Position>"),
            readPosition.replace("class Sample", "class Sample<net>"),
            readPosition.replace("Position value", "Position value, Object BlockPos"),
            readPosition.replace("class Sample", "@Mixin(Object.class) class Sample"),
        )) {
            f.writeText(changed)
            assertTrue(rule.apply(project).changes.isEmpty(), changed)
            assertEquals(changed, f.readText())
        }
    }

    @Test fun anUnprovedCoordinateRemainsHeldAlongsideAnIndependentChange() {
        nested()
        val f = add("Sample", readPosition)
        val g = add("Unknown", readPosition.replace("Sample", "Unknown").replace("Position value", "Object value"))
        val untouched = g.readText()
        val result = rule.apply(project)
        assertEquals(1, result.changes.size)
        assertEquals(1, result.refusals.size)
        assertContains(f.readText(), "new BlockPos(")
        assertEquals(untouched, g.readText())
        assertTrue(rule.apply(project).refusals.isNotEmpty())
    }

    @Test fun changedAndNonMainWitnessesAreNeverPublished() {
        val f = add("Sample", readPosition)
        val peer = nested()
        val state = requireNotNull(Forge1192JavaSources.coordinateWitness(project))
        assertTrue(!Forge1192JavaSources.publishCoordinates(project, state, mapOf(peer to "changed")))
        assertEquals("package remote; class Other {}", peer.readText())
        peer.writeText("package net.minecraft.core; class BlockPos {}")
        assertTrue(!Forge1192JavaSources.publishCoordinates(project, state, mapOf(f to "changed")))
        assertEquals(readPosition, f.readText())
    }

    @Test fun exactPositionDoesNotNeedTheVec3OverloadCast() {
        val f = add("Sample", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Position;
            import net.minecraft.world.phys.Vec3;

            public final class Sample {
                BlockPos one(Position p) { return BlockPos.containing(p); }
                BlockPos two(net.minecraft.core.Position q) { return BlockPos.containing(/* retain */ q); }
                BlockPos three(Vec3 v) { return BlockPos.containing(v); }
            }
        """)
        val before = f.readText()
        val result = rule.apply(project)
        assertEquals(3, result.changes.size)
        assertEquals(before.replace("BlockPos.containing(p)", "new BlockPos(p)")
            .replace("BlockPos.containing(/* retain */ q)", "new BlockPos(/* retain */ q)")
            .replace("BlockPos.containing(v)", "new BlockPos((net.minecraft.core.Position) (v))"), f.readText())
        assertEquals(2, result.changes.count { it.after == "new BlockPos(value)" })
    }

    @Test fun preservesThreeDoubleTargetAndSideEffectsWithOneLocalBridge() {
        val f = add("Axes", """
            package example;
            import net.minecraft.core.BlockPos;
            public final class Axes {
                public interface Source { <N extends Number> N read(); }
                private static int counter;
                public static BlockPos a(Source s) {
                    return BlockPos.containing(s.read() /* first */, counter++, ++counter);
                }
                BlockPos b(int x, int y, int z) { return BlockPos.containing(x,y,z); }
                BlockPos c(double x) { return BlockPos.containing(x++,x,x); }
            }
        """)
        val old = f.readText().replace("\n", "\r\n")
        f.writeText(old)
        val preview = rule.analyze(project)
        assertEquals(3, preview.changes.size)
        assertEquals(old, f.readText())
        assertTrue(preview.errors.isEmpty() && preview.refusals.isEmpty())
        assertEquals(preview, rule.apply(project))
        val emitted = f.readText()
        assertContains(emitted, "modporterFloorCoordinates(s.read() /* first */, counter++, ++counter)")
        assertContains(emitted, "modporterFloorCoordinates(x,y,z)")
        assertContains(emitted, "modporterFloorCoordinates(x++,x,x)")
        assertEquals(1, emitted.split("private static BlockPos modporterFloorCoordinates(").size - 1)
        assertContains(emitted, "(double x, double y, double z) {\r\n        return new BlockPos(x, y, z);")
        assertTrue(!emitted.replace("\r\n", "").contains('\n'))
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals(emitted, f.readText())
    }

    @Test fun retainPositionArgumentTargetAndUseOneBridgeForMultipleExpressions() {
        val f = add("Adapt", """
            package example;
            import net.minecraft.core.BlockPos;
            import java.util.function.UnaryOperator;
            final class Adapt {
                interface Source { <V> V map(UnaryOperator<V> transform); }
                BlockPos a(Source s) { return BlockPos.containing(s.map(p -> p.x() < 0 ? p : null) /* keep */); }
                BlockPos b(Source s) { return BlockPos.containing((s.map(p -> p.y() < p.z() ? null : p))); }
            }
        """)
        val old = f.readText().replace("\n", "\r\n")
        f.writeText(old)
        val dry = rule.analyze(project)
        assertEquals(2, dry.changes.size)
        assertTrue(dry.refusals.isEmpty() && dry.errors.isEmpty())
        assertEquals(old, f.readText())
        assertEquals(dry, rule.apply(project))
        val emitted = f.readText()
        assertContains(emitted, "modporterFloorPosition(s.map(p -> p.x() < 0 ? p : null) /* keep */)")
        assertContains(emitted, "modporterFloorPosition((s.map(p -> p.y() < p.z() ? null : p)))")
        assertEquals(1, emitted.split("private static BlockPos modporterFloorPosition(").size - 1)
        assertContains(emitted, "(net.minecraft.core.Position value) {\r\n        return new BlockPos(value);")
        assertTrue(!emitted.replace("\r\n", "").contains('\n'))
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals(emitted, f.readText())
    }

    @Test fun positionAndTripleBridgesShareOneInsertionAndKeepDirectParameters() {
        val f = add("Mixed", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Position;
            import net.minecraft.world.phys.Vec3;
            class Mixed {
                interface Source { <V> V read(); }
                BlockPos via(Source s) { return BlockPos.containing(s.read()); }
                BlockPos axes(Source s) { return BlockPos.containing(s.read(), 1, 2); }
                BlockPos position(Position p) { return BlockPos.containing(p); }
                BlockPos vec(Vec3 v) { return BlockPos.containing(v); }
            }
        """)
        val result = rule.apply(project)
        assertEquals(4, result.changes.size)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty())
        val emitted = f.readText()
        assertContains(emitted, "modporterFloorPosition(s.read())")
        assertContains(emitted, "modporterFloorCoordinates(s.read(), 1, 2)")
        assertEquals(1, emitted.split("private static BlockPos modporterFloorPosition(").size - 1)
        assertEquals(1, emitted.split("private static BlockPos modporterFloorCoordinates(").size - 1)
        assertContains(emitted, "return new BlockPos(p);")
        assertContains(emitted, "return new BlockPos((net.minecraft.core.Position) (v));")
        assertTrue(rule.apply(project).changes.isEmpty())
        assertEquals(emitted, f.readText())
    }

    @Test fun doNotReuseExistingPositionHelperOrMoveTheClassInitializationBoundary() {
        val head = "package example; import net.minecraft.core.BlockPos; import net.minecraft.core.Position; "
        val source = "interface Source { <V> V map(java.util.function.UnaryOperator<V> f); }"
        val call = "BlockPos.containing(s.map(p -> p.x() < 0 ? null : p))"
        val body = "BlockPos read(Source s) { return $call; }"
        val file = add("Adapt", head + "class Adapt {}")
        for (tail in listOf(
            "class Adapt { $source private static BlockPos modporterFloorPosition(Position p) { return null; } $body }",
            "class Adapt { $source int modporterFloorPosition; $body }",
            "class Adapt { $source static class Inner { $body } }",
            "class Adapt { $source Source s; BlockPos cell = $call; }",
            "class Adapt { $source java.util.function.Supplier<BlockPos> f(Source s) { return () -> $call; } }",
            "class Adapt<T> { $source $body }",
            "import static java.lang.Math.abs; class Adapt { $source $body }",
            "@Deprecated class Adapt { $source $body }",
            "import net.minecraft.client.particle.TextureSheetParticle; class Adapt extends TextureSheetParticle { $source $body }",
        )) {
            val before = head + tail
            file.writeText(before)
            val preview = rule.analyze(project)
            assertEquals(1, preview.refusals.size, tail)
            assertTrue(preview.changes.isEmpty() && preview.errors.isEmpty(), tail)
            assertEquals(before, file.readText())
            assertEquals(preview, rule.apply(project))
            assertEquals(before, file.readText())
        }
    }

    @Test fun directWidePurePrimitivesNeedNoBridge() {
        val f = add("Axes", """
            package example;
            import net.minecraft.core.BlockPos;
            final class Axes {
                BlockPos c(double x, float y, int z) { return BlockPos.containing((x), -y, z); }
                BlockPos d() { return BlockPos.containing(1, -2L, 0); }
                BlockPos e() { return BlockPos.containing(1.0, +2.5f, 0.25); }
            }
        """)
        val old = f.readText()
        assertEquals(3, rule.apply(project).changes.size)
        assertEquals(old.replace("BlockPos.containing", "new BlockPos"), f.readText())
    }

    @Test fun refusesUnprovedBridgeOwnerOrCollisionWithoutRenamingAnything() {
        val head = "package example; import net.minecraft.core.BlockPos; "
        val call = "BlockPos.containing(s++, 2, 3)"
        val body = "static int s; static BlockPos cell() { return $call; }"
        val f = add("Axes", head + "class Axes {}")
        for (unit in listOf(
            "class Axes { int modporterFloorCoordinates; $body }",
            "class Axes { static class Inner { $body } }",
            "class Axes { static int s; static BlockPos pos = $call; }",
            "class Axes { static int s; static Object work() { return (java.util.function.Supplier<BlockPos>) () -> $call; } }",
            "@Deprecated class Axes { $body }",
            "import static java.lang.Math.sin; class Axes { $body }",
            "class Axes<T> { $body }",
        )) {
            val old = head + unit
            f.writeText(old)
            val result = rule.apply(project)
            assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), old)
            assertEquals(1, result.refusals.size, old)
            assertEquals(old, f.readText())
        }
    }

    @Test fun holdOneRiskyCallWithoutLosingIndependentPureCoordinates() {
        val f = add("Axes", """
            package example;
            import net.minecraft.core.BlockPos;
            class Axes {
                static int s;
                static BlockPos p = BlockPos.containing(s++, 2, 3);
                BlockPos read(double x) { return BlockPos.containing(x, 0, 0); }
            }
        """)
        val before = f.readText()
        val dry = rule.analyze(project)
        assertEquals(before, f.readText())
        assertEquals(dry, rule.apply(project))
        assertEquals(1, dry.refusals.size)
        assertEquals(1, dry.changes.size)
        assertEquals(before.replace("BlockPos.containing(x,", "new BlockPos(x,"), f.readText())
    }

    private val dust = """
        package example;
        import net.minecraft.client.particle.TextureSheetParticle;
        import net.minecraft.core.BlockPos;
        abstract class Dust extends TextureSheetParticle {
            Dust(net.minecraft.client.multiplayer.ClientLevel scene) { super(scene, 0D, 1D, 2D); }
            @Override public void tick() {
                BlockPos mark = BlockPos.containing(this.x, this.y, this.z);
            }
        }
    """.trimIndent()

    private fun particleProbe(source: String, allow: Boolean, expected: Int = 1) {
        val f = add("Dust", source)
        val dry = rule.analyze(project)
        assertEquals(source, f.readText())
        assertTrue(dry.errors.isEmpty())
        assertEquals(dry, rule.apply(project))
        if (allow) {
            assertTrue(dry.refusals.isEmpty(), dry.toString())
            assertEquals(expected, dry.changeCount)
            val out = source.replace("BlockPos.containing(", "modporterFloorCoordinates(").removeSuffix("}") +
                "\n    private static BlockPos modporterFloorCoordinates(double x, double y, double z) {\n" +
                "        return new BlockPos(x, y, z);\n    }\n}"
            assertEquals(out, f.readText())
            assertEquals(0, rule.apply(project).changeCount)
        } else {
            assertEquals(0, dry.changeCount)
            assertEquals("forge1192-blockpos-containing", dry.refusals.single().ruleId)
            assertEquals(source, f.readText())
        }
    }

    @Test fun mutableParticleReadsStayBeforeAllocation() = particleProbe(dust, true)

    @Test fun preserveRepeatedOrPermutedAxesAndInternalTrivia() {
        particleProbe(dust.replace("this.x, this.y, this.z", "this.z, this /* x */ .x, this.z"), true)
    }

    @Test fun axesShareOneHostMethodInSourceOrder() {
        val next = "BlockPos other = BlockPos.containing(this.y, this.z, this.x);"
        particleProbe(dust.replace("BlockPos mark", next + "\n        BlockPos mark"), true, 2)
    }

    @Test fun anExplicitFieldStillWinsOverMethodLocalsAndUnrelatedNestedFields() {
        val source = dust.replace("BlockPos mark", "int x = 1; BlockPos mark")
            .replace("    @Override", "    static class Image { double y; }\n    @Override")
        particleProbe(source, true)
    }

    @Test fun allowAnInstanceReturnWithoutAnAnnotation() {
        particleProbe(dust.replace("@Override public void tick()", "BlockPos mark()")
            .replace("BlockPos mark = ", "return "), true)
    }

    @Test fun neverGuessAlternateObjectOrCoordinateComputations() {
        for (slot in listOf("this.x++", "super.x", "Dust.this.x", "this.x + 1", "x", "this.xo", "getX()"))
            particleProbe(dust.replace("this.x", slot), false)
    }

    @Test fun requireAnOrdinaryCurrentInstanceMethod() {
        particleProbe(dust.replace("BlockPos mark = ", "java.util.function.Supplier<BlockPos> s = () -> "), false)
        particleProbe(dust.replace("@Override public void tick()", "static void tick()"), false)
        particleProbe(dust.replace("@Override", "@Deprecated"), false)
        particleProbe(dust.replace("class Dust", "class Dust<T>"), false)
    }

    @Test fun aHiddenFieldOrExistingOverloadPreventsTheBridge() {
        for (slot in listOf("double y;", "int w, z;", "void modporterFloorCoordinates() {}"))
            particleProbe(dust.replace("    @Override", "    $slot\n    @Override"), false)
    }

    @Test fun refuseImportedLookalikesAndStaticWildcardsForTheNewScope() {
        for (slot in listOf("import foreign.Override;", "import java.util.*;", "import static java.lang.Math.sin;"))
            particleProbe(dust.replace("abstract class", "$slot\nabstract class"), false)
    }

    @Test fun erasedProjectParentsOrLocalMarkerAreNotAnSdkWitness() {
        for (peer in listOf("package net.minecraft.client.particle; class Particle {}",
            "package net.minecraft.client.particle; class SingleQuadParticle {}",
            "package example; @interface Override {}")) {
            val q = extra(peer)
            particleProbe(dust, false)
            assertEquals(peer, q.readText())
        }
    }

    @Test fun aPositionReadDoesNotInheritCoordinatePermission() {
        val source = dust.replace("this.x, this.y, this.z", "point()")
        particleProbe(source, false)
    }

    @Test fun keepMixedDirectCoordinatesAndTheRemainingRefusal() {
        val source = dust.replace("BlockPos mark", "BlockPos open = BlockPos.containing(this.x++, 1, 2);\n        BlockPos mark")
        val f = add("Dust", source)
        val dry = rule.analyze(project)
        assertEquals(source, f.readText())
        assertEquals(1, dry.changeCount)
        assertEquals("forge1192-blockpos-containing", dry.refusals.single().ruleId)
        assertEquals(dry, rule.apply(project))
        assertContains(f.readText(), "BlockPos open = BlockPos.containing(this.x++, 1, 2);")
        assertContains(f.readText(), "BlockPos mark = modporterFloorCoordinates(this.x, this.y, this.z);")
    }

    private val listener = """
        package example;
        import net.minecraft.server.level.ServerPlayer;
        import net.minecraft.core.BlockPos;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.eventbus.api.Event;
        @Mod.EventBusSubscriber(modid = Ledger.ID)
        class Ledger {
            static final String ID = "ledger";
            @SubscribeEvent public static void handle(Event event) {}
            private static BlockPos sample(ServerPlayer player) {
                BlockPos mark = BlockPos.containing(player.getEyePosition());
                return mark;
            }
        }
    """.trimIndent()

    private val pointRead = "player.getEyePosition()"
    private val cellRead = "BlockPos.containing($pointRead)"
    private val sampleLine = "BlockPos mark = $cellRead;"
    private val saved = "net.minecraft.core.Position modporterPositionValue1 = $pointRead;"
    private val rebuilt = "BlockPos mark = new BlockPos(modporterPositionValue1);"
    private val sampleOut = listener.replace(sampleLine, "$saved\n        $rebuilt")

    private fun eyeCheck(before: String, after: String? = null, expected: Int = 1) {
        val path = add("Ledger", before)
        val preview = rule.analyze(project)
        assertEquals(before, path.readText())
        assertEquals(preview, rule.apply(project))
        assertTrue(preview.errors.isEmpty() && preview.skipped.isEmpty())
        if (after == null) {
            assertTrue(preview.changes.isEmpty(), before)
            assertEquals("forge1192-blockpos-containing", preview.refusals.single().ruleId)
            assertEquals(before, path.readText())
        } else {
            assertEquals(expected, preview.changeCount)
            assertTrue(preview.refusals.isEmpty())
            assertEquals(after, path.readText())
            assertEquals(0, rule.apply(project).changeCount)
            assertEquals(after, path.readText())
        }
    }

    @Test fun completeCurrentEyeReadBeforeFirstBlockPosUseWithoutAddingListenerMethods() =
        eyeCheck(listener, sampleOut)

    @Test fun preserveScopeOfAnEarlyReturnAndAnInnerBlock() {
        val prefix = "if (player == null) return null;\n        {\n            "
        val before = listener.replace(sampleLine, prefix + sampleLine)
            .replace("return mark;", "    return mark;\n        }")
        eyeCheck(before, before.replace(sampleLine, "$saved\n            $rebuilt"))
    }

    @Test fun preserveDeclarationAndSpacingWithoutMovingTheOuterComments() {
        val get = "player /* eyes */ .getEyePosition()"
        val before = listener.replace(sampleLine, "final BlockPos mark = BlockPos.containing(/* pos */ $get /* once */);")
        val replacement = saved.replace(pointRead, get) +
            "\n        final BlockPos mark = new BlockPos(/* pos */ modporterPositionValue1 /* once */);"
        eyeCheck(before, listener.replace(sampleLine, replacement))
    }

    @Test fun multipleEyeReadsStayOnSeparateStatements() {
        val second = sampleLine.replace("mark", "next")
        val before = listener.replace(sampleLine, "$sampleLine\n        $second")
        val index = "modporterPositionValue1"
        val next = "$saved\n        $rebuilt".replace(index, "modporterPositionValue2").replace("mark", "next")
        eyeCheck(before, sampleOut.replace(rebuilt, "$rebuilt\n        $next"), 2)
    }

    @Test fun supportTheClosedNativeEyeReceiverChainOnly() {
        for (owner in listOf("net.minecraft.world.entity.Entity", "net.minecraft.world.entity.LivingEntity",
            "net.minecraft.world.entity.player.Player")) {
            fun update(value: String) = value.replace("net.minecraft.server.level.ServerPlayer", owner)
                .replace("ServerPlayer player", owner.substringAfterLast('.') + " player")
            eyeCheck(update(listener), update(sampleOut))
        }
    }

    @Test fun noRebindingOrBroaderPermissionForOtherArguments() {
        for (bad in listOf("other.getEyePosition()", "player.getEyePosition(1F)", "player.position()",
            "player.<Object>getEyePosition()", "pick(player)", "(player.getEyePosition())", "this.player.getEyePosition()"))
            eyeCheck(listener.replace(pointRead, bad))
        eyeCheck(listener.replace("ServerPlayer player", "ServerPlayer... player"))
    }

    @Test fun doNotCrossConditionalOrDeclaratorBoundaries() {
        for (bad in listOf("BlockPos a = null, mark = $cellRead;", "var mark = $cellRead;",
            "BlockPos mark = player == null ? null : $cellRead;",
            "BlockPos mark = null; mark = $cellRead;",
            "java.util.function.Supplier<BlockPos> p = () -> $cellRead; BlockPos mark = p.get();",
            "for (BlockPos mark = $cellRead; player != null;) break;"))
            eyeCheck(listener.replace(sampleLine, bad))
    }

    @Test fun noInsertionOverAnEarlierTokenOnTheSameLine() {
        eyeCheck(listener.replace(sampleLine, "int a = 1; $sampleLine"))
        eyeCheck(listener.replace(sampleLine, "/* guard */ $sampleLine"))
    }

    @Test fun generatedLocalMustBeFreshEvenAgainstASeparateBranch() {
        eyeCheck(listener.replace(sampleLine, "$sampleLine\n        if (player != null) { int modporterPositionValue1 = 1; }"))
        eyeCheck(listener.replace("class Ledger {", "class Ledger { int modporterPositionValue2;"))
    }

    @Test fun requireTheExactNativeSubscriptionOwnerAndNoOtherAnnotation() {
        for (bad in listOf(listener.replace("fml.common.Mod", "fml.common.Other"),
            listener.replace("eventbus.api.SubscribeEvent", "eventbus.api.Peer"),
            listener.replace("public static void handle", "public void handle"),
            listener.replace("@SubscribeEvent", "@Deprecated"),
            listener.replace("class Ledger {", "@Deprecated class Ledger {"),
            listener.replace("class Ledger {", "class Ledger<T> {"),
            listener.replace("private static BlockPos sample", "private BlockPos sample")))
            eyeCheck(bad)
    }

    @Test fun aSecondaryRootCannotRedefineTheGetterChainOrMarker() {
        for (owner in listOf("net.minecraft.world.entity.Entity", "net.minecraft.world.entity.LivingEntity",
            "net.minecraft.world.entity.player.Player", "net.minecraft.server.level.ServerPlayer", "net.minecraft.world.phys.Vec3",
            "net.minecraftforge.fml.common.Mod", "net.minecraftforge.eventbus.api.SubscribeEvent")) {
            val peer = "package " + owner.substringBeforeLast('.') + "; class " + owner.substringAfterLast('.') + " {}"
            val f = extra(peer)
            eyeCheck(listener)
            assertEquals(peer, f.readText())
        }
    }

    @Test fun unrelatedPackageSpellingStillAllowsTheNativeReceiver() {
        val f = extra("package nearby; class ServerPlayer {}")
        eyeCheck(listener, sampleOut)
        assertEquals("package nearby; class ServerPlayer {}", f.readText())
    }

    @Test fun noExtraApprovalForADifferentPositionReadOrForTriples() {
        eyeCheck(listener.replace(pointRead, "player.getX(), player.getY(), player.getZ()"))
        eyeCheck(listener.replace(pointRead, "other()"))
    }

    @Test fun preserveTheUnclaimedPositionWhileReportingOneDirectProjection() {
        val other = "return BlockPos.containing(player.getEyePosition(0.5F));"
        val file = add("Ledger", listener.replace("return mark;", other))
        val dry = rule.analyze(project)
        assertEquals(1, dry.changeCount)
        assertEquals("forge1192-blockpos-containing", dry.refusals.single().ruleId)
        assertEquals(dry, rule.apply(project))
        assertEquals(sampleOut.replace("return mark;", other), file.readText())
    }

    private val shelfText = """
        package storage;
        import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraft.world.level.block.state.BlockState;
        public abstract class Shelf extends BaseContainerBlockEntity {
            protected Shelf(BlockEntityType<?> type, BlockPos pos, BlockState state) { super(type, pos, state); }
        }
    """.trimIndent()

    private val binLine = "var mark = BlockPos.containing(site).mutable();"
    private val binText = """
        package example;
        import storage.Shelf;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Position;
        import net.minecraft.world.phys.Vec3;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraft.world.level.block.state.BlockState;
        public abstract class Bin extends Shelf {
            protected Bin(BlockEntityType<?> type, BlockPos pos, BlockState state) { super(type, pos, state); }
            public BlockPos mark(Vec3 input) {
                var site = input;
                inspect(site);
                $binLine
                return mark;
            }
            protected abstract void inspect(Position p);
        }
    """.trimIndent()
    private val bound = "final net.minecraft.core.Position modporterPositionValue1 = site;"
    private val moved = "var mark = new BlockPos(modporterPositionValue1).mutable();"
    private val binOut = binText.replace(binLine, "$bound\n        $moved")

    private fun checkBin(
        before: String, after: String? = null, base: String = shelfText, changes: Int = 1,
        pending: Boolean = false, sibling: String = "package remote; class Other {}",
    ) {
        val file = project.resolve("src/main/java/example/Bin.java")
        file.parent.createDirectories()
        file.writeText(before)
        val shelf = project.resolve("src/main/java/storage/Shelf.java")
        shelf.parent.createDirectories()
        shelf.writeText(base)
        val peer = nested()
        peer.writeText(sibling)
        val preview = rule.analyze(project)
        assertEquals(before, file.readText())
        assertEquals(preview, rule.apply(project))
        assertTrue(preview.errors.isEmpty() && preview.skipped.isEmpty())
        assertEquals(if (after == null) 0 else changes, preview.changeCount)
        if (after == null || pending) {
            assertEquals("forge1192-blockpos-containing", preview.refusals.single().ruleId)
        } else {
            assertTrue(preview.refusals.isEmpty())
        }
        assertEquals(after ?: before, file.readText())
        assertEquals(base, shelf.readText())
        assertEquals(sibling, peer.readText())
        assertEquals(0, rule.apply(project).changeCount)
        assertEquals(after ?: before, file.readText())
    }

    @Test fun aContainerLocalIsReadAfterTheInterveningStatementAndBeforeAllocation() {
        checkBin(binText, binOut)
    }

    @Test fun explicitPositionLocalStaysOnTheInterfaceConstructor() {
        fun plain(s: String) = s.replace("var site", "Position site")
            .replace("var mark", "BlockPos mark").replace(".mutable()", "")
        checkBin(plain(binText), plain(binOut))
    }

    @Test fun aDirectNativeContainerCanKeepItsSingleProducerEvaluation() {
        fun direct(s: String) = s.replace("storage.Shelf", "net.minecraft.world.level.block.entity.BaseContainerBlockEntity")
            .replace("extends Shelf", "extends BaseContainerBlockEntity")
            .replace("var site = input", "var site = next(input)")
            .replace("void inspect(Position p);", "void inspect(Position p);\n    protected abstract Vec3 next(Vec3 p);")
        checkBin(direct(binText), direct(binOut))
    }

    @Test fun distinctCoordinateStatementsKeepIndependentSlotsAndLineEndings() {
        val extra = "BlockPos end = BlockPos.containing(site);"
        val out = bound.replace("Value1", "Value2") + "\n        BlockPos end = new BlockPos(modporterPositionValue2);"
        fun pair(s: String, line: String) = s.replace("return mark;", "$line\n        return end;").replace("\n", "\r\n")
        checkBin(pair(binText, extra), pair(binOut, out), changes = 2)
    }

    @Test fun aSeparateUnresolvedReadStillLeavesItsOwnNestedRefusal() {
        fun extra(s: String) = s.replace("return mark;", "return BlockPos.containing(input);")
        checkBin(extra(binText), extra(binOut), pending = true)
    }

    @Test fun inheritedSameNamedValueIsNotTheImportedFactory() {
        checkBin(binText, base = shelfText.replace("protected Shelf(",
            "protected static Resolver BlockPos;\n    protected static class Resolver { public BlockPos containing(net.minecraft.core.Position value) { return null; } }\n    protected Shelf("))
    }

    @Test fun duplicateProjectParentUnderAnotherFileNameIsNotEvidence() {
        checkBin(binText, sibling = "package storage; class Shelf {}")
    }

    @Test fun foreignSameSpellingOfTheProjectParentDoesNotBlockConversion() {
        checkBin(binText, binOut, sibling = "package remote; class Shelf {}")
    }

    @Test fun projectOwnedContainerFamilyStopsTheNativeAncestryProof() {
        checkBin(binText, sibling = "package net.minecraft.world.level.block.entity; class BlockEntity {}")
    }

    @Test fun nestedMemberReplacingTheNativePackageRootIsNotUsedForASlot() {
        checkBin(binText, base = shelfText.replace("protected Shelf(", "protected static class net {}\n    protected Shelf("))
    }

    @Test fun generatedCoordinateNamesCannotShadowAnExistingBinding() {
        checkBin(binText.replace("inspect(site);", "int modporterPositionValue1 = 0;"))
    }

    @Test fun anExpressionInsteadOfAStableLocalStaysUntouched() {
        checkBin(binText.replace("containing(site)", "containing(site == null ? input : site)"))
    }

    @Test fun doNotLiftPositionReadsAboveAnotherDeclarator() {
        checkBin(binText.replace("var mark", "BlockPos first = BlockPos.ZERO, mark"))
    }

    @Test fun doNotLiftPositionReadsOutOfADeferredBody() {
        checkBin(binText.replace(binLine,
            "java.util.function.Supplier<BlockPos> next = () -> BlockPos.containing(site);\n        var mark = next.get();"))
    }

    @Test fun aFieldIsNotAnAlreadyEvaluatedLocalArgument() {
        checkBin(binText.replace("var site = input;", "site = input;").replace("public BlockPos mark", "Vec3 site;\n    public BlockPos mark"))
    }

    @Test fun doNotGuessAnUnresolvedSuperclass() {
        checkBin(binText, base = shelfText.replace("extends BaseContainerBlockEntity", "extends MissingAncestor"))
    }

    private fun withPeer(s: String, member: String) =
        s.replace("public BlockPos mark(", "$member\n    public BlockPos mark(")

    @Test fun parameterOfAnUnrelatedOverrideDoesNotCaptureThePositionPackage() {
        val peer = "@Override public boolean equals(Object net) { return this == net; }"
        checkBin(withPeer(binText, peer), withPeer(binOut, peer))
    }

    @Test fun directContainerMethodWithASiblingParameterStillCapturesThePositionRead() {
        fun direct(s: String) = withPeer(s, "protected abstract void notifyPeer(Object net);")
            .replace("storage.Shelf", "net.minecraft.world.level.block.entity.BaseContainerBlockEntity")
            .replace("extends Shelf", "extends BaseContainerBlockEntity")
        checkBin(direct(binText), direct(binOut))
    }

    @Test fun packageRootInTheActiveMethodDoesNotBorrowASiblingExemption() {
        checkBin(withPeer(binText.replace("input", "net"), "void peer(int net) {}"))
    }

    @Test fun aMemberSurvivesTheDisjointParameterFilter() {
        checkBin(withPeer(binText, "private Object net;\n    void peer(Object net) {}"))
    }

    @Test fun aNestedLambdaIsNotADirectSiblingParameter() {
        checkBin(withPeer(binText, "java.util.function.Function<Object,Object> f() { return net -> net; }"))
    }

    @Test fun anInheritedTypeIsNotASiblingParameter() {
        checkBin(withPeer(binText, "void peer(Object net) {}"), base =
            shelfText.replace("protected Shelf(", "protected static class net {}\n    protected Shelf("))
    }

    @Test fun aSingleTypeImportIsNotRemovedByTheParameterProof() {
        val peer = project.resolve("src/main/java/peer/net.java")
        peer.parent.createDirectories()
        peer.writeText("package peer; public class net {}")
        checkBin(withPeer(binText, "void peer(int net) {}").replace("package example;",
            "package example;\nimport peer.net;"))
    }

    @Test fun anUnrelatedMethodVariableIsNotTreatedAsAFormalParameter() {
        checkBin(withPeer(binText, "void peer(Object value) { Object net = value; }"))
    }

    private val survey = """
        package example;
        import net.minecraft.core.*;
        public interface Survey {
            record Cell(double x, double y, double z) {
                public BlockPos key() {
                    return BlockPos.containing(x, y, z);
                }
            }
        }
    """.trimIndent()

    private val tripleBridge = """
        |        private static BlockPos modporterFloorCoordinates(double x, double y, double z) {
        |            return new BlockPos(x, y, z);
        |        }
    """.trimMargin()
    private val surveyOut = survey.replace("BlockPos.containing", "modporterFloorCoordinates")
        .replace("\n    }\n}", "\n$tripleBridge\n    }\n}")

    private fun checkSurvey(src: String, expected: String? = null, changes: Int = 1, pending: Boolean = false) {
        val path = project.resolve("src/main/java/example/Survey.java")
        path.parent.createDirectories()
        path.writeText(src)
        val preview = rule.analyze(project)
        assertEquals(src, path.readText())
        assertEquals(preview, rule.apply(project))
        assertTrue(preview.errors.isEmpty() && preview.skipped.isEmpty())
        assertEquals(if (expected == null) 0 else changes, preview.changes.size)
        assertEquals(if (pending) 1 else 0, preview.refusals.size)
        assertEquals(expected ?: src, path.readText())
    }

    @Test fun recordLocalBridgeKeepsConversionsOnTheInitializedRecord() {
        checkSurvey(survey, surveyOut)
        val already = rule.apply(project)
        assertTrue(already.changes.isEmpty() && already.refusals.isEmpty())
    }

    @Test fun explicitNativeOwnerAlsoRetainsThreeDoubleInferenceForInts() {
        nested()
        fun ints(s: String) = s.replace("core.*", "core.BlockPos").replace("(x, y, z);", "(1, 2, 3);")
            .replace("new BlockPos(1, 2, 3)", "new BlockPos(x, y, z)")
        checkSurvey(ints(survey), ints(surveyOut))
    }

    @Test fun nestedRecordKeepsNativeWildcardNeighborAndCrLf() {
        nested()
        fun axes(s: String) = s.replace("core.*;", "core.*;\nimport net.minecraft.world.phys.*;")
            .replace("(x, y, z);", "(Math.nextDown(x), /* next */ y, -z);")
            .replace("new BlockPos(Math.nextDown(x), /* next */ y, -z)", "new BlockPos(x, y, z)")
            .replace("\n", "\r\n")
        checkSurvey(axes(survey), axes(surveyOut))
    }

    @Test fun returnAndVarInitializerShareOnlyTheRecordBridge() {
        fun twice(s: String, factory: String) = s.replace("public BlockPos key()", """
            |public int quantize() {
            |            var key = $factory(-x, y + 1, z);
            |            return key.getZ();
            |        }
            |        public BlockPos key()""".trimMargin())
        checkSurvey(twice(survey, "BlockPos.containing"), twice(surveyOut, "modporterFloorCoordinates"), 2)
    }

    @Test fun twoDistinctRecordsGetOneBridgeEach() {
        fun both(s: String) = s.dropLast(1) + s.substringAfter("interface Survey {\n").replace("record Cell", "record Point")
        checkSurvey(both(survey), both(surveyOut), 2)
    }

    @Test fun genericArgumentsStillSeeADoubleContextInOriginalOrder() {
        fun poly(s: String) = s.replace("public BlockPos key()", """
            |private static <T> T get(int index) { throw new IllegalStateException(); }
            |        public BlockPos key()""".trimMargin())
            .replace("(x, y, z);", "(get(1), get(2), get(3));")
            .replace("new BlockPos(get(1), get(2), get(3))", "new BlockPos(x, y, z)")
        checkSurvey(poly(survey), poly(surveyOut))
    }

    @Test fun anotherFileInThisPackageWinsOverTheStar() {
        add("Alias", "package example; class BlockPos { static BlockPos containing(double a, double b, double c) { return null; } }")
        checkSurvey(survey)
    }

    @Test fun projectTypeInTheOtherStarIsNotProofOfANativeBinding() {
        extra("package net.minecraft.world.phys; class BlockPos {}")
        checkSurvey(survey.replace("core.*;", "core.*;\nimport net.minecraft.world.phys.*;"))
    }

    @Test fun explicitlyImportedProjectOwnerWinsOverNativeStar() {
        extra("package foreign; public class BlockPos { public static BlockPos containing(double x,double y,double z){return null;} }")
        checkSurvey(survey.replace("core.*;", "core.*;\nimport foreign.BlockPos;"))
    }

    @Test fun exactNativeFqnDeclaredByTheProjectIsNotTheSdk() {
        extra("package net.minecraft.core; class BlockPos {}")
        checkSurvey(survey)
    }

    @Test fun recordComponentCanCaptureTheCoordinateReceiver() {
        checkSurvey(survey.replace("double z)", "double z, Grid BlockPos)")
            .replace("record Cell", "interface Grid { BlockPos containing(double x,double y,double z); }\n    record Cell"))
    }

    @Test fun implementedRecordContractMayContributeAForeignMember() {
        checkSurvey(survey.replace("double z) {", "double z) implements java.io.Serializable {"))
    }

    @Test fun theEnclosingInterfaceMustNotInheritANamespace() {
        add("Root", "package example; interface Root {}")
        checkSurvey(survey.replace("interface Survey", "interface Survey extends Root"))
    }

    @Test fun existingRecordHelperIsNeverOverloadedOrCalled() {
        nested()
        checkSurvey(survey.replace("core.*", "core.BlockPos")
            .replace("public BlockPos key()", "$tripleBridge\n        public BlockPos key()"), pending = true)
    }

    @Test fun recordLambdaIsNotATopLevelReturn() {
        nested()
        checkSurvey(survey.replace("core.*", "core.BlockPos").replace("public BlockPos key()",
            "public java.util.function.Supplier<BlockPos> key()").replace("return BlockPos", "return () -> BlockPos"),
            pending = true)
    }

    @Test fun unprovedNeighborRetainsTheOpenGraphReason() {
        nested()
        fun mixed(s: String) = s.replace("public BlockPos key()", """
            |public BlockPos other(net.minecraft.core.Position value) { return BlockPos.containing(value); }
            |        public BlockPos key()""".trimMargin())
        checkSurvey(mixed(survey), mixed(surveyOut), pending = true)
    }

    private val itemSource = """
        package example;
        import net.minecraft.core.*;
        import net.minecraft.world.item.BlockItem;
        import net.minecraft.world.level.block.Block;
        public final class Guide extends BlockItem {
            public Guide(Block block, Properties properties) { super(block, properties); }
            public int sample(double a, double b, double c) {
                var cell = BlockPos.containing(a, b, c);
                return cell.getY();
            }
        }
    """.trimIndent()

    private val itemHelper = """
        |    private static BlockPos modporterFloorCoordinates(double x, double y, double z) {
        |        return new BlockPos(x, y, z);
        |    }
    """.trimMargin()

    private fun convertedItem(source: String) =
        source.dropLast(1).replace("BlockPos.containing", "modporterFloorCoordinates") + itemHelper + "\n}"

    private fun checkItem(source: String, target: String? = null, count: Int = 1, refusals: Int = 0) {
        val file = project.resolve("src/main/java/example/Guide.java")
        file.parent.createDirectories()
        file.writeText(source)
        val preview = rule.analyze(project)
        assertEquals(source, file.readText())
        assertEquals(preview, rule.apply(project))
        assertTrue(preview.errors.isEmpty() && preview.skipped.isEmpty())
        assertEquals(refusals, preview.refusals.size)
        assertEquals(if (target == null) 0 else count, preview.changes.size)
        assertEquals(target ?: source, file.readText())
    }

    @Test fun instanceLocalKeepsTheFactoryDoubleContextAndIsIdempotent() {
        checkItem(itemSource, convertedItem(itemSource))
        val repeat = rule.apply(project)
        assertTrue(repeat.changes.isEmpty() && repeat.refusals.isEmpty())
    }

    @Test fun neighboringContextAndPhysicsStarsKeepOneClassLocalBridge() {
        nested()
        val text = itemSource.replace("core.*;", """
            |core.*;
            |import net.minecraft.world.item.context.*;
            |import net.minecraft.world.phys.*;
        """.trimMargin()).replace("return cell.getY();", """
            |var upper = BlockPos.containing(Math.nextDown(a), b + 1, c);
            |        return upper.getY() - cell.getY();
        """.trimMargin())
        checkItem(text, convertedItem(text), count = 2)
    }

    @Test fun itemOverrideMayUseLocalsWithoutEnteringItsSiblingClass() {
        nested()
        val text = itemSource.substringBefore("    public int sample") + """
            |    @Override public net.minecraft.world.InteractionResult useOn(net.minecraft.world.item.context.UseOnContext ctx) {
            |        var p = ctx.getClickLocation();
            |        var cell = BlockPos.containing(p.x, p.y, p.z);
            |        return net.minecraft.world.InteractionResult.PASS;
            |    }
            |    private static final class Other extends java.util.ArrayList<String> {}
            |}
        """.trimMargin()
        checkItem(text, convertedItem(text))
    }

    @Test fun itemMixedAndBoxedArgumentsDoNotResolveAnIntegerOverload() {
        val text = itemSource.replace("double a, double b, double c", "Integer a, Byte b, Short c")
        checkItem(text, convertedItem(text))
    }

    @Test fun itemExplicitIntegerLiteralsAndCommentsKeepTheirExactLineEndings() {
        nested()
        val text = itemSource.replace("core.*", "core.BlockPos").replace("(a, b, c)", "(1, /* axis */ 2, -3)")
        checkItem(text.replace("\n", "\r\n"), convertedItem(text).replace("\n", "\r\n"))
    }

    @Test fun itemArgumentReadsAreNotCopiedOrMovedIntoTheConstructor() {
        val text = itemSource.replace("public int sample", "private double read(int i) { return i; }\n    public int sample")
            .replace("(a, b, c)", "(read(1), read(2), read(3))")
        checkItem(text, convertedItem(text))
    }

    @Test fun itemConstructorAndDeferredSupplierAreOutsideTheInstanceLocalProof() {
        checkItem(itemSource.replace("super(block, properties);",
            "super(block, properties); var p = BlockPos.containing(1, 2, 3);")
            .replace("var cell =", "java.util.function.Supplier<BlockPos> cell = () ->")
            .replace("cell.getY()", "cell.get().getY()"))
    }

    @Test fun extraItemContractMayIntroduceAnInheritedValue() {
        checkItem(itemSource.replace("extends BlockItem", "extends BlockItem implements java.io.Serializable"))
    }

    @Test fun itemClassMustNotStandForAnUnknownIndirectOwner() {
        checkItem(itemSource.replace("net.minecraft.world.item.BlockItem", "other.BlockItem"))
    }

    @Test fun itemMemberCanRebindTheCoordinateReceiver() {
        checkItem(itemSource.replace("public int sample", """
            |interface Points { BlockPos containing(double a, double b, double c); }
            |    private Points BlockPos;
            |    public int sample
        """.trimMargin()))
    }

    @Test fun itemOwnerCensusRejectsSameFqnParentInAnExtraRoot() {
        extra("package net.minecraft.world.item; class Item {}")
        checkItem(itemSource)
    }

    @Test fun itemOwnerCensusIncludesForgeInjectedContracts() {
        extra("package net.minecraftforge.common.extensions; interface IForgeItem {}")
        checkItem(itemSource)
    }

    @Test fun itemOwnerCensusIncludesVersionSpecificContracts() {
        extra("package net.minecraft.world.flag; interface FeatureElement {}")
        checkItem(itemSource)
    }

    @Test fun itemContextStarCanHaveACompetingTypeInAnotherSourceRoot() {
        extra("package net.minecraft.world.item.context; class BlockPos {}")
        checkItem(itemSource.replace("core.*;", "core.*;\nimport net.minecraft.world.item.context.*;"))
    }

    @Test fun staticItemUseDoesNotInheritTheInstanceProof() {
        checkItem(itemSource.replace("public int sample", "public static int sample"))
    }

    @Test fun nestedClassDoesNotBorrowItsOuterItemBinding() {
        checkItem(itemSource.replace("public int sample", "static class Scope {\n    public int sample") + "\n}")
    }

    @Test fun unverifiedStarCannotResolveItemCoordinateType() {
        checkItem(itemSource.replace("core.*;", "core.*;\nimport other.*;"))
    }

    @Test fun itemHelperCollisionKeepsTheNestedGraphRefusal() {
        nested()
        val text = itemSource.replace("core.*", "core.BlockPos").dropLast(1) + itemHelper + "\n}"
        checkItem(text, refusals = 1)
    }

    @Test fun conditionalLocalInItemKeepsTheOriginalDiagnostic() {
        nested()
        val text = itemSource.replace("core.*", "core.BlockPos").replace("var cell", "if (a > b) { var cell")
            .replace("return cell.getY();", "return cell.getY(); } return -1;")
        checkItem(text, refusals = 1)
    }

    @Test fun itemProofNeverConsumesUnrelatedPositionCallsInTheSameMethod() {
        nested()
        val other = "var other = BlockPos.containing(new net.minecraft.world.phys.Vec3(a, b, c));"
        fun mixed(s: String) = s.replace("return cell.getY();", "$other\n        return cell.getY();")
        checkItem(mixed(itemSource), mixed(convertedItem(itemSource)), refusals = 1)
    }

    private val matchCall = "BlockPos.containing(point)"
    private val matchSource = """
        package example.queries;
        import net.minecraft.core.*;
        import net.minecraft.world.phys.*;
        public final class Queries {
            interface Source { Vec3 read(); Object key(); boolean live(); }
            interface Sink { void test(boolean predicate, String context); }
            public static void check(Source source, Sink sink) {
                var point = source.read();
                sink.test(source.key().equals($matchCall) && source.live(), "in range");
            }
        }
    """.trimIndent()

    private fun matched(text: String): String {
        val local = "modporterPositionValue1"
        return text.replace("        sink.test(", "        final net.minecraft.core.Position $local = point;\n        sink.test(")
            .replace(matchCall, "new BlockPos($local)")
    }

    private fun matchCheck(source: String, expected: String? = null, refusals: Int = 0) {
        val input = project.resolve("src/main/java/example/queries/Queries.java")
        input.parent.createDirectories()
        input.writeText(source)
        val dry = rule.analyze(project)
        assertEquals(source, input.readText())
        assertEquals(dry, rule.apply(project))
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty())
        assertEquals(refusals, dry.refusals.size)
        assertEquals(if (expected == null) 0 else 1, dry.changes.size)
        assertEquals(expected ?: source, input.readText())
    }

    @Test fun equalityOperandLeavesReceiverAndShortCircuitInPlace() {
        matchCheck(matchSource, matched(matchSource))
        assertTrue(rule.apply(project).changes.isEmpty())
    }

    @Test fun typedSlotIsFinalEvenWhenTheFactoryIsTheReceiver() {
        nested()
        val text = matchSource.replace("source.key().equals($matchCall) && source.live()", "$matchCall.equals(source.key())")
            .replace("public static void", "private static void")
        matchCheck(text, matched(text))
    }

    @Test fun directLocalOfAnInnerLoopIsCapturedInThatIteration() {
        val text = matchSource.replace("var point", "for (int i=0; i<2; ++i) {\n        var point")
            .replace("\"in range\");", "\"in range\");\n        }")
        matchCheck(text, matched(text))
    }

    @Test fun annotatedScannerGetsNoExtraCallableMember() {
        nested()
        val text = matchSource.replace("public final class", """
            |import net.minecraftforge.gametest.*;
            |import net.minecraft.gametest.framework.*;
            |@GameTestHolder("sample") @PrefixGameTestTemplate(false)
            |public final class
        """.trimMargin()).replace("public static void", "@GameTest(template=\"sample\") public static void")
        matchCheck(text, matched(text))
    }

    private fun matchSibling(declaration: String) {
        val file = project.resolve("src/main/java/example/meta/Info.java")
        file.parent.createDirectories()
        file.writeText("package example.meta; public class Info {} $declaration")
    }

    private val matchWithSibling = matchSource.replace("core.*;", "core.*;\nimport example.meta.*;")

    @Test fun actualSiblingPackageHasAClosedTypeInventory() {
        matchSibling("")
        matchCheck(matchWithSibling, matched(matchWithSibling))
    }

    @Test fun aSiblingPackageSpellingAloneProvesNothing() {
        matchCheck(matchWithSibling)
    }

    @Test fun competingStarTypeInASecondaryDeclarationBlocksConversion() {
        matchSibling("class BlockPos {}")
        matchCheck(matchWithSibling)
    }

    @Test fun displacedSamePackageTypeWinsOverCoreStar() {
        extra("package example.queries; class BlockPos {}")
        matchCheck(matchSource)
    }

    @Test fun displacedTypeCannotCaptureTheQualifiedPositionRoot() {
        extra("package example.queries; class net {}")
        matchCheck(matchSource)
    }

    @Test fun positionFromAnotherJavaSourceSetIsNotTheNativeContract() {
        extra("package net.minecraft.core; public interface Position {}")
        matchCheck(matchSource)
    }

    @Test fun selectorThatCanBeANestedTypeIsNotAStarPackage() {
        extra("package net.minecraft; class core { public static class BlockPos {} }")
        matchCheck(matchSource)
    }

    @Test fun noPositionCaptureAtAnInheritedFieldAccess() {
        matchCheck(matchSource.replace("Queries {", "Queries extends Registry {"))
    }

    @Test fun otherStaticValueIsNotANativeClass() {
        matchCheck(matchSource.replace("core.*;", "core.*;\nimport static registry.Keys.BlockPos;"))
    }

    @Test fun localNameCannotMaskAnyUseLaterInTheBlock() {
        matchCheck(matchSource.replace("var point", "int modporterPositionValue1 = 0;\n        var point"))
    }

    @Test fun equalityAfterAnAssignmentDoesNotReadItsOldOperand() {
        matchCheck(matchSource.replace("source.key().equals", "(point = source.read()).equals"))
    }

    @Test fun enclosingCallbackDoesNotUseTheStaticMethodProof() {
        matchCheck(matchSource.replace("sink.test(", "Runnable r = () -> sink.test("))
    }

    @Test fun argumentProducerIsNeverHoistedAcrossEqualityReceiver() {
        matchCheck(matchSource.replace(matchCall, "BlockPos.containing(source.read())"))
    }

    @Test fun earlierBranchIsNotAnUnconditionalPositionBoundary() {
        matchCheck(matchSource.replace("source.key().equals($matchCall) && source.live()",
            "source.live() && source.key().equals($matchCall)"))
    }

    @Test fun twoFactoriesDoNotShareOrReorderASlot() {
        matchCheck(matchSource.replace("source.key().equals", "$matchCall.equals"))
    }

    @Test fun partialComparisonInNestedGraphPreservesTheOpenDiagnostic() {
        nested()
        fun extraCall(text: String) = text.replace("var point", "var side = BlockPos.containing(source.read());\n        var point")
        matchCheck(extraCall(matchSource), extraCall(matched(matchSource)), refusals = 1)
    }
}
