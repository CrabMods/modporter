package com.modporter.rules.backport;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class Forge1192CertifiedCoordinateFactoriesTest {
    static final String SOURCE="src/main/java/probe/Sample.java";

    @Test void keepBalancedArgumentTextAndDirectTypeOnly() throws Exception {
        String s="""
            package probe;
            class Sample { String literal="BlockPos.containing(a)";
                Object p(Object a){return BlockPos.containing( /* outer */ a /* end */ );}
                Object d(double a,double b,double c){ return net.minecraft.core.BlockPos.containing(a, b, c); }
                Object invalid(){return custom.BlockPos.containing(1,2,3);}
            }
            """;
        var d=Forge1192CertifiedCoordinateFactories.analyze(SOURCE,s).orElseThrow();
        assertEquals(2,d.inputQueries().size());
        assertEquals(2,d.outputQueries().size());
        assertTrue(d.stagedForTargetCompiler().contains("/* outer */ (net.minecraft.core.Position) (a) /* end */"));
        assertTrue(d.stagedForTargetCompiler().contains("new net.minecraft.core.BlockPos((double) (a), (double) (b), (double) (c))"));
        assertTrue(d.stagedForTargetCompiler().contains("\"BlockPos.containing(a)\""));
        assertTrue(d.stagedForTargetCompiler().contains("custom.BlockPos.containing(1,2,3)"));
        assertTrue(d.inputQueries().stream().allMatch(x->x.requireTypeQualifier()));
    }
    @Test void nestedOrMethodQualifierCommentHasNoDraft() throws Exception {
        assertTrue(Forge1192CertifiedCoordinateFactories.analyze(SOURCE,
            "package probe; class Sample { Object p(){return BlockPos.containing(BlockPos.containing(a));} }").isEmpty());
        assertTrue(Forge1192CertifiedCoordinateFactories.analyze(SOURCE,
            "package probe; class Sample { Object p(){return BlockPos /* in selector */ .containing(a);} }").isEmpty());
    }
    @Test void rejectAnyCandidateWhoseStandaloneArgumentCannotBeProved() throws Exception {
        for (String expr : java.util.List.of("source()", "ok ? first : second", "new PositionImpl()", "()->position",
                "switch (kind) { default -> position; }")) {
            assertTrue(Forge1192CertifiedCoordinateFactories.analyze(SOURCE,
                "package probe; class Sample { Object safe(){return BlockPos.containing(position);}"
                +"Object unproved(){return BlockPos.containing("+expr+");} }").isEmpty(), expr);
        }
    }
}

