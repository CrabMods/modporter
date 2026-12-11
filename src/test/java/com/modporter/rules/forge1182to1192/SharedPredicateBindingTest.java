package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic classes here only exercise symbol scope. Native ABI and runtime have separate gates. */
final class SharedPredicateBindingTest {
    @TempDir Path temp;

    @Test void selectedBinaryOwnerUsesExactSpansAndForeignOwnerIsNotEligible() throws Exception {
        Path api = compilerFixture();
        var sites = plan(api, """
                import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.core.Vec3i;
                class Subject {
                    BlockPredicate b(Block block, Vec3i offset) {
                        return BlockPredicate.matchesBlock(block, /* preserve */ offset);
                    }
                    Object foreign(Foreign f) { return f.matchesBlock(null, null); }
                    static class Foreign { Object matchesBlock(Object a, Object b) { return a; } }
                }
                """, "eligible");
        var one = sites.get(0);
        assertEquals(1,sites.size());
        assertEquals("BlockPredicate",one.before());
        assertEquals("block",one.block());
        assertEquals("offset",one.offset());
        assertEquals("Subject.java",one.path());

        var held = plan(api, """
                import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
                class Subject {
                    static class BlockPredicate { static int matchesBlock(Object x,Object y) { return 1; } }
                    int author(){ return BlockPredicate.matchesBlock(null,null); }
                }
                ""","foreign");
        assertTrue(held.isEmpty());
    }

    @Test void overloadedRuntimeOwnerUsesExactStaticSignatureAndArgumentSpans() throws Exception {
        Path api=compilerFixture();
        Path root=Files.createDirectory(temp.resolve("target"));
        write(root,"Subject.java","""
                import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.core.Vec3i;
                class Subject {
                    BlockPredicate b(Block one, Vec3i two) {
                        return com.modporter.compat.forge1192.predicate.LegacyBlockPredicates.matchesBlock(one, two);
                    }
                }
                """);
        var g=HistoricJavaAttribution.freezeAnchored(root);
        var target=HistoricJavaAttribution.compile(root,List.of(api),g,true,"target",
                units -> SharedPredicateBinding.prove(units,true));
        assertEquals(1,target.size());
        assertEquals(SharedPredicateBinding.RUNTIME,target.get(0).before());
        assertEquals("one",target.get(0).block());
        assertEquals("two",target.get(0).offset());
    }

    @Test void methodReferenceAndStaticImportFailClosed() throws Exception {
        Path api = compilerFixture();
        assertThrows(IllegalArgumentException.class, () -> plan(api, """
                import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.core.Vec3i;
                class Subject {
                    java.util.function.BiFunction<Block,Vec3i,BlockPredicate> call = BlockPredicate::matchesBlock;
                }
                ""","reference"));
        assertThrows(IllegalArgumentException.class, () -> plan(api, """
                import static net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate.matchesBlock;
                class Subject { Object b(){ return matchesBlock(null,null); } }
                ""","static-import"));
    }

    private List<SharedPredicateBinding.Site> plan(Path api,String source,String name) throws Exception {
        Path root=Files.createDirectory(temp.resolve(name));
        write(root,"Subject.java",source);
        String g=HistoricJavaAttribution.freezeAnchored(root);
        return HistoricJavaAttribution.compile(root,List.of(api),g,true,"test",
                units -> SharedPredicateBinding.prove(units,false));
    }

    private Path compilerFixture() throws Exception {
        var src=Files.createDirectory(temp.resolve("fake-sdk"));
        var bin=Files.createDirectory(temp.resolve("fake-sdk-classes"));
        List<Path> code=List.of(
                write(src,"Block.java","package net.minecraft.world.level.block; public class Block {}"),
                write(src,"Vec3i.java","package net.minecraft.core; public class Vec3i {}"),
                write(src,"BlockPredicate.java","""
                        package net.minecraft.world.level.levelgen.blockpredicates;
                        import net.minecraft.world.level.block.Block;
                        import net.minecraft.core.Vec3i;
                        public interface BlockPredicate {
                            static BlockPredicate matchesBlock(Block b,Vec3i i) { return null; }
                        }
                        """),
                write(src,"LegacyBlockPredicates.java","""
                        package com.modporter.compat.forge1192.predicate;
                        import net.minecraft.world.level.block.Block;
                        import net.minecraft.core.Vec3i;
                        import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
                        public final class LegacyBlockPredicates {
                            public static BlockPredicate matchesBlock(Block b,Vec3i i) { return null; }
                        }
                        """));
        var argv=new ArrayList<>(List.of("--release","17","-d",bin.toString()));
        code.forEach(p -> argv.add(p.toString()));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,argv.toArray(String[]::new)));
        return bin;
    }

    private static Path write(Path root,String rel,String value)throws Exception{
        return Files.writeString(root.resolve(rel),value);
    }
}
