package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Preserve selected native static reads; palette replacement and world/biome queries are not inferred. */
final class NativeBiomePaletteJavacPair {
    private static final String P="net.minecraft.world.";
    private static final String OG=P+"ColorizerGrass", OF=P+"ColorizerFoliage";
    private static final String NG=P+"GrassColors", NF=P+"FoliageColors";
    private record Role(String oldOwner,String oldName,String targetOwner,String targetName,int arity) {}
    private static final List<Role> ROLES=List.of(new Role(OG,"getGrassColor",NG,"get",2),
            new Role(OF,"getFoliageColor",NF,"get",2),new Role(OF,"getFoliageColorPine",NF,"getSpruce",0),
            new Role(OF,"getFoliageColorBirch",NF,"getBirch",0),new Role(OF,"getFoliageColorBasic",NF,"getDefault",0));
    record Edit(int a,int b,String before,String after) {}
    record Proof(List<Edit> edits,List<String> roles,List<String> calls) {}
    static Proof inspect(Path sdk,String filename,String raw,boolean legacy) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var ds=new DiagnosticCollector<JavaFileObject>();
        var ownerNames=legacy?Set.of(OG,OF):Set.of(NG,NF);
        try(var fm=compiler.getStandardFileManager(ds,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,List.of(sdk));
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var src=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var t=(JavacTask)compiler.getTask(null,fm,ds,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(src));
            var units=t.parse();
            t.analyze();
            for(var d:ds.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException(d.getCode()+": "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(t);var pos=trees.getSourcePositions();
            for(var owner:ownerNames) {
                var nativeType=Objects.requireNonNull(t.getElements().getTypeElement(owner));
                demand(trees.getPath(nativeType)==null);
            }
            var patches=new ArrayList<Edit>();
            var sites=new ArrayList<String>();
            var outside=new ArrayList<String>();
            for(var u:units) {
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                new TreePathScanner<Void,Void>() {
                    Element symbol(Tree x){return trees.getElement(TreePath.getPath(u,x));}
                    String nameOf(Element e){return e instanceof TypeElement q?q.getQualifiedName().toString():"";}
                    String owner(Element e){return e==null?"":nameOf(e.getEnclosingElement());}
                    void span(Tree from,String replace,String... choices){
                        int a=Math.toIntExact(pos.getStartPosition(u,from)), b=Math.toIntExact(pos.getEndPosition(u,from));
                        demand(a>=0&&b>a&&b<=raw.length());
                        String value=raw.substring(a,b);
                        demand(List.of(choices).contains(value));
                        patches.add(new Edit(a,b,value,replace));
                    }
                    @Override public Void visitImport(ImportTree x,Void v){
                        var q=x.getQualifiedIdentifier();
                        if(ownerNames.contains(q.toString())){
                            demand(!x.isStatic());
                            if(legacy)span(q,q.toString().equals(OG)?NG:NF,OG,OF);
                            return null;
                        }
                        demand(ownerNames.stream().noneMatch(n->q.toString().startsWith(n+".")));
                        return super.visitImport(x,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree x,Void v){
                        var e=symbol(x);
                        if(ownerNames.contains(owner(e))){
                            demand(x.getMethodSelect() instanceof MemberSelectTree && e instanceof ExecutableElement && x.getTypeArguments().isEmpty());
                            var m=(ExecutableElement)e;
                            var sel=(MemberSelectTree)x.getMethodSelect();
                            var role=ROLES.stream().filter(r->(legacy?r.oldOwner():r.targetOwner()).equals(owner(e)) &&
                                m.getSimpleName().contentEquals(legacy?r.oldName():r.targetName())).findFirst().orElseThrow(() -> new IllegalArgumentException("Only exact native palette reads are admitted; live palette writes stay unchanged"));
                            var q=sel.getExpression();
                            demand(nameOf(symbol(q)).equals(owner(e)) && m.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC)) &&
                                m.getReturnType().toString().equals("int") && m.getParameters().size()==role.arity() &&
                                m.getParameters().stream().allMatch(p->p.asType().toString().equals("double"))&&
                                x.getArguments().size()==role.arity());
                            allowed.add(q);
                            if(legacy){
                                String shortOld=role.oldOwner().substring(P.length()), shortNew=role.targetOwner().substring(P.length());
                                String oldSel=q.toString()+"."+role.oldName();
                                String newSel=(q.toString().equals(role.oldOwner())?role.targetOwner():shortNew)+"."+role.targetName();
                                demand(q.toString().equals(role.oldOwner())||q.toString().equals(shortOld));
                                span(sel,newSel,oldSel);
                            }
                            sites.add(role.oldOwner()+"#"+role.oldName()+":"+
                                x.getArguments().stream().map(a->trees.getTypeMirror(TreePath.getPath(u,a)).toString()).toList());
                        }else outside.add(owner(e)+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitMethodInvocation(x,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree x,Void v){
                        demand(!ownerNames.contains(nameOf(symbol(x)))||allowed.contains(x));
                        return super.visitIdentifier(x,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree x,Void v){
                        demand(!ownerNames.contains(nameOf(symbol(x)))||allowed.contains(x));
                        return super.visitMemberSelect(x,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree x,Void v){
                        var e=symbol(x);
                        demand(!ownerNames.contains(owner(e)));
                        outside.add(owner(e)+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitMemberReference(x,v);
                    }
                    @Override public Void visitNewClass(NewClassTree x,Void v){
                        var e=symbol(x);
                        demand(!ownerNames.contains(owner(e)));
                        outside.add(owner(e)+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitNewClass(x,v);
                    }
                    @Override public Void visitLiteral(LiteralTree x,Void v){
                        if(x.getValue() instanceof String s) demand(!s.contains("ColorizerGrass")&&!s.contains("ColorizerFoliage"));
                        return super.visitLiteral(x,v);
                    }
                }.scan(u,null);
            }
            demand(!sites.isEmpty());
            return new Proof(List.copyOf(patches),List.copyOf(sites),List.copyOf(outside));
        }
    }
    private static void demand(boolean okay){if(!okay)throw new IllegalArgumentException("Unproved exact stock palette lookup scope");}
}
