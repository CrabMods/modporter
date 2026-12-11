package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeCornersTest {
    @TempDir lateinit var root: Path
    private fun selected(): com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge namespace inputs")
        val marker=Files.writeString(root.resolve("corner.marker"),
            (listOf(Forge1165NativeNamespacePass.cornerProfile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectCorners=true))
    }
    private fun install(file:String,text:String):Path {
        val p=root.resolve("src/main/java/geometry").resolve(file)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    @Test fun twoFreshNativeThreeIntCoordinatesRetainTheOperandSource() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.util.math.vector.Vector3i;
            public final class Corners {
                private static final StringBuilder TRACE = new StringBuilder();
                private static String stop;
                private static int coordinate(String name,int value) {
                    if(TRACE.length()!=0) TRACE.append(',');
                    TRACE.append(name);
                    if(name.equals(stop)) throw new IllegalStateException(name);
                    return value;
                }
                static Object evaluate() {
                    return new MutableBoundingBox(
                        new BlockPos(coordinate("aX", 3), coordinate("aY", -11), coordinate("aZ", 17)),
                        new Vector3i(coordinate("bX", -13), coordinate("bY", 5), coordinate("bZ", 0)));
                }
                public static void main(String[] ignored) {
                    if(evaluate()==null||!TRACE.toString().equals("aX,aY,aZ,bX,bY,bZ")) throw new AssertionError(TRACE.toString());
                    System.out.println("ORDINARY " + TRACE);
                    TRACE.setLength(0);stop="bY";
                    try { evaluate();throw new AssertionError("expected operand to throw"); }
                    catch(IllegalStateException exact) {
                        if(!"bY".equals(exact.getMessage())||!TRACE.toString().equals("aX,aY,aZ,bX,bY"))throw new AssertionError(TRACE.toString());
                        System.out.println("EXCEPTION " + exact.getMessage() + " " + TRACE);
                    }
                }
            }
        """.trimIndent()+"\n"
        val file=install("Corners.java",raw)
        val dry=pass.analyze(root)
        assertEquals(0,dry.errorCount)
        assertEquals(1,dry.changeCount)
        assertEquals(listOf(Forge1165NativeNamespacePass.cornerProfile),dry.acceptedMatches)
        assertTrue(dry.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
        val applied=pass.apply(root)
        assertEquals(0,applied.errorCount)
        assertEquals(1,applied.changeCount)
        val transformed=Files.readString(file)
        assertTrue("net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(" in transformed)
        assertTrue("new net.minecraft.core.BlockPos(coordinate(\"aX\", 3), coordinate(\"aY\", -11), coordinate(\"aZ\", 17))" in transformed)
        assertTrue("new net.minecraft.core.Vec3i(coordinate(\"bX\", -13), coordinate(\"bY\", 5), coordinate(\"bZ\", 0))" in transformed)
    }

    @Test fun changingOpenNativeGettersProduceAnExplicitRefusalAndNoWrite() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MutableBoundingBox;
            import net.minecraft.util.math.vector.Vector3i;
            class Open {
                static final class Changing extends Vector3i {
                    int xCount,yCount,zCount;
                    Changing(){super(0,0,0);}
                    @Override public int getX(){return ++xCount==1?12:-9;}
                    @Override public int getY(){return ++yCount==1?24:-17;}
                    @Override public int getZ(){return ++zCount==1?36:-21;}
                }
                static Object evaluate() {
                    return new MutableBoundingBox(new Changing(),new Changing());
                }
            }
        """.trimIndent()+"\n"
        val file=install("Open.java",raw)
        val result=pass.apply(root)
        assertEquals(1,result.errorCount)
        assertEquals(0,result.changeCount)
        assertEquals(Forge1165NativeNamespacePass.cornerProfile,result.refusals.single().ruleId)
        assertTrue("corner reads are open" in result.refusals.single().reason)
        assertTrue(result.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}
