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
    private static final String KEY="net.minecraft.util.ResourceLocation";
    private static final String FORGE="net.minecraftforge.registries.ForgeRegistries", REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    enum Role {
        BLOCK("net.minecraft.block.Block","Block","getBlockFromName","BLOCKS","modporter$lookupNamedBlock"),
        ITEM("net.minecraft.item.Item","Item","getByNameOrId","ITEMS","modporter$lookupNamedItem");
        final String type,simple,legacyName,field,helper;
        Role(String type,String simple,String legacyName,String field,String helper){
            this.type=type;this.simple=simple;this.legacyName=legacyName;this.field=field;this.helper=helper;
        }
        String body(){
            return "private static "+type+" "+helper+"(String name) {\n"
                +"        "+KEY+" key = new "+KEY+"(name);\n"
                +"        return "+FORGE+"."+field+".containsKey(key) ? "+FORGE+"."+field+".getValue(key) : null;\n"
                +"    }";
        }
    }
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        return inspect(libs,filename,raw,legacy,Set.of(Role.BLOCK));
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,Set<Role> roles)throws Exception {
        check(!roles.isEmpty()&&(!legacy||roles.stream().noneMatch(x->raw.contains(x.helper))));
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
            var owners=new EnumMap<Role,TypeElement>(Role.class);
            for(var role:roles){
                var typ=Objects.requireNonNull(task.getElements().getTypeElement(role.type));
                check(trees.getPath(typ)==null);owners.put(role,typ);
            }
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                var helpers=EnumSet.noneOf(Role.class);
                var selected=EnumSet.noneOf(Role.class);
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
                    Role original(ExecutableElement e){
                        for(var x:owners.entrySet())
                            if(x.getValue().equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(x.getKey().legacyName))
                                return x.getKey();
                        return null;
                    }
                    Role generated(Element e){
                        if(author.equals(e.getEnclosingElement()))
                            for(var r:roles)if(e.getSimpleName().contentEquals(r.helper))return r;
                        return null;
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        String declaring=e.getEnclosingElement().toString(), name=e.getSimpleName().toString();
                        check(!(declaring.equals("java.lang.Class")&&Set.of("forName","getMethod","getMethods",
                            "getDeclaredMethod","getDeclaredMethods").contains(name))
                            && !(declaring.equals("java.lang.invoke.MethodHandles.Lookup")&&
                                 (name.startsWith("find")||name.startsWith("unreflect"))));
                        var role=legacy?original(e):generated(e);
                        if(role!=null){
                            selected.add(role);
                            var m=method(p);check(m!=null&&author.equals(m.getEnclosingElement()));
                            check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&e.getParameters().size()==1
                                &&e.getParameters().get(0).asType().toString().equals("java.lang.String")
                                &&e.getReturnType().toString().equals(role.type)&&e.getModifiers().contains(Modifier.STATIC));
                            var value=t.getArguments().get(0);
                            if (value instanceof LiteralTree literal && literal.getValue() instanceof String s
                                && s.matches("[a-z0-9_.-]:[a-z0-9_./-]+")) {
                                // 1.12 treats the sole prefix character as absent; 1.16 treats it as the namespace.
                                throw new IllegalArgumentException(
                                    "Legacy single-character resource namespace selects minecraft in 1.12.2; lookup held");
                            }
                            check(value instanceof LiteralTree literal&&literal.getValue() instanceof String s
                                &&s.matches("[a-z0-9_.-]{2,}:[a-z0-9_./-]+"));
                            if(legacy){
                                check(e.getModifiers().contains(Modifier.PUBLIC)&&t.getMethodSelect() instanceof MemberSelectTree);
                                var sel=(MemberSelectTree)t.getMethodSelect();var q=child(child(p,sel),sel.getExpression());
                                check(owners.get(role).equals(sym(q))&&Set.of(role.simple,role.type).contains(span(q.getLeaf())));
                                var orig=span(sel);check(Set.of(role.simple+"."+role.legacyName,role.type+"."+role.legacyName).contains(orig));
                                edits.add(new Edit(start(sel),end(sel),orig,role.helper));
                            }else check(span(t.getMethodSelect()).equals(role.helper)&&e.getModifiers().contains(Modifier.PRIVATE));
                            sites.add("literal:"+role+":"+span(value));
                        } else surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+"#"+e);
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());
                        check(original(e)==null&&generated(e)==null);
                        surrounding.add("reference:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        var role=legacy?null:generated(e);
                        if(role!=null){
                            check(helpers.add(role)&&span(t).equals(role.body()));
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
                                        ||name.equals("getValue")&&trees.getTypeMirror(p).toString().equals(role.type));
                                    var sel=(MemberSelectTree)x.getMethodSelect();var actual=child(child(p,sel),sel.getExpression());
                                    var f=sym(actual);
                                    check(f!=null&&f.getKind()==ElementKind.FIELD&&f.getSimpleName().contentEquals(role.field)
                                        &&f.getEnclosingElement().toString().equals(FORGE)&&trees.getPath(f.getEnclosingElement())==null
                                        &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                                        &&f.asType().toString().equals(REGISTRY+"<"+role.type+">"));
                                    seen.add(name);return super.visitMethodInvocation(x,z);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(List.of("resource","containsKey","getValue")));return null;
                        }
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                    }
                    void refuseForeignStatics(Tree t){
                        var p=getCurrentPath();var e=sym(p);
                        if(legacy&&e instanceof ExecutableElement f&&original(f)!=null)
                            check(p.getParentPath().getLeaf() instanceof MethodInvocationTree);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){refuseForeignStatics(t);return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                        if(t.getIdentifier().contentEquals("class")){
                            var object=sym(child(getCurrentPath(),t.getExpression()));
                            check(!owners.containsValue(object));
                        }
                        refuseForeignStatics(t);return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitLiteral(LiteralTree t,Void v){
                        if(t.getValue() instanceof String name)
                            check(roles.stream().noneMatch(x->x.legacyName.equals(name)||x.type.equals(name)));
                        return super.visitLiteral(t,v);
                    }
                }.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&raw.charAt(at)=='}'&&!selected.isEmpty());
                    var body=String.join("\n    ",selected.stream().map(Role::body).toList());
                    edits.add(new Edit(at,at,"","\n    "+body+"\n"));
                }else check(helpers.equals(selected));
            }
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a directly qualified registry lookup using a canonical namespaced literal inside an ordinary method");}
}
