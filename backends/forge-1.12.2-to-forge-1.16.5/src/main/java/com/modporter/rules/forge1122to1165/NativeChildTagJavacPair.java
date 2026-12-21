package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed source projection with existing explicit class guards; no implicit tag creation. */
final class NativeChildTagJavacPair {
    private static final String STACK="net.minecraft.item.ItemStack";
    private static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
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
                throw new IllegalArgumentException("Native open/guarded child tag attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var stack=Objects.requireNonNull(task.getElements().getTypeElement(STACK));
            var tag=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(stack)==null&&trees.getPath(tag)==null&&stack.getModifiers().contains(Modifier.FINAL));
            String root=legacy?"getTagCompound":"getTag", child=legacy?"getSubCompound":"getChildTag";
            var typeSites=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var calls=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                String span(Tree t){
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                void replace(Tree t,String v){
                    if(!legacy)return;
                    String before=span(t);int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    edits.add(new Edit(a,a+before.length(),before,v));
                }
                void type(TreePath p){
                    check(tag.equals(sym(p)));var t=p.getLeaf();typeSites.add(t);
                    String before=span(t);check(Set.of(legacy?OLD:NEW,legacy?"NBTTagCompound":"CompoundNBT").contains(before));
                    replace(t,before.equals(OLD)?NEW:"CompoundNBT");
                }
                TreePath as(TreePath p,Class<?> c){check(c.isInstance(p.getLeaf()));return p;}
                TreePath parens(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree a)p=at(p,a.getExpression());return p;}
                TreePath at(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
                ExecutableElement method(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                void id(TreePath p,Element wanted){check(p.getLeaf() instanceof IdentifierTree&&wanted.equals(sym(p)));}
                void primitive(TreePath p){
                    check(p.getLeaf() instanceof LiteralTree || (p.getLeaf() instanceof UnaryTree a&&
                        Set.of(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS).contains(a.getKind())&&a.getExpression() instanceof LiteralTree));
                }
                MethodInvocationTree invoke(TreePath p,Element owner,Element receiver,String name,String ret,String... params){
                    var t=(MethodInvocationTree)as(p,MethodInvocationTree.class).getLeaf();var f=method(p);
                    check(owner.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(name)&&f.getReturnType().toString().equals(ret)&&
                        f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)&&
                        f.getParameters().stream().map(v->v.asType().toString()).toList().equals(List.of(params))&&t.getTypeArguments().isEmpty());
                    var m=(MemberSelectTree)as(at(p,t.getMethodSelect()),MemberSelectTree.class).getLeaf();
                    id(at(at(p,m),m.getExpression()),receiver);check(span(m).equals(span(m.getExpression())+"."+name));
                    calls.add(t);return t;
                }
                void guard(TreePath p,Element value){
                    var t=(IfTree)as(p,IfTree.class).getLeaf();check(t.getElseStatement()==null);
                    var then=(ReturnTree)as(at(p,t.getThenStatement()),ReturnTree.class).getLeaf();
                    primitive(at(at(p,then),then.getExpression()));
                    var q=parens(at(p,t.getCondition()));var or=(BinaryTree)as(q,BinaryTree.class).getLeaf();check(or.getKind()==Tree.Kind.CONDITIONAL_OR);
                    var l=parens(at(q,or.getLeftOperand()));var nil=(BinaryTree)as(l,BinaryTree.class).getLeaf();
                    check(nil.getKind()==Tree.Kind.EQUAL_TO&&nil.getRightOperand().getKind()==Tree.Kind.NULL_LITERAL);
                    id(at(l,nil.getLeftOperand()),value);
                    var r=parens(at(q,or.getRightOperand()));var ne=(BinaryTree)as(r,BinaryTree.class).getLeaf();check(ne.getKind()==Tree.Kind.NOT_EQUAL_TO);
                    var gc=at(r,ne.getLeftOperand());var get=(MethodInvocationTree)as(gc,MethodInvocationTree.class).getLeaf();
                    var e=method(gc);
                    check(e.getEnclosingElement().toString().equals("java.lang.Object")&&e.getSimpleName().contentEquals("getClass")&&
                        get.getArguments().isEmpty()&&get.getTypeArguments().isEmpty());
                    var sel=(MemberSelectTree)as(at(gc,get.getMethodSelect()),MemberSelectTree.class).getLeaf();
                    id(at(at(gc,sel),sel.getExpression()),value);calls.add(get);
                    var lit=(MemberSelectTree)as(at(r,ne.getRightOperand()),MemberSelectTree.class).getLeaf();
                    check(lit.getIdentifier().contentEquals("class"));
                    type(at(at(r,lit),lit.getExpression()));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=at(getCurrentPath(),t.getQualifiedIdentifier());if(tag.equals(sym(p))){check(!t.isStatic());type(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var p=getCurrentPath();var e=method(p);surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    if(t.getBody()==null||!t.getBody().toString().contains(child))return super.visitMethod(t,v);
                    check(e.getModifiers().contains(Modifier.STATIC)&&!e.getModifiers().contains(Modifier.SYNCHRONIZED)&&
                        Set.of("java.lang.String","int").contains(e.getReturnType().toString())&&t.getParameters().size()==2&&
                        e.getParameters().get(0).asType().toString().equals(STACK)&&e.getParameters().get(1).asType().toString().equals("java.lang.String"));
                    var statements=t.getBody().getStatements();check(statements.size()==5);
                    var body=at(p,t.getBody());
                    var rp=at(body,statements.get(0));var rv=(VariableTree)as(rp,VariableTree.class).getLeaf();type(at(rp,rv.getType()));
                    var g0=invoke(at(rp,rv.getInitializer()),stack,e.getParameters().get(0),root,tag.toString());
                    replace(g0.getMethodSelect(),span(((MemberSelectTree)g0.getMethodSelect()).getExpression())+".getTag");
                    guard(at(body,statements.get(1)),sym(rp));
                    var cp=at(body,statements.get(2));var cv=(VariableTree)as(cp,VariableTree.class).getLeaf();type(at(cp,cv.getType()));
                    var gp=at(cp,cv.getInitializer());var g1=invoke(gp,stack,e.getParameters().get(0),child,tag.toString(),"java.lang.String");
                    id(at(gp,g1.getArguments().get(0)),e.getParameters().get(1));
                    replace(g1.getMethodSelect(),span(((MemberSelectTree)g1.getMethodSelect()).getExpression())+".getChildTag");
                    guard(at(body,statements.get(3)),sym(cp));
                    var ap=at(body,statements.get(4));var answer=(ReturnTree)as(ap,ReturnTree.class).getLeaf();
                    var arg=at(ap,answer.getExpression());String out=e.getReturnType().toString(), n=out.equals("int")?(legacy?"getInteger":"getInt"):"getString";
                    var read=invoke(arg,tag,sym(cp),n,out,"java.lang.String");
                    check(read.getArguments().get(0) instanceof LiteralTree k&&k.getValue() instanceof String);
                    replace(read.getMethodSelect(),span(((MemberSelectTree)read.getMethodSelect()).getExpression())+(out.equals("int")?".getInt":".getString"));
                    sites.add(e.toString()+":"+out+":"+span(read.getArguments().get(0)));
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var e=method(getCurrentPath());
                    if(!calls.contains(t)){
                        check(!(stack.equals(e.getEnclosingElement())&&Set.of(root,child).contains(e.getSimpleName().toString())));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    }return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=method(getCurrentPath());check(!stack.equals(e.getEnclosingElement())&&!tag.equals(e.getEnclosingElement()));
                    return super.visitMemberReference(t,v);
                }
                void typeRef(Tree t){if(tag.equals(sym(getCurrentPath())))check(typeSites.contains(t));}
                @Override public Void visitIdentifier(IdentifierTree t,Void v){typeRef(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){typeRef(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            check(!sites.isEmpty());return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("External or insufficiently guarded ItemStack child compound source");}
}
