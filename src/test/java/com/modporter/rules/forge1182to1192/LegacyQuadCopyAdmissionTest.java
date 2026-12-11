package com.modporter.rules.forge1182to1192;

import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import org.junit.jupiter.api.Test;
import javax.tools.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import static org.junit.jupiter.api.Assertions.*;

final class LegacyQuadCopyAdmissionTest {
    private static JavaFileObject source(String file,String text) {
        return new SimpleJavaFileObject(URI.create("memory:///"+file),JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return text;}
        };
    }

    @Test void aSourceDefinedSameOwnerCannotClaimTheLegacyBinaryRole() throws Exception {
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        String source="""
            package net.minecraftforge.client.model;
            public final class QuadTransformer { }
            """;
        try(var manager=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)) {
            var task=(JavacTask)compiler.getTask(null,manager,diagnostics,List.of("-proc:none"),null,
                List.of(source("net/minecraftforge/client/model/QuadTransformer.java",source)));
            var tree=task.parse().iterator().next();
            task.analyze();
            assertTrue(diagnostics.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR));
            var trees=Trees.instance(task);
            assertNotNull(trees.getPath(task.getElements().getTypeElement(LegacyQuadCopyAdmission.LEGACY)));
            var plan=LegacyQuadCopyAdmission.inspect(tree,trees,task.getElements(),source,false);
            assertFalse(plan.onlySupportedSourceUses());
            assertTrue(plan.oldTypeTokens().isEmpty());
            assertTrue(plan.oldImports().isEmpty());
        }
    }
}
