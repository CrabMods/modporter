package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Read the ordered key view of a stock decoded compound, without escaping the view or its owner. */
final class NativeDecodedNbtIntegerKeysJavacPair {
    private static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
    private static final String STREAM="net.minecraft.nbt.CompressedStreamTools";
    private static final String STRING="java.lang.String";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> classpath,String filename,String input,boolean old)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return input;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Legacy decoded NBT key iteration attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var root=Objects.requireNonNull(task.getElements().getTypeElement(old?OLD:NEW));
            var stream=Objects.requireNonNull(task.getElements().getTypeElement(STREAM));
            var fileStream=Objects.requireNonNull(task.getElements().getTypeElement("java.io.FileInputStream"));
            for(var x:List.of(root,stream,fileStream))check(trees.getPath(x)==null,"Non-native decoded iteration owner");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var compounds=new HashMap<Element,Element>();
            var loops=new IdentityHashMap<Tree,Map.Entry<Element,Element>>();
            var readLoops=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var resources=new HashSet<Element>();
            var traversed=new HashSet<Element>();
            var resourceUses=new IdentityHashMap<Tree,Element>();
            var assignments=new HashSet<Element>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement,"Unresolved callable");return (ExecutableElement)e;}
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=input.length(),"Bad source span");return input.substring(a,b);}
                void replace(Tree t,String value){if(old)edits.add(new Edit(start(t),end(t),span(t),value));}
                void member(TreePath p,String target){
                    if(!old)return;
                    var t=(MemberSelectTree)((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    var n=t.getIdentifier().toString();int b=end(t);
                    check(input.substring(b-n.length(),b).equals(n),"Unknown native selector spelling");
                    edits.add(new Edit(b-n.length(),b,n,target));
                }
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                    }
                    return null;
                }
                TreePath receiver(TreePath p){
                    var t=(MethodInvocationTree)p.getLeaf();
                    check(t.getMethodSelect() instanceof MemberSelectTree,"Expected qualified NBT or JDK selector");
                    var s=(MemberSelectTree)t.getMethodSelect();return child(child(p,s),s.getExpression());
                }
                TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                boolean signature(TreePath p,Element owner,String name,String result,boolean stat,String... args){
                    if(!(p.getLeaf() instanceof MethodInvocationTree t))return false;
                    var e=fn(p);
                    return owner.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(name)
                        &&e.getModifiers().contains(Modifier.PUBLIC)&&e.getModifiers().contains(Modifier.STATIC)==stat
                        &&e.getReturnType().toString().equals(result)&&t.getTypeArguments().isEmpty()
                        &&t.getArguments().size()==args.length&&
                        e.getParameters().stream().map(k->k.asType().toString()).toList().equals(Arrays.asList(args));
                }
                void rootType(TreePath t){
                    check(root.equals(sym(t)),"Non-native compound spelling");
                    var naming=span(t.getLeaf());check(Set.of(root.toString(),root.getSimpleName().toString()).contains(naming),"Unknown compound spelling");
                    allowed.add(t.getLeaf());replace(t.getLeaf(),naming.contains(".")?NEW:"CompoundNBT");
                }
                Element local(TreePath t){
                    var e=sym(t);var m=method(t);
                    check(t.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(compounds.get(e)),"Borrowed compound or compound from another scope");
                    allowed.add(t.getLeaf());return e;
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var q=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(root.equals(sym(q))){check(!t.isStatic(),"Unsupported static import");rootType(q);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(root.toString())){
                        var m=method(p);check(m!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE
                            &&t.getModifiers().getAnnotations().isEmpty()&&p.getParentPath().getLeaf() instanceof BlockTree,"Compound must be an owned local");
                        rootType(child(p,t.getType()));
                        var a=child(p,t.getInitializer());
                        check(signature(a,stream,"readCompressed",root.toString(),true,"java.io.InputStream")
                            &&stream.equals(sym(receiver(a))),"Compound is not from the native compressed reader");
                        var resource=arg(a,0);var s=sym(resource);
                        check(resource.getLeaf() instanceof IdentifierTree&&s!=null&&s.getKind()==ElementKind.RESOURCE_VARIABLE
                            &&resources.add(s),"Expected a single owned FileInputStream resource");
                        var r=trees.getPath(s);check(r!=null&&method(r).equals(m)&&r.getLeaf() instanceof VariableTree,"Unknown decoded resource scopes");
                        var init=child(r,((VariableTree)r.getLeaf()).getInitializer());var f=fn(init);
                        check(init.getLeaf() instanceof NewClassTree ctor&&fileStream.equals(f.getEnclosingElement())
                            &&f.getParameters().size()==1&&f.getParameters().get(0).asType().toString().equals("java.io.File")
                            &&ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&ctor.getTypeArguments().isEmpty(),
                            "Stream must be an exact new FileInputStream(File)");
                        allowed.add(resource.getLeaf());allowed.add(a.getLeaf());compounds.put(e,m);
                        sites.add("decoded:"+span(resource.getLeaf()));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitEnhancedForLoop(EnhancedForLoopTree t,Void v){
                    var p=getCurrentPath();var call=child(p,t.getExpression());
                    if(signature(call,root,old?"getKeySet":"keySet","java.util.Set<java.lang.String>",false)){
                        var e=local(receiver(call));var key=sym(child(p,t.getVariable()));
                        check(key!=null&&key.asType().toString().equals(STRING)&&t.getVariable().getModifiers().getAnnotations().isEmpty(),
                            "Expected a typed scalar key iteration");
                        loops.put(t,Map.entry(e,key));traversed.add(e);
                        allowed.add(call.getLeaf());member(call,"keySet");sites.add("loop:"+key);
                    }
                    return super.visitEnhancedForLoop(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(signature(p,root,old?"getInteger":"getInt","int",false,STRING)){
                        var scope=Optional.<Map.Entry<Element,Element>>empty();Tree loop=null;
                        for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                            if(loops.containsKey(q.getLeaf())){scope=Optional.of(loops.get(q.getLeaf()));loop=q.getLeaf();break;}
                            if(q.getLeaf() instanceof MethodTree||q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)break;
                        }
                        var binding=scope.orElseThrow(()->new IllegalArgumentException("Integer read outside its own key iteration"));
                        var key=arg(p,0);
                        check(binding.getKey().equals(local(receiver(p)))&&key.getLeaf() instanceof IdentifierTree&&
                             binding.getValue().equals(sym(key)),"Integer read must use its own loop key");
                        readLoops.add(loop);member(p,"getInt");sites.add("int:"+span(key.getLeaf()));
                    }else if(!allowed.contains(t)){
                        check(!root.equals(e.getEnclosingElement())&&!stream.equals(e.getEnclosingElement()),"Escaped compound or unsupported native operation");
                        surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());
                    check(!e.getReturnType().toString().equals(root.toString()),"Compound return escapes scope");
                    surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());check(!root.equals(e.getEnclosingElement()),"Unowned compound allocation");
                    surrounding.add("new:"+e.getEnclosingElement()+"#"+e);return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());
                    check(!root.equals(e.getEnclosingElement())&&!stream.equals(e.getEnclosingElement()),"Escaping native reference held");
                    surrounding.add("reference:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,v);
                }
                void assignment(ExpressionTree value){
                    assignments.add(sym(child(getCurrentPath(),value)));
                }
                @Override public Void visitAssignment(AssignmentTree t,Void v){
                    assignment(t.getVariable());return super.visitAssignment(t,v);
                }
                @Override public Void visitCompoundAssignment(CompoundAssignmentTree t,Void v){
                    assignment(t.getVariable());return super.visitCompoundAssignment(t,v);
                }
                void verify(Tree t){
                    var e=sym(getCurrentPath());
                    if(e!=null&&e.getKind()==ElementKind.RESOURCE_VARIABLE)resourceUses.put(t,e);
                    if(e!=null&&(root.equals(e)||e instanceof VariableElement ve&&ve.asType().toString().equals(root.toString())))
                        check(allowed.contains(t),"Compound, its key view, or file resource escapes scope");
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            for(var use:resourceUses.entrySet())
                if(resources.contains(use.getValue()))check(allowed.contains(use.getKey()),"File resource used outside the ordered decoder");
            check(!loops.isEmpty()&&readLoops.equals(loops.keySet())&&traversed.equals(compounds.keySet())
                &&loops.values().stream().noneMatch(x->assignments.contains(x.getValue())),"Missing owned primitive iteration or reassigned loop key");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing iteration source node");return new TreePath(p,t);}
    private static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
}
