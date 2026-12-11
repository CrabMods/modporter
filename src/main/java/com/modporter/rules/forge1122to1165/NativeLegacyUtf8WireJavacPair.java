package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** The exact static legacy string codec, with no public ByteBuf descriptor or callback change. */
final class NativeLegacyUtf8WireJavacPair {
    static final String OLD="net.minecraftforge.fml.common.network.ByteBufUtils";
    static final String NEW="com.modporter.compat.forge1122.wire.LegacyUtf8";
    private static final String BUFFER="io.netty.buffer.ByteBuf";
    private static final String READ="readUTF8String", WRITE="writeUTF8String";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean varInts)throws Exception{
        return inspect(libs,filename,raw,legacy,varInts,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean varInts,boolean varShorts)throws Exception{
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("legacy UTF-8 call attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var netty=Objects.requireNonNull(task.getElements().getTypeElement(BUFFER));
            check(trees.getPath(owner)==null&&trees.getPath(netty)==null);
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                ExecutableElement executable(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                void replace(Tree t,String from,String to){
                    if(!legacy)return;
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&b>a&&b<=raw.length()&&raw.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());String n=p.getLeaf().toString(), ownerName=legacy?OLD:NEW;
                    if(n.equals(ownerName)){
                        check(!t.isStatic()&&owner.equals(symbol(p)));accepted.add(p.getLeaf());
                        replace(p.getLeaf(),OLD,NEW);
                    }else check(!n.startsWith(ownerName+"."));
                    if(legacy)check(!n.equals(NEW));
                    return super.visitImport(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=executable(getCurrentPath());
                    surrounding.add("declaration:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=executable(p);String n=e.getSimpleName().toString();
                    if(owner.equals(e.getEnclosingElement())){
                        boolean var=n.equals("readVarInt")||n.equals("writeVarInt");
                        boolean shortForm=n.equals("readVarShort")||n.equals("writeVarShort");
                        check((!var||varInts)&&(!shortForm||varShorts));
                        boolean read=n.equals(READ)||n.equals("readVarInt")||n.equals("readVarShort");
                        int arity=(read?1:2)+(var?1:0);
                        check(read||n.equals(WRITE)||var||shortForm);
                        check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty()&&
                            e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&e.getParameters().size()==arity&&
                            t.getArguments().size()==arity&&e.getParameters().get(0).asType().toString().equals(BUFFER)&&
                            (var ? e.getParameters().get(1).asType().getKind()==TypeKind.INT &&
                            (read ? e.getReturnType().getKind()==TypeKind.INT :
                                e.getReturnType().getKind()==TypeKind.VOID && e.getParameters().get(2).asType().getKind()==TypeKind.INT)
                            : shortForm ? (read ? e.getReturnType().getKind()==TypeKind.INT :
                                e.getReturnType().getKind()==TypeKind.VOID&&e.getParameters().get(1).asType().getKind()==TypeKind.INT)
                            : read?e.getReturnType().toString().equals("java.lang.String"):
                                e.getReturnType().getKind()==TypeKind.VOID&&e.getParameters().get(1).asType().toString().equals("java.lang.String")));
                        var s=(MemberSelectTree)t.getMethodSelect();var qualifier=child(child(p,s),s.getExpression());
                        check(owner.equals(symbol(qualifier))); // a value-qualified static invocation has user-visible evaluation
                        accepted.add(qualifier.getLeaf());accepted.add(s);
                        String spell=qualifier.getLeaf().toString();
                        if(legacy){
                            check(spell.equals(OLD)||spell.equals("ByteBufUtils"));
                            replace(qualifier.getLeaf(),spell,spell.equals(OLD)?NEW:"LegacyUtf8");
                        }else check(spell.equals(NEW)||spell.equals("LegacyUtf8"));
                        sites.add(n);
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=executable(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=executable(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("new:"+e.getEnclosingElement()+":"+e);return super.visitNewClass(t,v);
                }
                void reference(Tree t){
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(owner.equals(e)||owner.equals(e.getEnclosingElement())))check(accepted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){reference(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD,"ByteBufUtils",READ,WRITE).contains(s)&&(!varInts||!Set.of("readVarInt","writeVarInt").contains(s))&&(!varShorts||!Set.of("readVarShort","writeVarShort").contains(s)));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("not an exact directly qualified legacy UTF-8 ByteBuf codec");}
}
