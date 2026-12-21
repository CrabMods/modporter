package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Legacy 26/12/26 BlockPos in a typed, matched pair of named persistent long slots. */
final class NativeSavedPackedPositionJavacPair {
    private static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
    private static final String POS="net.minecraft.util.math.BlockPos", STREAM="net.minecraft.nbt.CompressedStreamTools";
    private static final String PACK="modporter$packSavedPosition", UNPACK="modporter$unpackSavedPosition";
    private static final String PACK_BODY="private static long "+PACK+"("+POS+" p) {\n"
        +"        return ((p.getX() & 0x3ffffffL) << 38) | ((p.getY() & 0xfffL) << 26) | (p.getZ() & 0x3ffffffL);\n"
        +"    }";
    private static final String UNPACK_BODY="private static "+POS+" "+UNPACK+"(long p) {\n"
        +"        return new "+POS+"((int)(p >> 38), (int)(p << 26 >> 52), (int)(p << 38 >> 38));\n"
        +"    }";

    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> classpath,String filename,String input,boolean old)throws Exception {
        check(!old||(!input.contains(PACK)&&!input.contains(UNPACK)),"Colliding compatibility name");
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
                throw new IllegalArgumentException("Legacy saved packed position attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var root=Objects.requireNonNull(task.getElements().getTypeElement(old?OLD:NEW));
            var pos=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            var stream=Objects.requireNonNull(task.getElements().getTypeElement(STREAM));
            for(var e:List.of(root,pos,stream))check(trees.getPath(e)==null,"Non-native symbol");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree,"One concrete source owner required");
                var top=(ClassTree)unit.getTypeDecls().get(0);check(top.getKind()==Tree.Kind.CLASS,"Closed type required");
                var author=trees.getElement(TreePath.getPath(unit,top));
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var owned=new HashMap<Element,Element>();
                var streamReadRoots=new HashSet<Element>();
                var serializedRoots=new HashMap<Element,Integer>();
                var slotWritePositions=new HashMap<Element,List<Integer>>();
                var reads=new TreeSet<String>();var writes=new TreeSet<String>();var otherKeys=new TreeSet<String>();
                var helperNames=new HashSet<String>();
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){
                        var e=sym(p);check(e instanceof ExecutableElement,"Unresolved callable");return (ExecutableElement)e;
                    }
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=input.length(),"Bad source span");return input.substring(a,b);}
                    void replace(Tree t,String value){if(old)edits.add(new Edit(start(t),end(t),span(t),value));}
                    void member(TreePath p,String target){
                        if(!old)return;
                        var t=(MemberSelectTree)((MethodInvocationTree)p.getLeaf()).getMethodSelect();var n=t.getIdentifier().toString();
                        int b=end(t);check(input.substring(b-n.length(),b).equals(n),"Bad source selector span");
                        edits.add(new Edit(b-n.length(),b,n,target));
                    }
                    TreePath receiver(TreePath p){
                        var t=(MethodInvocationTree)p.getLeaf();
                        check(t.getMethodSelect() instanceof MemberSelectTree,"Type-qualified direct old methods required");
                        var s=(MemberSelectTree)t.getMethodSelect();return child(child(p,s),s.getExpression());
                    }
                    TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                    boolean signature(TreePath p,Element owner,String name,String result,boolean isStatic,String... args){
                        if(!(p.getLeaf() instanceof MethodInvocationTree t))return false;
                        var e=fn(p);
                        return owner.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(name)
                            &&e.getModifiers().contains(Modifier.PUBLIC)&&e.getModifiers().contains(Modifier.STATIC)==isStatic
                            &&e.getReturnType().toString().equals(result)&&t.getTypeArguments().isEmpty()
                            &&t.getArguments().size()==args.length&&
                            e.getParameters().stream().map(k->k.asType().toString()).toList().equals(Arrays.asList(args));
                    }
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return sym(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    Element rootLocal(TreePath p){
                        var e=sym(p);var m=method(p);
                        check(p.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(owned.get(e)),"Borrowed or escaping compound");
                        allowed.add(p.getLeaf());return e;
                    }
                    boolean directStatement(TreePath p){
                        var s=p.getParentPath();var block=s.getParentPath();
                        return s.getLeaf() instanceof ExpressionStatementTree&&block.getLeaf() instanceof BlockTree
                            &&block.getParentPath().getLeaf() instanceof MethodTree;
                    }
                    boolean ctor(TreePath p,Element e,int count){
                        if(!(p.getLeaf() instanceof NewClassTree t))return false;
                        var n=fn(p);
                        return e.equals(n.getEnclosingElement())&&n.getModifiers().contains(Modifier.PUBLIC)
                            &&t.getClassBody()==null&&t.getTypeArguments().isEmpty()&&t.getEnclosingExpression()==null
                            &&n.getParameters().size()==count&&n.getParameters().stream().allMatch(x->x.asType().toString().equals("int"));
                    }
                    String key(TreePath p){
                        check(p.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof String,"Dynamic durable key held");
                        return (String)((LiteralTree)p.getLeaf()).getValue();
                    }
                    void rootType(TreePath t){
                        check(root.equals(sym(t)),"Non-native compound spelling");
                        var spelling=span(t.getLeaf());
                        check(Set.of(root.toString(),root.getSimpleName().toString()).contains(spelling),"Unknown compound spelling");
                        allowed.add(t.getLeaf());
                        replace(t.getLeaf(),spelling.contains(".")?NEW:"CompoundNBT");
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        var name=child(getCurrentPath(),t.getQualifiedIdentifier());
                        if(root.equals(sym(name))){check(!t.isStatic(),"Static NBT import held");rootType(name);}
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=sym(p);
                        if(e!=null&&e.asType().toString().equals(root.toString())){
                            var m=method(p);
                            check(m!=null&&author.equals(m.getEnclosingElement())&&e.getKind()==ElementKind.LOCAL_VARIABLE
                                &&t.getModifiers().getAnnotations().isEmpty()&&p.getParentPath().getLeaf() instanceof BlockTree,
                                "Compound must be local to one verified method");
                            rootType(child(p,t.getType()));
                            var init=child(p,t.getInitializer());
                            if(ctor(init,root,0)){
                                allowed.add(init.getLeaf());rootType(child(init,((NewClassTree)init.getLeaf()).getIdentifier()));
                                sites.add("new");
                            }else{
                                check(signature(init,stream,"read",root.toString(),true,old?"java.io.DataInputStream":"java.io.DataInput")
                                  &&stream.equals(sym(receiver(init))),"Not an authentic local durable NBT producer");
                                allowed.add(init.getLeaf());streamReadRoots.add(e);sites.add("read-stream");
                            }
                            owned.put(e,m);
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);var n=e.getSimpleName().toString();
                        var m=method(p);
                        if(signature(p,root,old?"setLong":"putLong","void",false,"java.lang.String","long")){
                            check(directStatement(p),"Non-standalone or conditional durable write");
                            var rootSink=rootLocal(receiver(p));var name=key(arg(p,0));
                            check(!streamReadRoots.contains(rootSink),"Borrowed read-modify-write compound held");
                            slotWritePositions.computeIfAbsent(rootSink,ignored->new ArrayList<>()).add(start(t));
                            var x=arg(p,1);TreePath value;
                            if(old){
                                check(signature(x,pos,"toLong","long",false),"Unproved old pack role");
                                value=receiver(x);
                            }else{
                                var pack=fn(x);check(author.equals(pack.getEnclosingElement())&&pack.getSimpleName().contentEquals(PACK)
                                    &&((MethodInvocationTree)x.getLeaf()).getMethodSelect() instanceof IdentifierTree,"Unproved installed pack helper");
                                value=arg(x,0);
                            }
                            check(ctor(value,pos,3),"Borrowed/overridden position producer held");
                            String before=span(x.getLeaf());
                            check(!before.contains("//")&&!before.contains("/*"),"Comments in transformed pack span held");
                            allowed.add(x.getLeaf());member(p,"putLong");replace(x.getLeaf(),PACK+"("+span(value.getLeaf())+")");
                            sites.add("write:"+name+":"+span(value.getLeaf()));writes.add(name);
                        }else if(old&&signature(p,pos,"fromLong",POS,true,"long")
                                  ||!old&&author.equals(e.getEnclosingElement())&&n.equals(UNPACK)){
                            check(m!=null&&author.equals(m.getEnclosingElement()),"No durable source owner");
                            if(old)check(pos.equals(sym(receiver(p))),"Evaluated static pack qualifier held");
                            else check(t.getMethodSelect() instanceof IdentifierTree,"Unproved installed unpack helper");
                            var inner=arg(p,0);
                            check(signature(inner,root,"getLong","long",false,"java.lang.String"),"Unproved durable read input");
                            check(streamReadRoots.contains(rootLocal(receiver(inner))),"Packed read does not originate at its native stream");var name=key(arg(inner,0));
                            if(old)replace(t.getMethodSelect(),UNPACK);
                            allowed.add(inner.getLeaf());sites.add("read:"+name);reads.add(name);
                        }else if(signature(p,stream,"write","void",true,root.toString(),"java.io.DataOutput")){
                            check(stream.equals(sym(receiver(p)))&&directStatement(p),"Non-native or conditional stream write");
                            var x=rootLocal(arg(p,0));
                            check(!streamReadRoots.contains(x)&&serializedRoots.put(x,start(t))==null,"Ambiguous or repeated durable serialization");
                            sites.add("write-stream");
                        }else if(signature(p,root,old?"setString":"putString","void",false,"java.lang.String","java.lang.String")){
                            rootLocal(receiver(p));otherKeys.add(key(arg(p,0)));member(p,"putString");sites.add("set-string:"+key(arg(p,0)));
                        }else if(signature(p,root,"getString","java.lang.String",false,"java.lang.String")){
                            rootLocal(receiver(p));otherKeys.add(key(arg(p,0)));sites.add("get-string:"+key(arg(p,0)));
                        }else if(!allowed.contains(t)){
                            check(!root.equals(e.getEnclosingElement())&&!stream.equals(e.getEnclosingElement())&&
                                (!pos.equals(e.getEnclosingElement())||!Set.of("toLong","fromLong").contains(n)),
                                "Other durable operations held");
                            String owner=e.getEnclosingElement().toString();
                            if(owner.equals(old?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i")
                                 &&Set.of("getX","getY","getZ").contains(n)&&e.getParameters().isEmpty()
                                 &&e.getReturnType().toString().equals("int")&&t.getMethodSelect() instanceof MemberSelectTree
                                 &&trees.getTypeMirror(receiver(p)).toString().equals(POS)){
                                check(trees.getPath(e.getEnclosingElement())==null,"Non-native XYZ owner");
                                owner="native BlockPos XYZ accessor";
                            }
                            surrounding.add("call:"+owner+"#"+e+":"+e.getReturnType());
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=fn(getCurrentPath());
                        if(!allowed.contains(t)){
                            check(!root.equals(e.getEnclosingElement()),"Unowned compound creation");
                            surrounding.add("new:"+e.getEnclosingElement()+"#"+e);
                        }
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());
                        check(!root.equals(e.getEnclosingElement())&&!stream.equals(e.getEnclosingElement())&&
                            (!pos.equals(e.getEnclosingElement())||!Set.of("toLong","fromLong").contains(e.getSimpleName().toString())),
                            "Reference escapes durable scope");
                        surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);var n=e.getSimpleName().toString();
                        if(!old&&author.equals(e.getEnclosingElement())&&Set.of(PACK,UNPACK).contains(n)){
                            check(helperNames.add(n)&&span(t).equals(n.equals(PACK)?PACK_BODY:UNPACK_BODY),"Altered helper source");
                            var seen=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void k){
                                    var q=getCurrentPath();var f=fn(q);
                                    check(f.getEnclosingElement().toString().equals("net.minecraft.util.math.vector.Vector3i")
                                        &&trees.getPath(f.getEnclosingElement())==null&&f.getParameters().isEmpty()
                                        &&f.getReturnType().toString().equals("int")&&trees.getTypeMirror(receiver(q)).toString().equals(POS),
                                        "Unknown helper getter binding");
                                    seen.add(f.getSimpleName().toString());return super.visitMethodInvocation(x,k);
                                }
                                @Override public Void visitNewClass(NewClassTree x,Void k){
                                    check(ctor(getCurrentPath(),pos,3),"Unknown helper constructor binding");
                                    seen.add("new");return super.visitNewClass(x,k);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(n.equals(PACK)?List.of("getX","getY","getZ"):List.of("new")),"Helper operation order differs");
                            return null;
                        }
                        check(!e.getReturnType().toString().equals(root.toString()),"Compound return ABI is held");
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                    }
                    void verify(Tree t){
                        var e=sym(getCurrentPath());
                        if(e!=null&&(root.equals(e)||e instanceof VariableElement ve&&ve.asType().toString().equals(root.toString())))
                            check(allowed.contains(t),"Compound reference escapes the local durable graph");
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
                }.scan(unit,null);
                check(!reads.isEmpty()&&reads.equals(writes)&&Collections.disjoint(reads,otherKeys)
                    &&serializedRoots.keySet().equals(slotWritePositions.keySet()),"Missing paired named durable stream operations");
                for(var x:slotWritePositions.entrySet())
                    check(x.getValue().stream().allMatch(at->at<serializedRoots.get(x.getKey())),
                        "A packed coordinate must be written before its own stream serialization");
                if(old){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&input.charAt(at)=='}',"No author type body");
                    edits.add(new Edit(at,at,"","\n    "+PACK_BODY+"\n    "+UNPACK_BODY+"\n"));
                }else check(helperNames.equals(Set.of(PACK,UNPACK)),"No exact helper pair");
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing durable source node");return new TreePath(p,t);}
    private static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
}
