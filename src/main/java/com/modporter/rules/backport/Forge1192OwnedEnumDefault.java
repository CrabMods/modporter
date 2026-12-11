package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.tools.*;

/** Narrow owned enum-codec fallback without a helper runtime. */
public final class Forge1192OwnedEnumDefault {
    private static final String STRINGABLE="net.minecraft.util.StringRepresentable";
    private static final String CODEC=STRINGABLE+"$EnumCodec";
    private static final String OBJECTS="java.util.Objects";
    private static final String REPLACEMENT=OBJECTS+".requireNonNullElse(";
    public record Draft(String output,List<Probe> original,List<Probe> target,int line) {}
    private record Position(String file,int from,int to,String text) {}
    private record Edit(int from,int to,Position receiver,Position key,Position fallback,Position nativeFactory) {}
    private static final class Input extends SimpleJavaFileObject {
        final String file,text;
        Input(String file,byte[] data){super(URI.create("mem:///"+file),Kind.SOURCE);this.file=file;this.text=new String(data,StandardCharsets.UTF_8);}
        @Override public CharSequence getCharContent(boolean hidden){return text;}
    }
    private Forge1192OwnedEnumDefault(){}
    private static void demand(boolean ok,String problem){if(!ok)throw new IllegalArgumentException(problem);}
    private static String hash(String data)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));}
    public static Draft draft(Map<String,byte[]> files,String change,List<Artifact> cp)throws Exception {
        var input=new TreeMap<String,Input>();
        files.forEach((p,b)->{if(p.startsWith("src/main/java/")&&p.endsWith(".java"))input.put(p,new Input(p,b));});
        demand(input.containsKey(change),"Missing owned enum source target");
        return parse(input,cp,(s)->{
            var edits=new ArrayList<Edit>();
            s.each(change,new TreePathScanner<Void,Void>(){
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
                    if(!(call.getMethodSelect() instanceof MemberSelectTree select)||!select.getIdentifier().contentEquals("byName")||call.getArguments().size()!=2)
                        return super.visitMethodInvocation(call,v);
                    var path=getCurrentPath();var method=s.symbol(path,select);
                    if(!(method instanceof ExecutableElement exec)||!s.owner(exec).equals(CODEC))
                        return super.visitMethodInvocation(call,v);
                    demand(call.getTypeArguments().isEmpty()&&select.getExpression() instanceof MemberSelectTree&&
                        call.getArguments().get(1) instanceof MemberSelectTree,"Enum fallback requires literal same-owner static enum roles");
                    var receiver=(MemberSelectTree)select.getExpression();
                    var fallback=(MemberSelectTree)call.getArguments().get(1);
                    var rp=new TreePath(new TreePath(path,select),receiver);
                    var fp=new TreePath(path,fallback);
                    var r=s.trees.getElement(rp);var f=s.trees.getElement(fp);
                    demand(r instanceof VariableElement && f instanceof VariableElement&&f.getKind()==ElementKind.ENUM_CONSTANT
                        &&r.getEnclosingElement().equals(f.getEnclosingElement()) &&r.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
                        &&s.symbol(rp,receiver.getExpression()).equals(r.getEnclosingElement())&&s.symbol(fp,fallback.getExpression()).equals(f.getEnclosingElement()),
                        "Enum fallback requires a typed qualifier and the codec's own initialized enum constant");
                    TypeElement e=(TypeElement)r.getEnclosingElement();
                    demand(r.asType() instanceof DeclaredType t&&s.type(t.asElement()).equals(CODEC)&&
                        t.getTypeArguments().size()==1&&s.task.getTypes().isSameType(t.getTypeArguments().get(0),e.asType()),
                        "Enum codec bound does not match its authored enum");
                    Position declaredFactory=s.checkClosedEnum(e,r);
                    Position a=s.position(path,call), down=s.position(path,receiver), key=s.position(path,call.getArguments().get(0)), end=s.position(path,fallback);
                    demand(!a.text.contains("\\")&&!a.text.contains("/*")&&!a.text.contains("//")&&
                        a.text.equals(down.text+".byName("+key.text+", "+end.text+")"),
                        "Noncanonical or commented enum fallback expression");
                    edits.add(new Edit(a.from,a.to,down,key,end,declaredFactory));
                    return super.visitMethodInvocation(call,v);
                }
            });
            demand(edits.size()>0&&edits.size()<=16,"Expected bounded reviewed native enum fallback");edits.sort(Comparator.comparingInt(Edit::from));
            String text=input.get(change).text,oldSha=hash(text);StringBuilder out=new StringBuilder();int cursor=0;
            var original=new LinkedHashSet<Probe>();
            record Layout(int begin,String select){}
            var layouts=new ArrayList<Layout>();
            for(var x:edits){
                demand(x.from>=cursor,"Overlapping enum fallbacks");
                out.append(text,cursor,x.from).append(REPLACEMENT);
                String select=x.receiver.text+".byName";
                layouts.add(new Layout(out.length(),select));
                out.append(select).append("(").append(x.key.text).append("), ").append(x.fallback.text).append(")");
                cursor=x.to;
                original.add(new Probe(change,oldSha,x.from,x.from+select.length(),select,CODEC,"byName",true,false,List.of("java.lang.String","java.lang.Enum")));
                var p=x.nativeFactory;
                original.add(Probe.qualifiedStatic(p.file,hash(input.get(p.file).text),p.from,p.text,STRINGABLE,"fromEnum",List.of("java.util.function.Supplier")));
            }
            String next=out.append(text,cursor,text.length()).toString(),newHash=hash(next);
            var target=new ArrayList<Probe>();
            for(var x:layouts)target.add(new Probe(change,newHash,x.begin,x.begin+x.select.length(),x.select,CODEC,"byName",true,false,List.of("java.lang.String")));
            for(var p:original)if(p.ownerBinaryName().equals(STRINGABLE)){
                demand(!p.relativeSource().equals(change),"Codec declaration must be in a separate unchanged source");
                target.add(p);
            }
            int line=1+(int)text.substring(0,edits.get(0).from).chars().filter(c->c=='\n').count();
            return new Draft(next,List.copyOf(original),List.copyOf(target),line);
        });
    }
    public static void verifyJdk(Map<String,byte[]> files,String name,List<Artifact> cp,int count)throws Exception{
        var in=new TreeMap<String,Input>();
        files.forEach((p,b)->{if(p.startsWith("src/main/java/")&&p.endsWith(".java"))in.put(p,new Input(p,b));});
        parse(in,cp,s->{
            int[] n={0};
            s.each(name,new TreePathScanner<Void,Void>(){
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
                    if(call.getMethodSelect().toString().equals(OBJECTS+".requireNonNullElse")){
                        Element e=s.symbol(getCurrentPath(),call.getMethodSelect());
                        demand(e instanceof ExecutableElement&&e.getModifiers().contains(Modifier.STATIC)&&s.owner(e).equals(OBJECTS)&&
                            s.task.getElements().getModuleOf(e).getQualifiedName().contentEquals("java.base")&&s.trees.getPath(e)==null&&
                            s.symbol(new TreePath(getCurrentPath(),call.getMethodSelect()),((MemberSelectTree)call.getMethodSelect()).getExpression())
                                .equals(e.getEnclosingElement()),"Unproved java.base enum fallback operation");
                        n[0]++;
                    }
                    return super.visitMethodInvocation(call,v);
                }
            });
            demand(n[0]==count,"Expected exact new java.base enum fallbacks");return null;
        });
    }
    @FunctionalInterface interface Work<T>{T run(Semantic s)throws Exception;}
    private static <T>T parse(Map<String,Input> in,List<Artifact> cp,Work<T> w)throws Exception{
        var c=ToolProvider.getSystemJavaCompiler();demand(c!=null,"A full JDK is required");
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var mgr=c.getStandardFileManager(diagnostics,null,StandardCharsets.UTF_8)){
            mgr.setLocationFromPaths(StandardLocation.CLASS_PATH,cp.stream().map(Artifact::path).toList());
            var task=(JavacTask)c.getTask(null,mgr,diagnostics,List.of("-proc:none","--release","17"),null,in.values());
            var units=new ArrayList<CompilationUnitTree>();task.parse().forEach(units::add);task.analyze();
            demand(diagnostics.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Incomplete scoped enum Java compilation");
            return w.run(new Semantic(task,units,in));
        }
    }
    private static final class Semantic{
        final JavacTask task;final Trees trees;final List<CompilationUnitTree> units;final Map<String,Input> in;
        Semantic(JavacTask task,List<CompilationUnitTree> units,Map<String,Input> in){this.task=task;this.trees=Trees.instance(task);this.units=units;this.in=in;}
        Element symbol(TreePath p,Tree t){return trees.getElement(new TreePath(p,t));}
        String type(Element e){return e instanceof TypeElement t?task.getElements().getBinaryName(t).toString():"";}
        String owner(Element e){return e==null?"":type(e.getEnclosingElement());}
        void each(String file,TreePathScanner<Void,Void> x){
            units.stream().filter(u->u.getSourceFile().toUri().getPath().equals("/"+file)).forEach(u->x.scan(u,null));
        }
        Position position(TreePath root,Tree tree){
            var u=root.getCompilationUnit();var s=trees.getSourcePositions();String f=u.getSourceFile().toUri().getPath().substring(1);
            int from=Math.toIntExact(s.getStartPosition(u,tree)),to=Math.toIntExact(s.getEndPosition(u,tree));
            demand(in.containsKey(f)&&from>=0&&to>from,"Unproved authored enum compiler span");
            return new Position(f,from,to,in.get(f).text.substring(from,to));
        }
        Position checkClosedEnum(TypeElement e,Element codec){
            var epath=trees.getPath(e);var cpath=trees.getPath(codec);
            demand(e.getKind()==ElementKind.ENUM&&epath!=null&&cpath!=null&&e.getEnclosingElement().getKind()==ElementKind.PACKAGE,
                "Expected a top-level authored enum declaration");
            var decl=(ClassTree)epath.getLeaf();var compiled=(VariableTree)cpath.getLeaf();
            var init=compiled.getInitializer();
            demand(init instanceof MethodInvocationTree && ((MethodInvocationTree)init).getArguments().size()==1,"Expected canonical enum codec construction");
            var method=(MethodInvocationTree)init;var ip=new TreePath(cpath,init);
            var ctor=symbol(ip,method.getMethodSelect());
            demand(owner(ctor).equals(STRINGABLE)&&ctor.getSimpleName().contentEquals("fromEnum")&&
                method.getArguments().get(0) instanceof MemberReferenceTree,"Expected native fromEnum(Enum::values)");
            var member=(MemberReferenceTree)method.getArguments().get(0);var mp=new TreePath(ip,member);
            var ref=trees.getElement(mp);
            demand(ref instanceof ExecutableElement&&ref.getSimpleName().contentEquals("values")&&ref.getEnclosingElement().equals(e)&&
                symbol(mp,member.getQualifierExpression()).equals(e),"Unexpected authored enum values supplier");
            var constants=new ArrayList<VariableTree>();var stringFields=new ArrayList<VariableTree>();var ctors=new ArrayList<MethodTree>();var methods=new ArrayList<MethodTree>();
            for(Tree t:decl.getMembers()){
                if(t instanceof VariableTree v){
                    var element=symbol(epath,v);
                    if(element.equals(codec))continue;
                    if(element.getKind()==ElementKind.ENUM_CONSTANT){constants.add(v);continue;}
                    if(element.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.FINAL))&&element.asType().toString().equals("java.lang.String")&&v.getInitializer()==null){
                        stringFields.add(v);continue;
                    }
                }
                if(t instanceof MethodTree m){
                    if(m.getName().contentEquals("<init>"))ctors.add(m);else methods.add(m);
                    continue;
                }
                throw new IllegalArgumentException("Open authored enum behavior");
            }
            demand(constants.size()>0&&constants.size()<=128&&stringFields.size()==1&&ctors.size()==1&&methods.size()==1,
                "Open authored enum declaration");
            for(var v:constants){
                demand(v.getInitializer() instanceof NewClassTree n&&n.getClassBody()==null&&n.getArguments().size()==1&&
                    n.getArguments().get(0) instanceof LiteralTree l&&l.getValue() instanceof String,"Nonliteral or overridden enum serialized name");
            }
            String field=stringFields.get(0).getName().toString();
            var constructor=ctors.get(0);var getter=methods.get(0);
            demand(constructor.getParameters().size()==1&&constructor.getBody()!=null&&getter.getBody()!=null&&
                getter.getName().contentEquals("getSerializedName")&&getter.getParameters().isEmpty(),"Unproved enum serialized name flow");
            String argument=constructor.getParameters().get(0).getName().toString();
            // javac may add implicit super() after parse. Compare real constructor bytes, not the synthesized AST.
            String ctext=position(epath,constructor.getBody()).text.replaceAll("\\s+","");
            String gtext=position(epath,getter.getBody()).text.replaceAll("\\s+","");
            demand(ctext.equals("{this."+field+"="+argument+";}")&&gtext.equals("{returnthis."+field+";}"),
                "Unproved exact authored enum literal field flow");
            return position(ip,method.getMethodSelect());
        }
    }
}
