package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

public final class OwnedSnapshotJdkProof {
    private static final Set<String> JDK_METHODS=Set.of("java.util.List.copyOf","java.util.stream.IntStream.range",
        "java.util.stream.IntStream.mapToObj","java.util.stream.Stream.toList");
    private OwnedSnapshotJdkProof() {}

    public static void prove(Path project,String relative,List<Artifact> artifacts,int first,int last) throws java.io.IOException {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var collector=new DiagnosticCollector<JavaFileObject>();
        Path src=project.resolve("src/main/java"), expected=project.resolve(relative);
        List<Path> files;
        try(var walk=Files.walk(src)) {
            files=walk.filter(p->p.toString().endsWith(".java")&&Files.isRegularFile(p)).sorted().toList();
        }
        var found=new HashSet<String>();
        try(var manager=compiler.getStandardFileManager(collector,Locale.ROOT,StandardCharsets.UTF_8)){
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH,artifacts.stream().map(Artifact::path).toList());
            var task=(JavacTask)compiler.getTask(null,manager,collector,List.of("--release","17","-proc:none"),
                null,manager.getJavaFileObjectsFromPaths(files));
            var units=task.parse();task.analyze();
            if(collector.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR))
                throw new IllegalArgumentException("Staged snapshot not compilable under the reviewed Java roots");
            var trees=Trees.instance(task);
            var elements=task.getElements();
            for(var unit:units) if(Path.of(unit.getSourceFile().toUri()).equals(expected)) {
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                        var positions=trees.getSourcePositions();
                        long begin=positions.getStartPosition(unit,call),end=positions.getEndPosition(unit,call);
                        if(first<=begin&&end<=last) {
                            var element=trees.getElement(getCurrentPath());
                            if(element instanceof ExecutableElement method&&method.getEnclosingElement() instanceof TypeElement owner) {
                                var member=owner.getQualifiedName()+"."+method.getSimpleName();
                                if(JDK_METHODS.contains(member)&&elements.getModuleOf(owner).getQualifiedName().contentEquals("java.base")) {
                                    if(!found.add(member))throw new IllegalArgumentException("Duplicate JDK snapshot operation");
                                }
                            }
                        }
                        return super.visitMethodInvocation(call,unused);
                    }
                }.scan(unit,null);
            }
        }
        if(!found.equals(JDK_METHODS))throw new IllegalArgumentException("Unproved JDK copyOf/IntStream snapshot owner");
    }
}
