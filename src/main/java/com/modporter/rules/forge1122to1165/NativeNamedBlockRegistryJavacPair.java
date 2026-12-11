package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Legacy registry lookup for canonical namespaced literal keys; never numeric registry IDs. */
final class NativeNamedBlockRegistryJavacPair {
    private static final String BLOCK="net.minecraft.block.Block", KEY="net.minecraft.util.ResourceLocation";
    private static final String FORGE="net.minecraftforge.registries.ForgeRegistries", REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    private static final String HELPER="modporter$lookupNamedBlock";
    private static final String BODY="private static "+BLOCK+" "+HELPER+"(String name) {\n"
        +"        "+KEY+" key = new "+KEY+"(name);\n"
        +"        return "+FORGE+".BLOCKS.containsKey(key) ? "+FORGE+".BLOCKS.getValue(key) : null;\n"
        +"    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(HELPER));
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native literal block registry attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var block=Objects.requireNonNull(task.getElements().getTypeElement(BLOCK));
            check(trees.getPath(block)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                boolean[] helper={false};
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree){var e=sym(q);return e!=null&&e.getKind()==ElementKind.METHOD?e:null;}
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        }
                        return null;
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);var name=e.getSimpleName().toString();
                        if(legacy&&block.equals(e.getEnclosingElement())&&name.equals("getBlockFromName")
                              ||!legacy&&author.equals(e.getEnclosingElement())&&name.equals(HELPER)){
                            var m=method(p);check(m!=null&&author.equals(m.getEnclosingElement()));
                            check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&e.getParameters().size()==1
                                &&e.getParameters().get(0).asType().toString().equals("java.lang.String")
                                &&e.getReturnType().toString().equals(BLOCK)&&e.getModifiers().contains(Modifier.STATIC));
                            var value=t.getArguments().get(0);
                            check(value instanceof LiteralTree literal&&literal.getValue() instanceof String s
                                &&s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
                            if(legacy){
                                check(e.getModifiers().contains(Modifier.PUBLIC)&&t.getMethodSelect() instanceof MemberSelectTree);
                                var sel=(MemberSelectTree)t.getMethodSelect();var q=child(child(p,sel),sel.getExpression());
                                check(block.equals(sym(q))&&Set.of("Block",BLOCK).contains(span(q.getLeaf())));
                                var orig=span(sel);check(Set.of("Block.getBlockFromName",BLOCK+".getBlockFromName").contains(orig));
                                edits.add(new Edit(start(sel),end(sel),orig,HELPER));
                            }else check(span(t.getMethodSelect()).equals(HELPER)&&e.getModifiers().contains(Modifier.PRIVATE));
                            sites.add("literal:"+span(value));
                        } else surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+"#"+e);
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());
                        check(!block.equals(e.getEnclosingElement())||!e.getSimpleName().contentEquals("getBlockFromName"));
                        surrounding.add("reference:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        if(!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)){
                            check(!helper[0]&&span(t).equals(BODY));helper[0]=true;
                            var seen=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitNewClass(NewClassTree x,Void z){
                                    var e=fn(getCurrentPath());
                                    check(e.getEnclosingElement().toString().equals(KEY)&&trees.getPath(e.getEnclosingElement())==null
                                        &&e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals("java.lang.String"));
                                    seen.add("resource");return super.visitNewClass(x,z);
                                }
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void z){
                                    var p=getCurrentPath();var e=fn(p);var name=e.getSimpleName().toString();
                                    check(e.getEnclosingElement().toString().equals(REGISTRY)&&trees.getPath(e.getEnclosingElement())==null
                                        &&e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals(KEY));
                                    check(name.equals("containsKey")&&trees.getTypeMirror(p).toString().equals("boolean")
                                        ||name.equals("getValue")&&trees.getTypeMirror(p).toString().equals(BLOCK));
                                    var sel=(MemberSelectTree)x.getMethodSelect();var actual=child(child(p,sel),sel.getExpression());
                                    var f=sym(actual);
                                    check(f!=null&&f.getKind()==ElementKind.FIELD&&f.getSimpleName().contentEquals("BLOCKS")
                                        &&f.getEnclosingElement().toString().equals(FORGE)&&trees.getPath(f.getEnclosingElement())==null
                                        &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                                        &&f.asType().toString().equals(REGISTRY+"<"+BLOCK+">"));
                                    seen.add(name);return super.visitMethodInvocation(x,z);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(List.of("resource","containsKey","getValue")));return null;
                        }
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                    }
                    void refuseForeignStatics(Tree t){
                        var p=getCurrentPath();var e=sym(p);
                        if(legacy&&e!=null&&e.getKind()==ElementKind.METHOD&&block.equals(e.getEnclosingElement())
                            &&e.getSimpleName().contentEquals("getBlockFromName"))
                            check(p.getParentPath().getLeaf() instanceof MethodInvocationTree);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){refuseForeignStatics(t);return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){refuseForeignStatics(t);return super.visitMemberSelect(t,v);}
                }.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&raw.charAt(at)=='}');edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helper[0]);
            }
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a directly qualified block lookup using a canonical namespaced literal inside an ordinary method");}
}
