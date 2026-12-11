package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Nominal owned scalar compounds, keeping copied keys, removal, cardinality and emptiness. */
final class NativeNbtCardinalityJavacPair {
    private static final String OLD="net.minecraft.nbt.NBTTagCompound",
        TARGET="net.minecraft.nbt.CompoundNBT",STRING="java.lang.String";
    private record Operation(String oldName,String targetName,String out,List<String> parms) {
        boolean matches(ExecutableElement f,TypeElement owner,boolean legacy){
            return owner.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(legacy?oldName:targetName)
                &&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)
                &&f.getReturnType().toString().equals(out.equals("self")?owner.toString():out)
                &&f.getParameters().stream().map(x->x.asType().toString()).toList().equals(parms);
        }
    }
    private static Operation op(String oldName,String newName,String result,String... args){return new Operation(oldName,newName,result,List.of(args));}
    private static final Operation COPY=op("copy","copy","self");
    private static final List<Operation> OPERATIONS=List.of(
        op("getSize","size","int"),op("hasNoTags","isEmpty","boolean"),
        op("removeTag","remove","void",STRING),
        op("setInteger","putInt","void",STRING,"int"),op("setBoolean","putBoolean","void",STRING,"boolean"),
        op("getInteger","getInt","int",STRING),op("getBoolean","getBoolean","boolean",STRING),
        op("hasKey","contains","boolean",STRING),op("hasKey","contains","boolean",STRING,"int"),COPY);
    private static final String STREAMS="net.minecraft.nbt.CompressedStreamTools";
    private static final List<Operation> INTEGRAL=List.of(
        op("setByte","putByte","void",STRING,"byte"),op("getByte","getByte","byte",STRING),
        op("setShort","putShort","void",STRING,"short"),op("getShort","getShort","short",STRING),
        op("setLong","putLong","void",STRING,"long"),op("getLong","getLong","long",STRING),
        op("getTagId","getTagId","byte",STRING));
    private static final Operation WRITE_STRING=op("setString","putString","void",STRING,STRING);
    private static final Operation READ_STRING=op("getString","getString",STRING,STRING);
    private static final String GZIP_ROOT="modporter$gzipRoot", GZIP_OUT="modporter$gzipOut", GZIP_DATA="modporter$gzipData";
    private static final String OUT="java.io.OutputStream", DATA="java.io.DataOutputStream";
    private static final String BUFFERED="java.io.BufferedOutputStream", ZIP="java.util.zip.GZIPOutputStream";
    private static String legacyGzipBlock(String root,String output){
        return "{ final "+TARGET+" "+GZIP_ROOT+" = "+root+"; final "+OUT+" "+GZIP_OUT+" = "+output
            +"; final "+DATA+" "+GZIP_DATA+" = new "+DATA+"(new "+BUFFERED+"(new "+ZIP+"("+GZIP_OUT+"))); "
            +"try { "+STREAMS+".write("+GZIP_ROOT+", "+GZIP_DATA+"); } finally { "+GZIP_DATA+".close(); } }";
    }
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        return inspect(libs,filename,raw,legacy,true,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean cardinality,boolean integral)throws Exception {
        return inspect(libs,filename,raw,legacy,cardinality,integral,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean cardinality,
                         boolean integral,boolean textual)throws Exception {
        return inspect(libs,filename,raw,legacy,cardinality,integral,textual,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean cardinality,
                         boolean integral,boolean textual,boolean gzip)throws Exception {
        check(cardinality||integral||textual||gzip);
        if(gzip&&legacy)check(!raw.contains(GZIP_ROOT)&&!raw.contains(GZIP_OUT)&&!raw.contains(GZIP_DATA));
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
                throw new IllegalArgumentException("Native NBT cardinality attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var nbt=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:TARGET));
            check(trees.getPath(nbt)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree c&&c.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);var author=trees.getElement(TreePath.getPath(unit,top));
                var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var receivers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var fresh=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var copies=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var owners=new HashMap<Element,Element>();var used=new HashSet<Element>();int[] metrics={0,0,0,0};
                class Scope extends TreePathScanner<Void,Void>{
                    Element symbol(TreePath p){return trees.getElement(p);}
                    boolean exact(TypeMirror t){return t instanceof DeclaredType a&&nbt.equals(a.asElement());}
                    ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    void edit(int a,int b,String text){
                        check(a>=0&&b>=a&&b<=raw.length());String from=raw.substring(a,b);
                        check(!from.contains("/*")&&!from.contains("//"));edits.add(new Edit(a,b,from,text));
                    }
                    void type(TreePath p){
                        Tree t=p.getLeaf();check(nbt.equals(symbol(p))&&types.add(t));
                        if(legacy){check(Set.of(OLD,"NBTTagCompound").contains(span(t)));edit(start(t),end(t),TARGET);}
                    }
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return symbol(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    void owned(TreePath p){
                        while(p.getLeaf() instanceof ParenthesizedTree t)p=child(p,t.getExpression());
                        var t=p.getLeaf();var e=symbol(p);var m=method(p);
                        check(e!=null&&m!=null&&owners.containsKey(e)&&author.equals(m.getEnclosingElement()));
                        if(e.getKind()==ElementKind.FIELD){
                            check(owners.get(e).equals(author)&&(t instanceof IdentifierTree||t instanceof MemberSelectTree s
                                &&s.getExpression() instanceof IdentifierTree x&&x.getName().contentEquals("this")));
                        }else check(t instanceof IdentifierTree&&owners.get(e).equals(m));
                        receivers.add(t);used.add(e);sites.add("owned:"+e.getSimpleName()+":"+e.getKind());
                    }
                    void create(TreePath p){
                        check(p.getLeaf() instanceof NewClassTree);
                        var n=(NewClassTree)p.getLeaf();var f=exec(p);
                        check(nbt.equals(f.getEnclosingElement())&&f.getModifiers().contains(Modifier.PUBLIC)
                            &&f.getParameters().isEmpty()&&n.getArguments().isEmpty()&&n.getTypeArguments().isEmpty()
                            &&n.getEnclosingExpression()==null&&n.getClassBody()==null&&fresh.add(n));
                        type(child(p,n.getIdentifier()));sites.add("new");
                    }
                    Operation operation(ExecutableElement f){
                        if(!nbt.equals(f.getEnclosingElement()))return null;
                        var operations=integral?java.util.stream.Stream.concat(OPERATIONS.stream(),INTEGRAL.stream()):OPERATIONS.stream();
                        if(textual)operations=java.util.stream.Stream.concat(operations,java.util.stream.Stream.of(WRITE_STRING,READ_STRING));
                        return operations.filter(v->v.matches(f,nbt,legacy)).findFirst().orElseThrow(
                            ()->new IllegalArgumentException("Open or unsupported compound operation: "+f.getSimpleName()));
                    }
                    @Override public Void visitImport(ImportTree n,Void v){
                        var p=child(getCurrentPath(),n.getQualifiedIdentifier());
                        if(nbt.equals(symbol(p))){check(!n.isStatic());type(p);return null;}
                        check(!n.getQualifiedIdentifier().toString().contains(nbt.toString()));
                        return super.visitImport(n,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e!=null&&exact(e.asType())){
                            var m=method(p);
                            boolean field=e.getKind()==ElementKind.FIELD;
                            if(field){
                                var serializable=Objects.requireNonNull(task.getElements().getTypeElement("java.io.Serializable"));
                                check(!task.getTypes().isSubtype(author.asType(),serializable.asType()));
                                check(author.equals(e.getEnclosingElement())&&e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.FINAL))
                                    &&!e.getModifiers().contains(Modifier.STATIC));
                            }else check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null&&author.equals(m.getEnclosingElement())
                                &&p.getParentPath().getLeaf() instanceof BlockTree);
                            check(t.getInitializer()!=null&&t.getModifiers().getAnnotations().isEmpty());type(child(p,t.getType()));
                            var init=child(p,t.getInitializer());
                            if(t.getInitializer() instanceof NewClassTree)create(init);
                            else{
                                check(!field&&t.getInitializer() instanceof MethodInvocationTree&&operation(exec(init))==COPY);
                                copies.add(t.getInitializer());
                            }
                            owners.put(e,field?author:m);sites.add("declaration:"+e.getKind()+":"+e.getSimpleName());
                        }
                        return super.visitVariable(t,v);
                    }
                    void notReflection(ExecutableElement e){
                        var d=e.getEnclosingElement().toString();
                        if((integral||textual)&&d.startsWith("net.minecraft.util.math."))
                            check(!Set.of("toLong","fromLong","pack","unpackX","unpackY","unpackZ").contains(e.getSimpleName().toString()));
                        check(!d.equals("java.lang.Class")&&!d.startsWith("java.lang.reflect.")&&!d.startsWith("java.lang.invoke.")
                            &&(!d.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    boolean provenNonNullString(TreePath p) {
                        while(p.getLeaf() instanceof ParenthesizedTree n)p=child(p,n.getExpression());
                        if(!trees.getTypeMirror(p).toString().equals(STRING))return false;
                        var t=p.getLeaf();
                        if(t instanceof LiteralTree lit)return lit.getValue() instanceof String;
                        if(t.getKind()==Tree.Kind.PLUS)return true; // Typed Java string concatenation never produces null.
                        var e=symbol(p);
                        if(e instanceof VariableElement v&&v.getConstantValue() instanceof String)return true;
                        if(t instanceof MethodInvocationTree&&e instanceof ExecutableElement f){
                            var params=f.getParameters().stream().map(a->a.asType().toString()).toList();
                            return f.getEnclosingElement().toString().equals("java.util.Objects")&&f.getSimpleName().contentEquals("requireNonNull")
                                &&f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC))
                                &&(params.equals(List.of("T"))||params.equals(List.of("T",STRING)));
                        }
                        return false;
                    }
                    void valueOnlyString(TreePath value) {
                        var t=value.getLeaf();var p=value.getParentPath();
                        while(p.getLeaf() instanceof ParenthesizedTree){t=p.getLeaf();p=p.getParentPath();}
                        check(p.getLeaf() instanceof MemberSelectTree select&&select.getExpression()==t
                            &&p.getParentPath().getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==select);
                        var f=exec(p.getParentPath());
                        check(f.getEnclosingElement().toString().equals(STRING)&&!f.getModifiers().contains(Modifier.STATIC)
                            &&f.getModifiers().contains(Modifier.PUBLIC));
                        var params=f.getParameters().stream().map(a->a.asType().toString()).toList();
                        switch(f.getSimpleName().toString()){
                            case "length","hashCode" -> check(params.isEmpty()&&f.getReturnType().getKind()==TypeKind.INT);
                            case "isEmpty" -> check(params.isEmpty()&&f.getReturnType().getKind()==TypeKind.BOOLEAN);
                            case "charAt" -> check(params.equals(List.of("int"))&&f.getReturnType().getKind()==TypeKind.CHAR);
                            case "equals" -> check(params.equals(List.of("java.lang.Object"))&&f.getReturnType().getKind()==TypeKind.BOOLEAN);
                            case "equalsIgnoreCase" -> check(params.equals(List.of(STRING))&&f.getReturnType().getKind()==TypeKind.BOOLEAN);
                            default -> throw new IllegalArgumentException("NBT String consumer can expose reference identity or open behavior");
                        }
                    }
                    boolean streamMethod(ExecutableElement f,String name,String sink) {
                        return f.getEnclosingElement().toString().equals(STREAMS)&&f.getSimpleName().contentEquals(name)
                            &&f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC))
                            &&f.getReturnType().getKind()==TypeKind.VOID&&f.getParameters().size()==2
                            &&exact(f.getParameters().get(0).asType())&&f.getParameters().get(1).asType().toString().equals(sink);
                    }
                    void qualifiedStreamCall(TreePath p,MethodInvocationTree t,ExecutableElement f) {
                        check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty()&&t.getArguments().size()==2);
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        check(f.getEnclosingElement().equals(symbol(child(child(p,sel),sel.getExpression())))
                            &&Set.of(STREAMS,"CompressedStreamTools").contains(span(sel.getExpression())));
                    }
                    TreePath wrap(TreePath p,String owner,String expected) {
                        check(p.getLeaf() instanceof NewClassTree);
                        var n=(NewClassTree)p.getLeaf();var f=exec(p);
                        check(n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty()
                            &&n.getArguments().size()==1&&f.getKind()==ElementKind.CONSTRUCTOR
                            &&f.getEnclosingElement().toString().equals(owner)&&f.getParameters().size()==1
                            &&f.getParameters().get(0).asType().toString().equals(expected));
                        return child(p,n.getArguments().get(0));
                    }
                    @Override public Void visitBlock(BlockTree t,Void v) {
                        if(legacy||!gzip||t.getStatements().isEmpty()||!(t.getStatements().get(0) instanceof VariableTree head)
                            ||!head.getName().contentEquals(GZIP_ROOT))return super.visitBlock(t,v);
                        var p=getCurrentPath();var a=t.getStatements();
                        check(a.size()==4&&a.get(1) instanceof VariableTree&&a.get(2) instanceof VariableTree&&a.get(3) instanceof TryTree);
                        var output=(VariableTree)a.get(1);var data=(VariableTree)a.get(2);var control=(TryTree)a.get(3);
                        var h=child(p,head);var o=child(p,output);var d=child(p,data);var tr=child(p,control);
                        check(exact(symbol(h).asType())&&symbol(o).asType().toString().equals(OUT)&&symbol(d).asType().toString().equals(DATA));
                        var original=child(h,head.getInitializer());
                        var sink=child(o,output.getInitializer());
                        check(span(t).equals(legacyGzipBlock(span(original.getLeaf()),span(sink.getLeaf()))));
                        var target=wrap(wrap(wrap(child(d,data.getInitializer()),DATA,OUT),BUFFERED,OUT),ZIP,OUT);
                        check(symbol(target).equals(symbol(o)));
                        check(control.getResources().isEmpty()&&control.getCatches().isEmpty()&&control.getFinallyBlock()!=null);
                        var body=control.getBlock();var fin=control.getFinallyBlock();
                        check(body.getStatements().size()==1&&fin.getStatements().size()==1
                            &&body.getStatements().get(0) instanceof ExpressionStatementTree
                            &&fin.getStatements().get(0) instanceof ExpressionStatementTree);
                        var st=(ExpressionStatementTree)body.getStatements().get(0);
                        var endst=(ExpressionStatementTree)fin.getStatements().get(0);
                        var call=child(child(child(tr,body),st),st.getExpression());
                        var closing=child(child(child(tr,fin),endst),endst.getExpression());
                        check(call.getLeaf() instanceof MethodInvocationTree&&closing.getLeaf() instanceof MethodInvocationTree);
                        var write=(MethodInvocationTree)call.getLeaf();var close=(MethodInvocationTree)closing.getLeaf();
                        var wf=exec(call);var cf=exec(closing);
                        check(streamMethod(wf,"write","java.io.DataOutput"));
                        qualifiedStreamCall(call,write,wf);
                        check(symbol(child(call,write.getArguments().get(0))).equals(symbol(h))
                            &&symbol(child(call,write.getArguments().get(1))).equals(symbol(d)));
                        check(close.getArguments().isEmpty()&&close.getMethodSelect() instanceof MemberSelectTree
                            &&cf.getSimpleName().contentEquals("close")&&cf.getReturnType().getKind()==TypeKind.VOID
                            &&!cf.getModifiers().contains(Modifier.STATIC)
                            &&Set.of(DATA,"java.io.FilterOutputStream").contains(cf.getEnclosingElement().toString()));
                        var sel=(MemberSelectTree)close.getMethodSelect();
                        check(symbol(child(child(closing,sel),sel.getExpression())).equals(symbol(d)));
                        owned(original);
                        sites.add("terminal legacy gzip write:"+span(sink.getLeaf()));
                        metrics[3]++;
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMethodInvocation(MethodInvocationTree n,Void w){
                                var e=exec(getCurrentPath());notReflection(e);
                                surrounding.add("invoke:"+signature(e)+":"+trees.getTypeMirror(getCurrentPath()).toString().replaceAll("capture#[0-9]+ of ","capture of "));
                                return super.visitMethodInvocation(n,w);
                            }
                            @Override public Void visitNewClass(NewClassTree n,Void w){
                                var e=exec(getCurrentPath());check(!nbt.equals(e.getEnclosingElement()));
                                surrounding.add("new:"+signature(e));return super.visitNewClass(n,w);
                            }
                            @Override public Void visitMemberReference(MemberReferenceTree n,Void w){
                                var e=exec(getCurrentPath());notReflection(e);check(!nbt.equals(e.getEnclosingElement()));
                                surrounding.add("ref:"+signature(e));return super.visitMemberReference(n,w);
                            }
                            @Override public Void scan(Tree n,Void w){
                                if(n instanceof IdentifierTree||n instanceof MemberSelectTree){
                                    var e=symbol(child(getCurrentPath(),n));check(e==null||!exact(e.asType()));
                                }
                                return super.scan(n,w);
                            }
                        }.scan(sink,null);
                        return null;
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var f=exec(p);var op=operation(f);
                        if(op!=null){
                            check(t.getArguments().size()==op.parms.size()&&t.getTypeArguments().isEmpty()
                                &&t.getMethodSelect() instanceof MemberSelectTree&&(op!=COPY||copies.contains(t)));
                            var s=(MemberSelectTree)t.getMethodSelect();
                            owned(child(child(p,s),s.getExpression()));sites.add(op.oldName+":"+t.getArguments());
                            if(op.oldName.equals("getSize")||op.oldName.equals("hasNoTags"))metrics[0]++;
                            if(INTEGRAL.contains(op)&&!op.oldName.equals("getTagId"))metrics[1]++;
                            if(op==WRITE_STRING){check(provenNonNullString(child(p,t.getArguments().get(1))));metrics[2]++;}
                            if(op==READ_STRING){valueOnlyString(p);metrics[2]++;}
                            if(legacy&&!op.oldName.equals(op.targetName)){
                                int end=end(s),begin=end-op.oldName.length();
                                check(begin>=start(s)&&raw.substring(begin,end).equals(op.oldName));
                                edit(begin,end,op.targetName);
                            }
                        }else if(legacy&&gzip&&streamMethod(f,"writeCompressed",OUT)) {
                            qualifiedStreamCall(p,t,f);
                            check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t);
                            var st=p.getParentPath().getLeaf();
                            var rootArg=t.getArguments().get(0); var sink=t.getArguments().get(1);
                            owned(child(p,rootArg));
                            sites.add("terminal legacy gzip write:"+span(sink));
                            metrics[3]++;
                            edit(start(st),end(st),legacyGzipBlock(span(rootArg),span(sink)));
                        }else if((integral||textual||gzip)&&f.getEnclosingElement().toString().equals(STREAMS)
                                 &&f.getSimpleName().contentEquals("write")) {
                            check(f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC))
                                &&f.getReturnType().getKind()==TypeKind.VOID&&f.getParameters().size()==2
                                &&exact(f.getParameters().get(0).asType())
                                &&f.getParameters().get(1).asType().toString().equals("java.io.DataOutput")
                                &&t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty());
                            var s=(MemberSelectTree)t.getMethodSelect();
                            check(f.getEnclosingElement().equals(symbol(child(child(p,s),s.getExpression())))
                                &&Set.of(STREAMS,"CompressedStreamTools").contains(span(s.getExpression())));
                            owned(child(p,t.getArguments().get(0)));
                            sites.add("terminal raw scalar NBT write:"+span(t.getArguments().get(1)));
                        }else {
                            notReflection(f);
                            surrounding.add("invoke:"+signature(f)+":"+trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+ of ","capture of "));
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree n,Void v){
                        var f=exec(getCurrentPath());
                        if(nbt.equals(f.getEnclosingElement()))check(fresh.contains(n));
                        else surrounding.add("new:"+signature(f));
                        return super.visitNewClass(n,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree n,Void v){
                        var f=exec(getCurrentPath());notReflection(f);check(!nbt.equals(f.getEnclosingElement()));
                        surrounding.add("ref:"+signature(f));return super.visitMemberReference(n,v);
                    }
                    @Override public Void visitMethod(MethodTree n,Void v){
                        var e=exec(getCurrentPath());surrounding.add("method:"+signature(e));return super.visitMethod(n,v);
                    }
                    @Override public Void scan(Tree n,Void v){
                        if(n instanceof IdentifierTree||n instanceof MemberSelectTree){
                            var p=child(getCurrentPath(),n);var e=symbol(p);
                            if(nbt.equals(e))check(types.contains(n));
                            else if(e!=null&&exact(e.asType()))check(receivers.contains(n));
                        }
                        return super.scan(n,v);
                    }
                }
                // Forward references to private fields are held instead of moving declarations.
                new Scope().scan(unit,null);
                check((!cardinality||metrics[0]>0)&&(!integral||metrics[1]>0)&&(!textual||metrics[2]>0)&&(!gzip||metrics[3]>0)&&used.equals(owners.keySet()));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean b){if(!b)throw new IllegalArgumentException("Expected a fresh scalar compound with closed cardinality, integral, content-only text or gzip storage; borrowed, nullable and escaping values are held");}
}
