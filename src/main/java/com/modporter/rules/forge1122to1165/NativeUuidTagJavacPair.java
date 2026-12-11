package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed stock M/L Uuid NBT graph. Int-array UUIDs and borrowed roots are separate contracts. */
final class NativeUuidTagJavacPair {
    private static final String UTILITY = "net.minecraft.nbt.NBTUtil";
    private static final String OLD = "net.minecraft.nbt.NBTTagCompound", NEXT = "net.minecraft.nbt.CompoundNBT";
    private static final String UUID = "java.util.UUID";
    private static final String WRITE = "modporter$writeLegacyUuidML", READ = "modporter$readLegacyUuidML";
    private static final String WRITE_BODY = "private static " + NEXT + " " + WRITE + "(" + UUID + " value) {\n"
        + "        " + NEXT + " tag = new " + NEXT + "();\n"
        + "        tag.putLong(\"M\", value.getMostSignificantBits());\n"
        + "        tag.putLong(\"L\", value.getLeastSignificantBits());\n"
        + "        return tag;\n    }";
    private static final String READ_BODY = "private static " + UUID + " " + READ + "(" + NEXT + " tag) {\n"
        + "        return new " + UUID + "(tag.getLong(\"M\"), tag.getLong(\"L\"));\n    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libraries, String filename, String raw, boolean old) throws Exception {
        if (old) check(!raw.contains(WRITE) && !raw.contains(READ), "Generated helper name already appears");
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libraries);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Legacy UUID M/L attribution: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var util=task.getElements().getTypeElement(UTILITY);
            var tag=task.getElements().getTypeElement(old?OLD:NEXT);
            var uuid=task.getElements().getTypeElement(UUID);
            for(var external:List.of(util,tag,uuid)) check(trees.getPath(external)==null,"Source shadow for runtime owner");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units) {
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree,"Expected one top-level author class");
                var cls=(ClassTree)unit.getTypeDecls().get(0);
                check(cls.getKind()==Tree.Kind.CLASS,"Expected author class");
                var author=trees.getElement(TreePath.getPath(unit,cls));
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var declaredHelpers=new HashSet<String>();
                var requiredHelpers=new HashSet<String>();
                new TreePathScanner<Void,Void>() {
                    Element sym(TreePath p){return trees.getElement(p);}
                    int begin(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=begin(t),b=end(t); check(a>=0&&a<b&&b<=raw.length(),"Unstable source span"); return raw.substring(a,b);}
                    void rewrite(Tree t,String next){if(old) edits.add(new Edit(begin(t),end(t),span(t),next));}
                    boolean type(TreePath p,Element id){return task.getTypes().isSameType(trees.getTypeMirror(p),id.asType());}
                    boolean func(TreePath p,Element e,String n,String out,String... args){
                        if(!(p.getLeaf() instanceof MethodInvocationTree t) || !t.getTypeArguments().isEmpty() ||
                           !(sym(p) instanceof ExecutableElement f) || !e.equals(f.getEnclosingElement()) ||
                           !n.contentEquals(f.getSimpleName()) || !out.equals(f.getReturnType().toString()) ||
                           f.getParameters().size()!=args.length || t.getArguments().size()!=args.length)return false;
                        for(int i=0;i<args.length;i++)if(!args[i].equals(f.getParameters().get(i).asType().toString()))return false;
                        return true;
                    }
                    TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                    TreePath recv(TreePath p){
                        var t=(MethodInvocationTree)p.getLeaf();check(t.getMethodSelect() instanceof MemberSelectTree,"Value or implicit qualifier held");
                        var sel=(MemberSelectTree)t.getMethodSelect();return child(child(p,sel),sel.getExpression());
                    }
                    void rename(TreePath p,String name){
                        if(!old)return;
                        var select=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                        check(select instanceof MemberSelectTree,"Expected direct member call");
                        var former=((MemberSelectTree)select).getIdentifier().toString();
                        int b=end(select),a=b-former.length();
                        check(raw.substring(a,b).equals(former),"Unstable member name");
                        edits.add(new Edit(a,b,former,name));
                    }
                    boolean writeCall(TreePath p){return func(p,old?util:author,old?"createUUIDTag":WRITE,tag.toString(),UUID);}
                    boolean readCall(TreePath p){return func(p,old?util:author,old?"getUUIDFromTag":READ,UUID,tag.toString());}
                    void qualify(TreePath p,String helper){
                        var t=(MethodInvocationTree)p.getLeaf();
                        var e=(ExecutableElement)sym(p);
                        check(e.getModifiers().contains(Modifier.STATIC),"Nonstatic UUID utility held");
                        if(old){
                            check(util.equals(sym(recv(p))),"Evaluated UUID utility qualifier held");
                            var rawSelect=span(t.getMethodSelect());
                            check(rawSelect.equals("NBTUtil."+e.getSimpleName())||rawSelect.equals(UTILITY+"."+e.getSimpleName()),"Unstable UUID utility qualifier");
                            rewrite(t.getMethodSelect(),helper);
                        }else check(span(t.getMethodSelect()).equals(helper),"Unexpected generated UUID binding");
                        allowed.add(t);requiredHelpers.add(helper);
                    }
                    void setOrGetScope(TreePath p,boolean set,VariableElement local){
                        var f=recv(p);
                        check(f.getLeaf() instanceof IdentifierTree && local.equals(sym(f)),"NBT root alias held");
                        allowed.add(f.getLeaf());allowed.add(p.getLeaf());
                        var k=arg(p,0);
                        check(k.getLeaf() instanceof LiteralTree && ((LiteralTree)k.getLeaf()).getValue() instanceof String,"Dynamic nested key held");
                        rename(p,set?"put":"getCompound");
                    }
                    void writer(TreePath p){
                        check(writeCall(p),"Non-native UUID writer descriptor");
                        qualify(p,WRITE);
                        sites.add("writer:"+span(arg(p,0).getLeaf()));
                    }
                    @Override public Void visitImport(ImportTree t,Void ignored){
                        var imported=t.getQualifiedIdentifier().toString();
                        check(!(t.isStatic()&&imported.startsWith(UTILITY+".")),"Static UUID utility import held");
                        if(old && imported.equals(OLD))rewrite(t.getQualifiedIdentifier(),NEXT);
                        return null;
                    }
                    @Override public Void visitMethod(MethodTree t,Void ignored){
                        var method=getCurrentPath();var e=(ExecutableElement)sym(method);
                        if(!old && author.equals(e.getEnclosingElement()) && Set.of(READ,WRITE).contains(e.getSimpleName().toString())){
                            var name=e.getSimpleName().toString();
                            check(span(t).equals(name.equals(WRITE)?WRITE_BODY:READ_BODY) && declaredHelpers.add(name),"Changed generated UUID helper");
                            verifyHelper(method,t,name);
                            return null;
                        }
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                        if(t.getBody()==null || !e.getReturnType().toString().equals(UUID))return super.visitMethod(t,ignored);
                        var stmts=t.getBody().getStatements();
                        if(stmts.isEmpty() || !(stmts.get(stmts.size()-1) instanceof ReturnTree))return super.visitMethod(t,ignored);
                        var body=child(method,t.getBody());
                        var last=(ReturnTree)stmts.get(stmts.size()-1);
                        if(!(last.getExpression() instanceof MethodInvocationTree))return super.visitMethod(t,ignored);
                        var result=child(child(body,last),last.getExpression());
                        if(!readCall(result))return super.visitMethod(t,ignored);
                        check(author.equals(e.getEnclosingElement()),"Nested author class closure held");
                        qualify(result,READ);
                        var source=arg(result,0);
                        if(stmts.size()==1 && writeCall(source)){
                            writer(source);
                            sites.add("immediate roundtrip");
                        }else{
                            check(stmts.size()==3 && stmts.get(0) instanceof VariableTree && stmts.get(1) instanceof ExpressionStatementTree,
                                  "Expected fresh private compound and single child write/read");
                            var variable=(VariableTree)stmts.get(0);
                            var declaration=child(body,variable);
                            var local=sym(declaration);
                            check(local instanceof VariableElement && local.asType().toString().equals(tag.toString()),"Not a local stock compound");
                            var declared=child(declaration,variable.getType());
                            check(tag.equals(sym(declared)) && Set.of(old?"NBTTagCompound":"CompoundNBT",tag.toString()).contains(span(declared.getLeaf())),
                                  "Noncanonical local compound type");
                            allowed.add(declared.getLeaf());
                            rewrite(declared.getLeaf(),span(declared.getLeaf()).equals(OLD)?NEXT:"CompoundNBT");
                            var initialization=child(declaration,variable.getInitializer());
                            check(initialization.getLeaf() instanceof NewClassTree,"Borrowed compound held");
                            var ctor=(NewClassTree)initialization.getLeaf();
                            var identifier=child(initialization,ctor.getIdentifier());
                            check(ctor.getClassBody()==null && ctor.getArguments().isEmpty() && tag.equals(sym(identifier)) && type(initialization,tag),"Custom compound constructor held");
                            check(Set.of(old?"NBTTagCompound":"CompoundNBT",tag.toString()).contains(span(identifier.getLeaf())),"Noncanonical constructor type");
                            allowed.add(initialization.getLeaf());allowed.add(identifier.getLeaf());
                            rewrite(identifier.getLeaf(),span(identifier.getLeaf()).equals(OLD)?NEXT:"CompoundNBT");
                            var initial=(ExpressionStatementTree)stmts.get(1);
                            var put=child(child(body,initial),initial.getExpression());
                            check(func(put,tag,old?"setTag":"put",old?"void":"net.minecraft.nbt.INBT","java.lang.String",old?"net.minecraft.nbt.NBTBase":"net.minecraft.nbt.INBT"),
                                  "Non-native compound storage held");
                            check(func(source,tag,old?"getCompoundTag":"getCompound",tag.toString(),"java.lang.String"),"Non-native compound lookup held");
                            setOrGetScope(put,true,(VariableElement)local);setOrGetScope(source,false,(VariableElement)local);
                            var putKey=((LiteralTree)arg(put,0).getLeaf()).getValue();
                            var getKey=((LiteralTree)arg(source,0).getLeaf()).getValue();
                            check(putKey.equals(getKey),"Diverging nested UUID keys");
                            writer(arg(put,1));
                            sites.add("fresh same-key child:"+putKey);
                        }
                        return super.visitMethod(t,ignored);
                    }
                    void verifyHelper(TreePath method,MethodTree t,String n){
                        var h=(ExecutableElement)sym(method);
                        check(h.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                              && h.getParameters().size()==1 &&
                              h.getParameters().get(0).asType().toString().equals(n.equals(WRITE)?UUID:NEXT)
                              && h.getReturnType().toString().equals(n.equals(WRITE)?NEXT:UUID),"Generated UUID helper has wrong descriptor");
                        var ops=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMethodInvocation(MethodInvocationTree invocation,Void p){
                                var f=(ExecutableElement)sym(getCurrentPath());
                                ops.add(f.getEnclosingElement()+"#"+f+":"+f.getReturnType());
                                return super.visitMethodInvocation(invocation,p);
                            }
                            @Override public Void visitNewClass(NewClassTree c,Void p){
                                var f=(ExecutableElement)sym(getCurrentPath());
                                ops.add(f.getEnclosingElement()+"#"+f);
                                return super.visitNewClass(c,p);
                            }
                        }.scan(child(method,t.getBody()),null);
                        var want=n.equals(WRITE)?List.of(NEXT+"#CompoundNBT()",NEXT+"#putLong(java.lang.String,long):void",
                              UUID+"#getMostSignificantBits():long",NEXT+"#putLong(java.lang.String,long):void",UUID+"#getLeastSignificantBits():long")
                            :List.of(UUID+"#UUID(long,long)",NEXT+"#getLong(java.lang.String):long",NEXT+"#getLong(java.lang.String):long");
                        check(ops.equals(want),"Generated UUID helper has wrong Java/stock ABI");
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                        var p=getCurrentPath(); var e=(ExecutableElement)sym(p);
                        if(!allowed.contains(t)){
                            check(!e.getEnclosingElement().equals(tag) && !e.getEnclosingElement().equals(util) &&
                                  !(e.getEnclosingElement().equals(author) && Set.of(READ,WRITE).contains(e.getSimpleName().toString())),
                                  "Compound call outside scoped M/L format");
                            surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                        }
                        return super.visitMethodInvocation(t,ignored);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void ignored){
                        var e=(ExecutableElement)sym(getCurrentPath());
                        if(!allowed.contains(t)){
                            check(!tag.equals(e.getEnclosingElement()),"Unowned compound allocation");
                            surrounding.add("ctor:"+e.getEnclosingElement()+"#"+e);
                        }
                        return super.visitNewClass(t,ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                        var e=(ExecutableElement)sym(getCurrentPath());
                        check(!Set.of(tag,util).contains(e.getEnclosingElement()),"Unscoped NBT reference");
                        surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);
                        return super.visitMemberReference(t,ignored);
                    }
                    void typeOrLocal(Tree t){
                        var id=sym(getCurrentPath());
                        if(tag.equals(id) || id instanceof VariableElement v && v.asType().toString().equals(tag.toString()))
                            check(allowed.contains(t),"Compound nominal/alias escape held");
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void ignored){typeOrLocal(t);return super.visitIdentifier(t,ignored);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){typeOrLocal(t);return super.visitMemberSelect(t,ignored);}
                }.scan(unit,null);
                check(requiredHelpers.equals(Set.of(READ,WRITE)),"Paired legacy UUID wire paths required");
                if(old){
                    int pos=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,cls))-1;
                    check(pos>0&&raw.charAt(pos)=='}',"Missing author class boundary");
                    edits.add(new Edit(pos,pos,"","\n    "+WRITE_BODY+"\n\n    "+READ_BODY+"\n"));
                }else check(declaredHelpers.equals(requiredHelpers),"Unexpected target helper inventory");
            }
            check(!sites.isEmpty(),"No exact closed UUID M/L call graph");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }

    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing source path");return new TreePath(p,t);}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
