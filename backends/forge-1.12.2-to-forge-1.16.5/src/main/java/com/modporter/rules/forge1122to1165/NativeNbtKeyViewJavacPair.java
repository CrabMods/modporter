package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Native live key views used only by closed key tests and native removal. */
final class NativeNbtKeyViewJavacPair {
    private static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
    private static final String KEYSET="java.util.Set<java.lang.String>";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("NBT key view attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var tag=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(tag)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var tags=new IdentityHashMap<Element,Tree>();var views=new IdentityHashMap<Element,Tree>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                Element sym(TreePath p){return trees.getElement(p);}
                void edit(int a,int b,String expect,String replacement){
                    check(a>=0&&b>a&&b<=raw.length()&&raw.substring(a,b).equals(expect));
                    if(legacy){var change=new Edit(a,b,expect,replacement);if(!edits.contains(change))edits.add(change);}
                }
                void nominal(TreePath p){
                    var n=p.getLeaf();check(tag.equals(sym(p)));admitted.add(n);
                    if(!legacy)return;
                    int a=(int)trees.getSourcePositions().getStartPosition(unit,n);
                    int b=(int)trees.getSourcePositions().getEndPosition(unit,n);
                    check(a>=0&&b>a&&b<=raw.length());
                    String expected=raw.substring(a,b);
                    check(Set.of(OLD,"NBTTagCompound").contains(expected));
                    edit(a,b,expected,NEW);
                }
                Tree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                    }
                    return null;
                }
                boolean own(TreePath p,Map<Element,Tree> found){
                    var m=method(p);
                    return p.getLeaf() instanceof IdentifierTree&&m!=null&&found.get(sym(p))==m;
                }
                void use(TreePath p){
                    var t=p.getLeaf();var e=sym(p);
                    if(tag.equals(e)||tags.containsKey(e)||views.containsKey(e))check(admitted.contains(t));
                }
                TreePath receiver(TreePath p){
                    check(p.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect() instanceof MemberSelectTree);
                    var s=(MemberSelectTree)((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    return child(child(p,s),s.getExpression());
                }
                void rename(MethodInvocationTree t,String before,String after){
                    int b=(int)trees.getSourcePositions().getEndPosition(unit,t.getMethodSelect());
                    edit(b-before.length(),b,before,after);
                }
                boolean isViewCall(TreePath p){
                    return p.getLeaf() instanceof MethodInvocationTree&&sym(p) instanceof ExecutableElement e&&
                        tag.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(legacy?"getKeySet":"keySet");
                }
                void view(TreePath p){
                    if(own(p,views)){admitted.add(p.getLeaf());return;}
                    check(isViewCall(p));
                    var e=(ExecutableElement)sym(p);
                    var c=(MethodInvocationTree)p.getLeaf();
                    check(e.getReturnType().toString().equals(KEYSET)&&e.getParameters().isEmpty()&&c.getArguments().isEmpty()&&
                        e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&c.getTypeArguments().isEmpty());
                    var r=receiver(p);check(own(r,tags));admitted.add(r.getLeaf());admitted.add(c);
                    if(legacy)rename(c,"getKeySet","keySet");
                    sites.add("native live view");
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(tag.equals(sym(p))){check(!t.isStatic());nominal(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),tag.asType())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&t.getInitializer() instanceof NewClassTree n&&
                            n.getArguments().isEmpty()&&n.getTypeArguments().isEmpty()&&n.getClassBody()==null&&n.getEnclosingExpression()==null);
                        var n=(NewClassTree)t.getInitializer();var np=child(p,n);var ctor=sym(np);
                        check(ctor instanceof ExecutableElement c&&tag.equals(c.getEnclosingElement())&&
                            c.getParameters().isEmpty()&&c.getModifiers().contains(Modifier.PUBLIC));
                        nominal(child(p,t.getType()));nominal(child(np,n.getIdentifier()));admitted.add(n);
                        tags.put(e,method(p));sites.add("stock empty compound");
                    }else if(t.getInitializer()!=null&&isViewCall(child(p,t.getInitializer()))){
                        check(e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&e.asType().toString().equals(KEYSET));
                        view(child(p,t.getInitializer()));views.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null);
                    if(tag.equals(e.getEnclosingElement()))check(admitted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                    var e=(ExecutableElement)resolved;
                    var n=e.getSimpleName().toString();
                    var o=e.getEnclosingElement().toString();
                    if(isViewCall(p)){check(admitted.contains(t));}
                    else if(tag.equals(e.getEnclosingElement())){
                        var r=receiver(p);
                        check(n.equals(legacy?"setInteger":"putInt")&&own(r,tags)&&t.getTypeArguments().isEmpty()&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                            e.getReturnType().getKind()==TypeKind.VOID&&e.getParameters().size()==2&&
                            e.getParameters().get(0).asType().toString().equals("java.lang.String")&&
                            e.getParameters().get(1).asType().getKind()==TypeKind.INT&&t.getArguments().size()==2&&
                            t.getArguments().get(0) instanceof LiteralTree key&&key.getValue() instanceof String);
                        admitted.add(r.getLeaf());if(legacy)rename(t,"setInteger","putInt");sites.add("native stock integer key");
                    }else if(t.getMethodSelect() instanceof MemberSelectTree){
                        var r=receiver(p);
                        if(own(r,views)||isViewCall(r)){
                            check(Set.of("java.util.Set","java.util.Collection").contains(o)&&
                                e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                                t.getTypeArguments().isEmpty()&&e.getParameters().size()==t.getArguments().size());
                            view(r);
                            if(n.equals("size")||n.equals("isEmpty")){
                                check(e.getParameters().isEmpty()&&e.getReturnType().getKind()==(n.equals("size")?TypeKind.INT:TypeKind.BOOLEAN));
                            }else{
                                check(Set.of("contains","remove","equals").contains(n)&&e.getReturnType().getKind()==TypeKind.BOOLEAN&&
                                    e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals("java.lang.Object"));
                                var arg=child(p,t.getArguments().get(0));
                                if(n.equals("equals"))view(arg);
                                else check(trees.getTypeMirror(arg).toString().equals("java.lang.String"));
                            }
                            sites.add("closed set "+n);
                        }else surrounding.add("call:"+o+":"+e+":"+e.asType());
                    }else surrounding.add("call:"+o+":"+e+":"+e.asType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!tag.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMemberReference(t,v);
                }
            }.scan(unit,null);
            check(sites.stream().anyMatch(s->s.startsWith("closed set ")));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("NBT view not confined to native owned compound and supported live key tests");
    }
}
