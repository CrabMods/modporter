package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import org.junit.jupiter.api.Test;
import javax.lang.model.element.ExecutableElement;
import javax.tools.*;
import java.net.URI;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class TypedEntityJoinCallbackReviewTest {
    @Test void jdkPrivateMetadataAndHandlesAreNotANameHeuristic() throws Exception {
        String code = """
            import java.lang.invoke.*;
            import java.lang.reflect.Method;
            import java.util.function.Function;
            final class Probe {
                static void getDeclaredMethods() {}
                static void plain() {}
                static void test() throws Exception {
                    getDeclaredMethods();
                    Probe.class.getDeclaredMethods();
                    Function<Class<?>,Method[]> source = Class::getDeclaredMethods;
                    MethodHandles.lookup().findStatic(Probe.class,"plain",MethodType.methodType(void.class));
                }
            }
            """;
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var file=new SimpleJavaFileObject(URI.create("mem:///Probe.java"),JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored){return code;}
        };
        var seen=new ArrayList<String>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","17","-proc:none"),null,List.of(file));
            var units=task.parse();
            task.analyze();
            assertFalse(diagnostics.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR),
                diagnostics.getDiagnostics().toString());
            for(var tree:units){
                var trees=Trees.instance(task);
                var unit=new HistoricJavaAttribution.Unit(tree,trees,task.getTypes(),task.getElements(),"Probe.java","fixture",code);
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void unused){
                        scanOwner(trees.getElement(new TreePath(getCurrentPath(),tree.getMethodSelect())));
                        return super.visitMethodInvocation(tree,unused);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree tree,Void unused){
                        scanOwner(trees.getElement(getCurrentPath()));
                        return super.visitMemberReference(tree,unused);
                    }
                    void scanOwner(javax.lang.model.element.Element symbol){
                        if(symbol instanceof ExecutableElement x&&Set.of("getDeclaredMethods","findStatic").contains(x.getSimpleName().toString()))
                            seen.add(x.getEnclosingElement()+"#"+x.getSimpleName()+"="+TypedEntityJoinCallbackReview.observesPrivateSignature(unit,x));
                    }
                }.scan(tree,null);
            }
        }
        assertEquals(List.of("Probe#getDeclaredMethods=false","java.lang.Class#getDeclaredMethods=true",
            "java.lang.Class#getDeclaredMethods=true","java.lang.invoke.MethodHandles.Lookup#findStatic=true"),seen);
    }
}
