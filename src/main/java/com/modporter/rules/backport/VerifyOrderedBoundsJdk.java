package com.modporter.rules.backport;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;

/** Separate JDK and authored-source attribution; deliberately mints no SDK artifact receipt for either. */
final class VerifyOrderedBoundsJdk {
    private VerifyOrderedBoundsJdk() {}
    static void prove(Path root,Path selected,List<Artifact> cp,List<Forge1192OrderedBlockBounds.MathSite> sites,List<Forge1192OrderedBlockBounds.OffsetSite> offsets) throws IOException {
        if (sites.isEmpty() && offsets.isEmpty()) return;
        var source = Files.readString(selected,UTF_8);
        var byStart=new LinkedHashMap<Integer,String>();
        for(var site:sites) demand(byStart.putIfAbsent(site.start(),site.text())==null &&
            source.startsWith(site.text(),site.start()),"Invalid exact Java-base Math span");
        var sourceFields=new LinkedHashMap<Integer,Forge1192OrderedBlockBounds.OffsetSite>();
        for(var offset:offsets) demand(sourceFields.putIfAbsent(offset.start(),offset)==null &&
             source.startsWith(offset.text(),offset.start()),"Invalid exact authored this.int span");
        checkArtifacts(cp);
        var compiler=ToolProvider.getSystemJavaCompiler();
        demand(compiler!=null,"Java-base Math proof requires the real JDK compiler");
        var diag=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diag, Locale.ROOT, UTF_8)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp.stream().map(Artifact::path).toList());
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            List<Path> sources;
            try(var files=Files.walk(root)) {
                sources=files.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && p.toString().endsWith(".java")).sorted().toList();
            }
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("-proc:none","--release","17"),null,
                fm.getJavaFileObjectsFromPaths(sources));
            var units=task.parse();task.analyze();
            demand(diag.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),
              "Java-base Math attribution did not compile the reviewed scope");
            var trees=Trees.instance(task);var el=task.getElements();var seen=new HashSet<Integer>();var seenFields=new HashSet<Integer>();
            for(var u:units) {
                if(!Path.of(u.getSourceFile().toUri()).equals(selected))continue;
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitMemberSelect(MemberSelectTree tree,Void v) {
                        int from=Math.toIntExact(trees.getSourcePositions().getStartPosition(u,tree));
                        var site=sourceFields.get(from);
                        if(site!=null && tree.getIdentifier().contentEquals(site.member())) {
                            int to=Math.toIntExact(trees.getSourcePositions().getEndPosition(u,tree));
                            var e=trees.getElement(getCurrentPath());
                            var current=getCurrentPath().getParentPath();
                            while(current!=null && !(current.getLeaf() instanceof ClassTree))current=current.getParentPath();
                            var declaration=e==null?null:trees.getPath(e);
                            demand(tree.getExpression() instanceof IdentifierTree id&&id.getName().contentEquals("this") &&
                                to-from==site.text().length()&&source.substring(from,to).equals(site.text()) &&
                                e instanceof VariableElement fld && fld.getKind()==ElementKind.FIELD &&
                                fld.getSimpleName().contentEquals(site.member()) && fld.asType().getKind()==TypeKind.INT &&
                                declaration!=null && declaration.getCompilationUnit().equals(u) && current!=null &&
                                fld.getEnclosingElement().equals(trees.getElement(current)) &&
                                fld.getModifiers().contains(Modifier.PRIVATE) &&
                                !fld.getModifiers().contains(Modifier.STATIC) &&
                                !fld.getModifiers().contains(Modifier.VOLATILE),
                                "Offset is not a source-declared private nonstatic nonvolatile this.int field");
                            demand(seenFields.add(from),"Duplicate native bounds offset span");
                        }
                        return super.visitMemberSelect(tree,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void v) {
                        int from=Math.toIntExact(trees.getSourcePositions().getStartPosition(u,tree));
                        var expected=byStart.get(from);
                        if(expected!=null) {
                            int to=Math.toIntExact(trees.getSourcePositions().getEndPosition(u,tree));
                            var e=trees.getElement(getCurrentPath());
                            demand(to-from==expected.length() && source.substring(from,to).equals(expected),
                                "Changed exact Java-base Math invocation range");
                            demand(tree.getMethodSelect() instanceof MemberSelectTree && e instanceof ExecutableElement &&
                                e.getSimpleName().contentEquals("ceil"),"Unproved native Math.ceil invocation");
                            var select=(MemberSelectTree)tree.getMethodSelect();
                            var qualifier=trees.getElement(new TreePath(new TreePath(getCurrentPath(),select),select.getExpression()));
                            var m=(ExecutableElement)e;var owner=m.getEnclosingElement();
                            demand(owner instanceof TypeElement t && t.equals(qualifier) &&
                                t.getQualifiedName().contentEquals("java.lang.Math") &&
                                el.getModuleOf(t).getQualifiedName().contentEquals("java.base") && trees.getPath(t)==null &&
                                m.getModifiers().contains(Modifier.STATIC) && m.getParameters().size()==1 &&
                                m.getParameters().get(0).asType().getKind()==TypeKind.DOUBLE &&
                                m.getReturnType().getKind()==TypeKind.DOUBLE,"Math.ceil does not bind to java.base double→double");
                            demand(seen.add(from),"Duplicate Java-base Math observation");
                        }
                        return super.visitMethodInvocation(tree,v);
                    }
                }.scan(u,null);
            }
            demand(seen.equals(byStart.keySet())&&seenFields.equals(sourceFields.keySet()),
             "Incomplete exact Java-base Math or owned offset observations");
        }
        checkArtifacts(cp);
        demand(source.equals(Files.readString(selected,UTF_8)),"Java-base Math source changed during attribution");
    }
    private static void checkArtifacts(List<Artifact> cp) throws IOException {
        for(var a:cp) {
            demand(a.path().equals(a.path().toRealPath())&&Files.isRegularFile(a.path(),LinkOption.NOFOLLOW_LINKS),
                    "Changed Java-base proof classpath");
            try(var in=Files.newInputStream(a.path())) {
                var dig=MessageDigest.getInstance("SHA-256");
                try(var input=new java.security.DigestInputStream(in,dig)){input.transferTo(java.io.OutputStream.nullOutputStream());}
                demand(HexFormat.of().formatHex(dig.digest()).equals(a.sha256()),
                    "Changed Java-base proof artifact");
            } catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        }
    }
    private static void demand(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
