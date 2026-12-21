package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** The observable is just stock wire serialization. Empty StringNBT is interned and may not escape. */
final class NativeStringListWireJavacPair {
    private static final String PREFIX="net.minecraft.nbt.";
    private static final String OLD_ROOT=PREFIX+"NBTTagCompound", NEXT_ROOT=PREFIX+"CompoundNBT";
    private static final String OLD_LIST=PREFIX+"NBTTagList", NEXT_LIST=PREFIX+"ListNBT";
    private static final String OLD_STR=PREFIX+"NBTTagString", NEXT_STR=PREFIX+"StringNBT";
    private static final String STREAM=PREFIX+"CompressedStreamTools";
    private static final String TEXT="java.lang.String";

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
                throw new IllegalArgumentException("Legacy string-list wire attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var root=task.getElements().getTypeElement(old?OLD_ROOT:NEXT_ROOT);
            var list=task.getElements().getTypeElement(old?OLD_LIST:NEXT_LIST);
            var text=task.getElements().getTypeElement(old?OLD_STR:NEXT_STR);
            var writer=task.getElements().getTypeElement(STREAM);
            for(var e:List.of(root,list,text,writer))check(trees.getPath(e)==null,"Source shadows pinned NBT owner");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){
                    var e=sym(p);check(e instanceof ExecutableElement,"Unresolved Java callable");return (ExecutableElement)e;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){
                    int a=start(t),b=end(t);check(a>=0&&b>a&&b<=input.length(),"Unstable literal wire source span");
                    return input.substring(a,b);
                }
                void rewrite(Tree t,String dst){if(old)edits.add(new Edit(start(t),end(t),span(t),dst));}
                void replaceType(TreePath path,TypeElement exact,String newType){
                    check(exact.equals(sym(path)),"Wrong NBT type symbol");
                    var t=path.getLeaf();var or=span(t);
                    check(or.equals(exact.toString())||or.equals(exact.getSimpleName().toString()),"Unexpected NBT type spelling");
                    String dst=or.contains(".")?newType:newType.substring(newType.lastIndexOf('.')+1);
                    allowed.add(t);rewrite(t,dst);
                }
                boolean type(TreePath p,TypeElement type){
                    var e=trees.getTypeMirror(p);return e!=null&&task.getTypes().isSameType(e,type.asType());
                }
                boolean call(TreePath p,String declaring,String name,boolean stat,String... parameters){
                    if(!(p.getLeaf() instanceof MethodInvocationTree t))return false;
                    var e=fn(p);
                    if(!e.getEnclosingElement().toString().equals(declaring)||!e.getSimpleName().contentEquals(name)
                       ||e.getModifiers().contains(Modifier.STATIC)!=stat||!t.getTypeArguments().isEmpty()
                       ||t.getArguments().size()!=parameters.length||e.getParameters().size()!=parameters.length)return false;
                    for(int i=0;i<parameters.length;i++)
                        if(!parameters[i].equals(e.getParameters().get(i).asType().toString()))return false;
                    return true;
                }
                TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                TreePath receiver(TreePath p){
                    var s=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    check(s instanceof MemberSelectTree,"Expected exact qualified wire method");
                    return child(child(p,s),((MemberSelectTree)s).getExpression());
                }
                void nodeLocal(TreePath p,Element e){
                    check(p.getLeaf() instanceof IdentifierTree&&Objects.equals(sym(p),e),"Alias of fresh wire node is held");
                    allowed.add(p.getLeaf());
                }
                void memberRename(TreePath p,String newName){
                    if(!old)return;
                    var s=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    var selector=(MemberSelectTree)s;
                    String oldName=selector.getIdentifier().toString();
                    int b=end(s);check(input.substring(b-oldName.length(),b).equals(oldName),"Unexpected NBT member spelling");
                    edits.add(new Edit(b-oldName.length(),b,oldName,newName));
                }
                VariableElement allocate(TreePath path,TypeElement owner,String newType){
                    check(path.getLeaf() instanceof VariableTree,"Requires fresh local wire node");
                    var t=(VariableTree)path.getLeaf();var v=sym(path);
                    check(v instanceof VariableElement&&v.getKind()==ElementKind.LOCAL_VARIABLE
                            &&task.getTypes().isSameType(v.asType(),owner.asType())
                            &&t.getModifiers().getAnnotations().isEmpty(),"Unproved wire declaration");
                    replaceType(child(path,t.getType()),owner,newType);
                    var init=child(path,t.getInitializer());
                    check(init.getLeaf() instanceof NewClassTree,"Borrowed compound/list held");
                    var ctor=(NewClassTree)init.getLeaf();var e=fn(init);
                    check(e.getEnclosingElement().equals(owner)&&e.getParameters().isEmpty()
                          &&ctor.getArguments().isEmpty()&&ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&type(init,owner),
                          "Custom wire node held");
                    allowed.add(ctor);replaceType(child(init,ctor.getIdentifier()),owner,newType);
                    return (VariableElement)v;
                }
                TreePath expression(TreePath s){
                    check(s.getLeaf() instanceof ExpressionStatementTree,"Expected standalone wire operation");
                    return child(s,((ExpressionStatementTree)s.getLeaf()).getExpression());
                }
                TreePath updatedEntry(TreePath p,VariableElement exactList){
                    if(p.getLeaf() instanceof EnhancedForLoopTree f){
                        p=child(p,f.getStatement());
                        if(p.getLeaf() instanceof BlockTree b){
                            check(b.getStatements().size()==1,"Owned text list loop must only append a tag");
                            p=child(p,b.getStatements().get(0));
                        }
                    }
                    var outer=expression(p);
                    if(old)check(call(outer,list.toString(),"appendTag",false,PREFIX+"NBTBase"),"Not a pinned legacy list append");
                    else {
                        var f=fn(outer);
                        check(outer.getLeaf() instanceof MethodInvocationTree i&&i.getArguments().size()==1&&i.getTypeArguments().isEmpty()
                              &&f.getEnclosingElement().toString().equals("java.util.AbstractList")&&f.getSimpleName().contentEquals("add")
                              &&f.getParameters().size()==1&&f.getReturnType().toString().equals("boolean")
                              &&!f.getModifiers().contains(Modifier.STATIC),"Unexpected modern list append binding");
                    }
                    nodeLocal(receiver(outer),exactList);memberRename(outer,"add");allowed.add(outer.getLeaf());
                    var inner=arg(outer,0);
                    if(old){
                        check(inner.getLeaf() instanceof NewClassTree,"Unproved text tag producer");
                        var ctor=(NewClassTree)inner.getLeaf();var f=fn(inner);
                        check(f.getEnclosingElement().equals(text)&&f.getParameters().size()==1&&
                            f.getParameters().get(0).asType().toString().equals(TEXT)&&ctor.getArguments().size()==1&&
                            ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&ctor.getTypeArguments().isEmpty(),
                            "Non-native text tag constructor");
                        var id=child(inner,ctor.getIdentifier());
                        check(text.equals(sym(id))&&(span(id.getLeaf()).equals("NBTTagString")||span(id.getLeaf()).equals(OLD_STR)),
                            "Unproved tag constructor qualifier");
                        check(!span(ctor).contains("/*")&&!span(ctor).contains("//"),"Preserve comments in ambiguous text tag constructor");
                        allowed.add(id.getLeaf());allowed.add(ctor);
                        var value=child(inner,ctor.getArguments().get(0));
                        rewrite(ctor,NEXT_STR+".valueOf(java.util.Objects.requireNonNull("+span(value.getLeaf())+", \"Null string not allowed\"))");
                        return value;
                    }
                    check(call(inner,NEXT_STR,"valueOf",true,TEXT)&&text.equals(sym(receiver(inner)))&&type(inner,text),
                          "Target text factory binding is not exact");
                    allowed.add(inner.getLeaf());allowed.add(receiver(inner).getLeaf());
                    var qualified=arg(inner,0);
                    check(call(qualified,"java.util.Objects","requireNonNull",true,"T",TEXT),"Exact legacy null guard missing");
                    var e=fn(qualified);
                    check(trees.getPath(e.getEnclosingElement())==null&&sym(receiver(qualified)).equals(task.getElements().getTypeElement("java.util.Objects")),
                          "Source shadows null guard");
                    var msg=arg(qualified,1);
                    check(msg.getLeaf() instanceof LiteralTree l&&"Null string not allowed".equals(l.getValue()),"Legacy null failure text changed");
                    allowed.add(qualified.getLeaf());
                    return arg(qualified,0);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var id=t.getQualifiedIdentifier();
                    String name=id.toString();
                    if(old&&name.equals(OLD_ROOT))rewrite(id,NEXT_ROOT);
                    if(old&&name.equals(OLD_LIST))rewrite(id,NEXT_LIST);
                    if(old&&name.equals(OLD_STR)){
                        check(!t.isStatic()&&span(t).equals("import "+OLD_STR+";"),"Unproved text tag import");
                        rewrite(t,"");
                    }
                    return null;
                }
                @Override public Void visitMethod(MethodTree t,Void ignored){
                    var path=getCurrentPath();var e=fn(path);
                    surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                    if(t.getBody()==null||!e.getReturnType().toString().equals("void")||t.getBody().getStatements().size()<5)
                        return super.visitMethod(t,ignored);
                    var body=child(path,t.getBody());var stmts=t.getBody().getStatements();
                    var last=stmts.get(stmts.size()-1);
                    if(!(last instanceof ExpressionStatementTree end))return super.visitMethod(t,ignored);
                    var sink=child(child(body,last),end.getExpression());
                    if(!call(sink,STREAM,"write",true,root.toString(),"java.io.DataOutput"))return super.visitMethod(t,ignored);
                    check(writer.equals(sym(receiver(sink))),"Evaluated stream qualifier held");
                    var rootLocal=allocate(child(body,stmts.get(0)),root,NEXT_ROOT);
                    var listLocal=allocate(child(body,stmts.get(1)),list,NEXT_LIST);
                    for(int i=2;i<stmts.size()-2;i++){
                        var p=child(body,stmts.get(i));var value=updatedEntry(p,listLocal);
                        sites.add((p.getLeaf() instanceof EnhancedForLoopTree?"loop:":"append:")+span(value.getLeaf()));
                    }
                    var attach=expression(child(body,stmts.get(stmts.size()-2)));
                    check(call(attach,root.toString(),old?"setTag":"put",false,TEXT,old?PREFIX+"NBTBase":PREFIX+"INBT"),
                          "Unproved attachment owner/type");
                    nodeLocal(receiver(attach),rootLocal);
                    nodeLocal(arg(attach,1),listLocal);
                    var key=arg(attach,0);
                    check(key.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof String,"Dynamic string list key held");
                    memberRename(attach,"put");allowed.add(attach.getLeaf());
                    nodeLocal(arg(sink,0),rootLocal);allowed.add(sink.getLeaf());
                    sites.add("terminal wire:"+span(key.getLeaf())+":"+span(arg(sink,1).getLeaf()));
                    return super.visitMethod(t,ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                    var e=fn(getCurrentPath());var owner=e.getEnclosingElement();
                    if(!allowed.contains(t)){
                        check(!Set.of(root,list,text,writer).contains(owner),"Unproved compound/list/text/stream operation");
                        surrounding.add("call:"+owner+"#"+e+":"+e.getReturnType());
                    }
                    return super.visitMethodInvocation(t,ignored);
                }
                @Override public Void visitNewClass(NewClassTree t,Void ignored){
                    var e=fn(getCurrentPath());var owner=e.getEnclosingElement();
                    if(!allowed.contains(t)){
                        check(!Set.of(root,list,text).contains(owner),"Unowned NBT node or reference escape");
                        surrounding.add("new:"+owner+"#"+e);
                    }
                    return super.visitNewClass(t,ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                    var e=fn(getCurrentPath());
                    check(!Set.of(root,list,text,writer).contains(e.getEnclosingElement()),"Unproved wire method reference");
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,ignored);
                }
                void checkUse(Tree t){
                    var x=sym(getCurrentPath());
                    if(x!=null&&(Set.of(root,list,text).contains(x)||x instanceof VariableElement v&&
                         Set.of(root.toString(),list.toString(),text.toString()).contains(v.asType().toString())))
                        check(allowed.contains(t),"NBT object escapes the owned wire graph");
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void ignored){checkUse(t);return super.visitIdentifier(t,ignored);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){checkUse(t);return super.visitMemberSelect(t,ignored);}
            }.scan(unit,null);
            check(!sites.isEmpty(),"No closed NBT string-list wire source graph");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing wire source node");return new TreePath(p,t);}
    private static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
}
