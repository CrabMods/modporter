package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed horizontal turns with nominal stock enum, primitive consumers, and exact vertical errors. */
final class NativeDirectionRotateJavacPair {
    private enum Role {
        CARDINAL("EnumFacing","Direction",Set.of("DOWN","UP","NORTH","SOUTH","WEST","EAST"));
        final String oldName,newName;
        final Set<String> values;
        Role(String a,String b,Set<String> values){oldName=a;newName=b;this.values=values;}
        String simple(boolean legacy){return legacy?oldName:newName;}
        String owner(boolean legacy){return "net.minecraft.util."+simple(legacy);}
    }
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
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
                throw new IllegalArgumentException("Native direction rotation attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owners=new EnumMap<Role,TypeElement>(Role.class);
            for(var r:Role.values()){
                var e=Objects.requireNonNull(task.getElements().getTypeElement(r.owner(legacy)));
                check(trees.getPath(e)==null&&e.getKind()==ElementKind.ENUM&&e.getModifiers().contains(Modifier.PUBLIC));
                var constants=new HashSet<String>();
                for(var f:e.getEnclosedElements())if(f.getKind()==ElementKind.ENUM_CONSTANT)constants.add(f.getSimpleName().toString());
                check(constants.equals(r.values));owners.put(r,e);
            }
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                var typed=new IdentityHashMap<Tree,Role>();var observed=new IdentityHashMap<Tree,Role>();
                var locals=new HashMap<Element,Element>();var reused=new HashSet<Element>();
                var turns=new int[1];
                class Scope extends TreePathScanner<Void,Void>{
                    Element symbol(TreePath p){return trees.getElement(p);}
                    Role role(Element e){for(var r:Role.values())if(owners.get(r).equals(e))return r;return null;}
                    Role role(TypeMirror t){return t instanceof DeclaredType d?role(d.asElement()):null;}
                    ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return symbol(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    void type(TreePath p,Role r){
                        var t=p.getLeaf();check(role(symbol(p))==r);
                        var previous=typed.putIfAbsent(t,r);check(previous==null||previous==r);
                        if(legacy&&previous==null){
                            int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());
                            var old=raw.substring(a,b);
                            check(old.equals(r.owner(true))||old.equals(r.simple(true)));
                            edits.add(new Edit(a,b,old,r.owner(false)));
                        }
                    }
                    void value(TreePath p,Role r){
                        Tree t=p.getLeaf();TypeMirror tm=trees.getTypeMirror(p);
                        check(tm!=null&&(role(tm)==r||tm.getKind()==TypeKind.NULL));
                        var prev=observed.putIfAbsent(t,r);
                        if(prev!=null){check(prev==r);return;}
                        if(t.getKind()==Tree.Kind.NULL_LITERAL){sites.add(r+":null");return;}
                        if(t instanceof ParenthesizedTree x){value(child(p,x.getExpression()),r);return;}
                        if(t instanceof ConditionalExpressionTree x){
                            sites.add(r+":choice");value(child(p,x.getTrueExpression()),r);value(child(p,x.getFalseExpression()),r);return;
                        }
                        if(t instanceof IdentifierTree id){
                            var e=symbol(p);var m=method(p);
                            check(e!=null&&m!=null&&m.equals(locals.get(e)));
                            reused.add(e);sites.add(r+":local:"+id.getName());return;
                        }
                        if(t instanceof MemberSelectTree x){
                            var e=symbol(p);
                            check(e!=null&&role(e.getEnclosingElement())==r&&e.getKind()==ElementKind.ENUM_CONSTANT
                                &&r.values.contains(e.getSimpleName().toString())
                                &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)));
                            type(child(p,x.getExpression()),r);sites.add(r+":const:"+x.getIdentifier());return;
                        }
                        if(t instanceof MethodInvocationTree x){
                            var f=exec(p);
                            String name=f.getSimpleName().toString();
                            check(r==Role.CARDINAL&&role(f.getEnclosingElement())==r
                                &&Set.of("rotateY","rotateYCCW","getOpposite").contains(name)
                                &&role(f.getReturnType())==r&&f.getModifiers().contains(Modifier.PUBLIC)
                                &&!f.getModifiers().contains(Modifier.STATIC)&&x.getMethodSelect() instanceof MemberSelectTree
                                &&x.getTypeArguments().isEmpty()&&x.getArguments().isEmpty()&&f.getParameters().isEmpty());
                            var m=(MemberSelectTree)x.getMethodSelect();
                            if(name.startsWith("rotateY"))turns[0]++;
                            sites.add(r+":"+name);value(child(child(p,m),m.getExpression()),r);return;
                        }
                        check(false);
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                        var r=role(symbol(p));
                        if(r!=null){check(!t.isStatic());type(p,r);return null;}
                        for(var x:Role.values())check(!t.getQualifiedIdentifier().toString().contains(x.owner(legacy)));
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        var r=e==null?null:role(e.asType());
                        if(r!=null){
                            var m=method(p);
                            check(m!=null&&p.getParentPath().getLeaf() instanceof BlockTree&&e.getKind()==ElementKind.LOCAL_VARIABLE
                                &&t.getInitializer()!=null&&t.getModifiers().getAnnotations().isEmpty());
                            type(child(p,t.getType()),r);value(child(p,t.getInitializer()),r);
                            locals.put(e,m);sites.add(r+":decl:"+t.getName());
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitBinary(BinaryTree t,Void v){
                        if(t.getKind()==Tree.Kind.EQUAL_TO||t.getKind()==Tree.Kind.NOT_EQUAL_TO){
                            var p=getCurrentPath();var a=child(p,t.getLeftOperand());var b=child(p,t.getRightOperand());
                            var l=role(trees.getTypeMirror(a));var r=role(trees.getTypeMirror(b));
                            if(l!=null||r!=null){
                                var selected=l==null?r:l;
                                sites.add(selected+":compare:"+t.getKind());
                                value(a,selected);value(b,selected);
                            }
                        }
                        return super.visitBinary(t,v);
                    }
                    @Override public Void visitAssignment(AssignmentTree t,Void v){
                        var p=getCurrentPath();var l=child(p,t.getVariable());
                        var r=role(trees.getTypeMirror(l));
                        if(r!=null){
                            check(l.getLeaf() instanceof IdentifierTree);
                            value(l,r);value(child(p,t.getExpression()),r);
                            sites.add("assign:"+l.getLeaf());
                        }
                        return super.visitAssignment(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var f=exec(p);
                        var r=role(f.getEnclosingElement());
                        if(r!=null){
                            if(f.getSimpleName().contentEquals("getHorizontalIndex")){
                                check(r==Role.CARDINAL&&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)
                                    &&f.getReturnType().getKind()==TypeKind.INT&&f.getParameters().isEmpty()&&t.getArguments().isEmpty()
                                    &&t.getTypeArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree);
                                var q=(MemberSelectTree)t.getMethodSelect();
                                value(child(child(p,q),q.getExpression()),r);sites.add("horizontal-index");
                            }else check(observed.containsKey(t));
                        }
                        else {
                            // Capture numbers are javac task-local; bounds and the invoked signature still must match.
                            String result=trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+ of ", "capture of ");
                            surrounding.add("invoke:"+signature(f)+":"+result);
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        surrounding.add("new:"+signature(exec(getCurrentPath())));
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var p=getCurrentPath();var e=exec(p);
                        check(role(e.getEnclosingElement())==null&&role(trees.getTypeMirror(child(p,t.getQualifierExpression())))==null);
                        surrounding.add("ref:"+signature(e));return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var e=exec(getCurrentPath());surrounding.add("method:"+signature(e));return super.visitMethod(t,v);
                    }
                    @Override public Void scan(Tree t,Void v){
                        if(t instanceof IdentifierTree||t instanceof MemberSelectTree){
                            var p=child(getCurrentPath(),t);var e=symbol(p);
                            if(role(e)!=null)check(typed.containsKey(t));
                            else if(e!=null&&role(e.asType())!=null)check(observed.containsKey(t));
                        }
                        return super.scan(t,v);
                    }
                }
                new Scope().scan(unit,null);
                check(turns[0]>0&&reused.equals(locals.keySet()));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected closed native direction turns with only exact local value flow and admitted primitive observations");}
}
