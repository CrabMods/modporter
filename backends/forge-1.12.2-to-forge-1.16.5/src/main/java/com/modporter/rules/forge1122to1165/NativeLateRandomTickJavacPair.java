package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Rebind the real random-tick getter, and never hoist an old mutable update into Properties. */
final class NativeLateRandomTickJavacPair {
    static final String BLOCK = "net.minecraft.block.Block", STATE = "net.minecraft.block.BlockState";
    static final String MATERIAL = "net.minecraft.block.material.Material";
    static final String PROPERTIES = "net.minecraft.block.AbstractBlock.Properties";
    static final String FLAG = "modporter$lateRandomTick";
    static final String OVERRIDE = "@Override public boolean ticksRandomly(net.minecraft.block.BlockState state) { return this."
        + FLAG + "; }";
    private static final String SOUND = "net.minecraft.block.SoundType";
    private static final String SOUND_VALUE = "modporter$lateSoundValue", SOUND_ASSIGNED = "modporter$lateSoundAssigned";
    private static final String SOUND_SET = "modporter$setLateSound", SOUND_GET = "modporter$getLateSound";
    private static final String SOUND_SET_BODY = "private void "+SOUND_SET+"("+SOUND+" value) { this."+SOUND_VALUE+
        " = value; this."+SOUND_ASSIGNED+" = true; }";
    private static final String SOUND_GET_BODY = "private "+SOUND+" "+SOUND_GET+"() { return this."+SOUND_ASSIGNED+
        " ? this."+SOUND_VALUE+" : super.getSoundType(null); }";
    private static final String SOUND_OVERRIDE = "@Override public "+SOUND+" getSoundType("+STATE+
        " state) { return this."+SOUND_GET+"(); }";
    private static final String FRICTION_VALUE="modporter$lateFrictionValue";
    private static final String FRICTION_ASSIGNED="modporter$lateFrictionAssigned";
    private static final String FRICTION_SET="modporter$setLateFriction";
    private static final String FRICTION_SET_BODY="private void "+FRICTION_SET+"(float value) { this."+FRICTION_VALUE+
        " = value; this."+FRICTION_ASSIGNED+" = true; }";
    private static final String FRICTION_OVERRIDE="@Override public float getSlipperiness() { return this."+FRICTION_ASSIGNED+
        " ? this."+FRICTION_VALUE+" : super.getSlipperiness(); }";
    record Edit(int start, int end, String before, String after) {}
    record Proof(List<Edit> edits, List<String> normal, List<String> sites) {}
    static Proof inspect(Path jar, String filename, String src, boolean legacy) throws Exception {
        return inspect(jar, filename, src, legacy, true, false);
    }
    static Proof inspect(Path jar, String filename, String src, boolean legacy, boolean tick, boolean sound) throws Exception {
        return inspect(jar, filename, src, legacy, tick, sound, false);
    }
    static Proof inspect(Path jar, String filename, String src, boolean legacy, boolean tick, boolean sound,
                         boolean friction) throws Exception {
        requires(tick||sound||friction, "No late block update selected");
        var diag = new DiagnosticCollector<JavaFileObject>();
        var javac = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try (var files = javac.getStandardFileManager(diag, Locale.ROOT, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of(jar));
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var input = new SimpleJavaFileObject(new URI("string", null, "/" + filename, null), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return src; }
            };
            var task = (JavacTask) javac.getTask(null, files, diag,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, List.of(input));
            var units = task.parse();
            task.analyze();
            for (var d : diag.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native random-tick javac: " + d.getMessage(Locale.ROOT));
            var trees = Trees.instance(task);
            var symbols = task.getElements();
            var block = Objects.requireNonNull(symbols.getTypeElement(BLOCK));
            requires(trees.getPath(block) == null, "Author Block owner is not a native input");
            var normal = new ArrayList<String>();
            var edits = new ArrayList<Edit>();
            var sites = new ArrayList<String>();
            for (var unit : units) {
                requires(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                    "Exactly one directly supported block owner in file");
                var top = (ClassTree) unit.getTypeDecls().get(0);
                var author = (TypeElement) trees.getElement(TreePath.getPath(unit, top));
                requires(top.getKind() == Tree.Kind.CLASS && author.getModifiers().contains(Modifier.FINAL)
                    && author.getSuperclass() instanceof DeclaredType d && d.asElement().equals(block),
                    "Random tick needs a final exact direct stock Block owner; open or delegated hierarchy held");
                requires(!task.getTypes().isSubtype(author.asType(), symbols.getTypeElement("java.io.Serializable").asType()),
                    "Serializable author owner cannot have a new compatibility field");
                if(friction)requires(!author.getModifiers().contains(Modifier.PUBLIC),
                    "Legacy public friction field needs a package-private exact owner and closed source scope");
                var known = Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var counts = new int[15]; // superclass, tick, sound, friction site/fields/helper/override
                class Scope extends TreePathScanner<Void,Void> {
                    int at(Tree t) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t)); }
                    int end(Tree t) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t)); }
                    String text(Tree t) { return src.substring(at(t),end(t)); }
                    Element elt(TreePath p) {return trees.getElement(p);}
                    TreePath path(Tree t) {return TreePath.getPath(unit,t);}
                    void edit(int start,int end,String after) {
                        var original=src.substring(start,end);
                        requires(!original.contains("/*")&&!original.contains("//"),"Would erase author comment");
                        edits.add(new Edit(start,end,original,after));
                    }
                    private String sig(ExecutableElement f) {
                        return f.getEnclosingElement()+"."+f.getSimpleName()+f.getParameters().stream()
                            .map(x->x.asType().toString()).toList()+":"+f.getReturnType();
                    }
                    private boolean exact(ExecutableElement call, String owner, String n,String result,String ... parms) {
                        return call.getEnclosingElement().toString().equals(owner)&&call.getSimpleName().contentEquals(n)
                            &&call.getReturnType().toString().equals(result)
                            &&call.getParameters().stream().map(x->x.asType().toString()).toList().equals(List.of(parms));
                    }
                    void admittedSound(ExpressionTree argument) {
                        while(argument instanceof ParenthesizedTree nested)argument=nested.getExpression();
                        if(argument.getKind()==Tree.Kind.NULL_LITERAL)return;
                        var e=elt(path(argument));
                        requires(e!=null&&e.getKind()==ElementKind.FIELD&&e.getEnclosingElement().toString().equals(SOUND)
                            &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL,Modifier.STATIC))
                            &&Set.of("STONE","GROUND","GLASS").contains(e.getSimpleName().toString()),
                            "Only verified stock sound constants or an explicit null are admitted");
                    }
                    private boolean ownerMethod(TreePath p) {
                        for(var v=p;v!=null;v=v.getParentPath()){
                            if(v.getLeaf() instanceof MethodTree) return elt(v) instanceof ExecutableElement e
                                &&author.equals(e.getEnclosingElement())&&!e.getModifiers().contains(Modifier.STATIC);
                            if(v.getLeaf() instanceof ClassTree||v.getLeaf() instanceof LambdaExpressionTree)return false;
                        }
                        return false;
                    }
                    @Override public Void visitClass(ClassTree t,Void v){
                        requires(t==top,"Open nested, anonymous, or local block owner");
                        return super.visitClass(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v) {
                        var n=t.getName().toString();
                        if(!legacy&&friction&&Set.of(FRICTION_VALUE,FRICTION_ASSIGNED).contains(n)){
                            var e=elt(getCurrentPath()); boolean value=n.equals(FRICTION_VALUE);
                            requires(e.getKind()==ElementKind.FIELD&&author.equals(e.getEnclosingElement())
                                &&e.getModifiers().equals(Set.of(Modifier.PRIVATE))
                                &&e.asType().toString().equals(value?"float":"boolean")
                                &&text(t).equals("private "+(value?"float":"boolean")+" "+n+";"),
                                "Wrong generated friction field");
                            counts[value?11:12]++;
                            return null;
                        }
                        if(!legacy&&sound&&Set.of(SOUND_VALUE,SOUND_ASSIGNED).contains(n)){
                            var e=elt(getCurrentPath());boolean value=n.equals(SOUND_VALUE);
                            requires(e.getKind()==ElementKind.FIELD&&author.equals(e.getEnclosingElement())
                                &&e.getModifiers().equals(Set.of(Modifier.PRIVATE))
                                &&e.asType().toString().equals(value?SOUND:"boolean")
                                &&text(t).equals("private "+(value?SOUND:"boolean")+" "+n+";"),
                                "Wrong generated late-sound field");
                            counts[value?5:6]++;
                            return null;
                        }
                        if (!legacy&&tick&&t.getName().contentEquals(FLAG)) {
                            requires(elt(getCurrentPath()).getKind()==ElementKind.FIELD &&
                                t.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE)) &&
                                text(t).equals("private boolean "+FLAG+";"),"Unexpected random-tick generated field");
                            counts[2]++;
                            return null;
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v) {
                        var f=(ExecutableElement)elt(getCurrentPath());
                        var name=f.getSimpleName().toString();
                        if(!legacy&&friction&&Set.of(FRICTION_SET,"getSlipperiness").contains(name)){
                            if(name.equals(FRICTION_SET)){
                                requires(text(t).equals(FRICTION_SET_BODY)&&exact(f,author.toString(),FRICTION_SET,"void","float"),
                                    "Wrong generated friction writer");
                                counts[13]++;
                            }else{
                                var nativeMethod=block.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x
                                    &&exact(x,BLOCK,"getSlipperiness","float")).map(ExecutableElement.class::cast).findFirst().orElseThrow();
                                var ret=(ReturnTree)t.getBody().getStatements().get(0);
                                var select=(ConditionalExpressionTree)ret.getExpression();
                                requires(text(t).equals(FRICTION_OVERRIDE)&&symbols.overrides(f,nativeMethod,author)
                                    &&elt(path(select.getFalseExpression())) instanceof ExecutableElement n
                                    &&exact(n,BLOCK,"getSlipperiness","float"),"Wrong native friction override/default");
                                counts[14]++;
                            }
                            return null;
                        }
                        if(!legacy&&sound&&Set.of(SOUND_SET,SOUND_GET,"getSoundType").contains(name)){
                            if (name.equals(SOUND_SET)) {
                                requires(text(t).equals(SOUND_SET_BODY)&&exact(f,author.toString(),SOUND_SET,"void",SOUND),
                                    "Wrong generated sound setter");
                                counts[7]++;
                            } else if (name.equals(SOUND_GET)) {
                                requires(text(t).equals(SOUND_GET_BODY)&&exact(f,author.toString(),SOUND_GET,SOUND),
                                    "Wrong generated sound getter");
                                var ret=(ReturnTree)t.getBody().getStatements().get(0);
                                var select=(ConditionalExpressionTree)ret.getExpression();
                                requires(elt(path(select.getFalseExpression())) instanceof ExecutableElement n
                                    &&exact(n,BLOCK,"getSoundType",SOUND,STATE),"Wrong stock default-sound getter");
                                counts[8]++;
                            } else {
                                var nativeMethod=block.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x
                                    &&exact(x,BLOCK,"getSoundType",SOUND,STATE)).map(ExecutableElement.class::cast).findFirst().orElseThrow();
                                var ret=(ReturnTree)t.getBody().getStatements().get(0);
                                requires(text(t).equals(SOUND_OVERRIDE)&&symbols.overrides(f,nativeMethod,author)
                                    &&elt(path(ret.getExpression())) instanceof ExecutableElement n
                                    &&exact(n,author.toString(),SOUND_GET,SOUND),"Wrong native sound override");
                                counts[9]++;
                            }
                            return null;
                        }
                        if(!legacy&&tick&&name.equals("ticksRandomly")) {
                            var nativeMethod=block.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x
                                &&exact(x,BLOCK,"ticksRandomly","boolean",STATE)).map(ExecutableElement.class::cast).findFirst().orElseThrow();
                            requires(text(t).equals(OVERRIDE)&&symbols.overrides(f,nativeMethod,author),
                                "Generated override did not bind exact stock random-tick dispatch");
                            counts[3]++;
                            return null;
                        }
                        requires(!Set.of("getTickRandomly","setTickRandomly","ticksRandomly","createBlockState","fillStateContainer").contains(name),
                            "Author-defined random-tick/state constructor hook is not part of this closed recipe");
                        if(sound)requires(!Set.of("setSoundType","getSoundType",SOUND_SET,SOUND_GET).contains(name),
                            "Author sound override or generated name conflicts with closed stock role");
                        if(friction)requires(!Set.of("getSlipperiness","setDefaultSlipperiness",FRICTION_SET).contains(name),
                            "Author friction override or generated name conflicts with closed stock role");
                        normal.add("method:"+sig(f));
                        return super.visitMethod(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
                        var p=getCurrentPath();
                        var sourceName=t.getMethodSelect().toString();
                        var f=(ExecutableElement)elt(p);
                        if(f.getKind()==ElementKind.CONSTRUCTOR&&f.getEnclosingElement().equals(block)){
                            requires(sourceName.equals("super")&&t.getArguments().size()==1&&ownerMethod(p),
                                "Only one-argument direct Block super calls are admitted");
                            counts[0]++;
                            var arg=t.getArguments().get(0);
                            if(legacy){
                                requires(exact(f,BLOCK,"<init>","void",MATERIAL),"Old constructor is not stock Block(Material)");
                                edit(at(arg),end(arg),PROPERTIES+".create("+text(arg)+")");
                            }else{
                                requires(exact(f,BLOCK,"<init>","void",PROPERTIES)&&arg instanceof MethodInvocationTree,
                                    "Target constructor did not bind stock Block(Properties)");
                                var factory=(MethodInvocationTree)arg;
                                var factoryBinding=(ExecutableElement)elt(path(factory));
                                requires(exact(factoryBinding,PROPERTIES,"create",PROPERTIES,MATERIAL)
                                    &&factoryBinding.getModifiers().contains(Modifier.STATIC)&&factory.getArguments().size()==1
                                    &&((MemberSelectTree)factory.getMethodSelect()).getExpression().toString().equals(PROPERTIES),
                                    "Target builder did not preserve the Material overload");
                                known.add(factory);
                                arg=factory.getArguments().get(0);
                            }
                            sites.add("super:"+text(arg));
                        }else if(legacy&&friction&&exact(f,BLOCK,"setDefaultSlipperiness","void","float")){
                            requires(ownerMethod(p)&&Set.of("setDefaultSlipperiness","this.setDefaultSlipperiness").contains(sourceName)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Only a direct exact self friction setter can move");
                            var arg=t.getArguments().get(0);
                            recordFrictionWrite(arg);
                            edit(at(t),end(t),"this."+FRICTION_SET+"("+text(arg)+")");
                        }else if(!legacy&&friction&&exact(f,author.toString(),FRICTION_SET,"void","float")){
                            requires(ownerMethod(p)&&sourceName.equals("this."+FRICTION_SET)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Wrong generated friction write");
                            recordFrictionWrite(t.getArguments().get(0));
                        }else if(!legacy&&friction&&exact(f,author.toString(),"getSlipperiness","float")){
                            requires(ownerMethod(p)&&sourceName.equals("this.getSlipperiness"),"Wrong generated friction read");
                            sites.add("friction-read");
                        }else if(legacy&&sound&&exact(f,BLOCK,"setSoundType",BLOCK,SOUND)){
                            requires(ownerMethod(p)&&Set.of("setSoundType","this.setSoundType").contains(sourceName)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Only a discarded exact sound self setter is admitted");
                            var arg=t.getArguments().get(0);admittedSound(arg);counts[4]++;
                            sites.add("sound-write:"+text(arg));
                            edit(at(t),end(t),"this."+SOUND_SET+"("+text(arg)+")");
                        }else if(legacy&&sound&&exact(f,BLOCK,"getSoundType",SOUND)){
                            requires(ownerMethod(p)&&Set.of("getSoundType","this.getSoundType").contains(sourceName),
                                "Only a direct stock self sound getter is admitted");
                            sites.add("sound-read");
                            edit(at(t),end(t),"this."+SOUND_GET+"()");
                        }else if(!legacy&&sound&&exact(f,author.toString(),SOUND_SET,"void",SOUND)){
                            requires(ownerMethod(p)&&sourceName.equals("this."+SOUND_SET)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Invalid generated sound update");
                            admittedSound(t.getArguments().get(0)); counts[4]++;
                            sites.add("sound-write:"+text(t.getArguments().get(0)));
                        }else if(!legacy&&sound&&exact(f,author.toString(),SOUND_GET,SOUND)){
                            requires(ownerMethod(p)&&sourceName.equals("this."+SOUND_GET),"Invalid generated sound read");
                            sites.add("sound-read");
                        }else if(legacy&&tick&&exact(f,BLOCK,"setTickRandomly",BLOCK,"boolean")){
                            requires(ownerMethod(p)&&Set.of("setTickRandomly","this.setTickRandomly").contains(sourceName)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Only a discarded exact self setter may become an assignment");
                            var arg=t.getArguments().get(0);counts[1]++;
                            sites.add("set:"+text(arg));
                            edit(at(t),end(t),"this."+FLAG+" = "+text(arg));
                        }else if(legacy&&tick&&exact(f,BLOCK,"getTickRandomly","boolean")){
                            requires(ownerMethod(p)&&Set.of("getTickRandomly","this.getTickRandomly").contains(sourceName),
                                "Borrowed receiver remains unported");
                            sites.add("get");
                            edit(at(t),end(t),"this."+FLAG);
                        }else if(!known.contains(t)){
                            requires(!Set.of("java.lang.Class","java.lang.System").contains(f.getEnclosingElement().toString())
                                &&!f.getEnclosingElement().toString().startsWith("java.lang.reflect.")
                                &&!f.getEnclosingElement().toString().startsWith("java.lang.invoke.")
                                &&!f.getSimpleName().contentEquals("getClass"), "Reflective/identity escape in random-tick owner");
                            requires(f.getKind()!=ElementKind.CONSTRUCTOR||!sourceName.equals("this"),"Delegating constructors are held");
                            normal.add("call:"+sig(f));
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    private boolean nativeFriction(Tree t) {
                        var f=elt(path(t));
                        return friction&&legacy&&f!=null&&f.getKind()==ElementKind.FIELD&&f.getEnclosingElement().equals(block)
                            &&f.getSimpleName().contentEquals("slipperiness")&&f.asType().getKind()==TypeKind.FLOAT
                            &&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC);
                    }
                    private void requireSelfFriction(Tree t) {
                        requires(ownerMethod(path(t))&&
                            Set.of("slipperiness","this.slipperiness").contains(t.toString()),
                            "Borrowed or external public friction field is not part of a closed owner");
                    }
                    private void recordFrictionWrite(ExpressionTree arg) {
                        counts[10]++;
                        sites.add("friction-write:"+text(arg));
                    }
                    private boolean frictionRead(Tree t){
                        if(!nativeFriction(t))return false;
                        if(!known.contains(t)) {
                            requireSelfFriction(t);
                            var parent=path(t).getParentPath().getLeaf();
                            requires(!(parent instanceof CompoundAssignmentTree) &&
                                !(parent instanceof UnaryTree u && Set.of(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.POSTFIX_INCREMENT,
                                    Tree.Kind.PREFIX_DECREMENT,Tree.Kind.POSTFIX_DECREMENT).contains(u.getKind())),
                                "Compound or increment friction write is held");
                            sites.add("friction-read");
                            edit(at(t),end(t),"this.getSlipperiness()");
                        }
                        return true;
                    }
                    @Override public Void visitAssignment(AssignmentTree t,Void v) {
                        if(nativeFriction(t.getVariable())){
                            var p=getCurrentPath();requireSelfFriction(t.getVariable());
                            requires(p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Value-producing public friction assignment is held");
                            var arg=t.getExpression();recordFrictionWrite(arg);
                            known.add(t.getVariable());
                            edit(at(t),end(t),"this."+FRICTION_SET+"("+text(arg)+")");
                        }
                        if(!legacy&&tick&&t.getVariable().toString().equals("this."+FLAG)){
                            var field=elt(path(t.getVariable()));
                            requires(field.getEnclosingElement().equals(author)&&field.asType().getKind()==TypeKind.BOOLEAN
                                &&getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree,"Wrong target flag assignment");
                            known.add(t.getVariable()); counts[1]++;
                            sites.add("set:"+text(t.getExpression()));
                        }
                        return super.visitAssignment(t,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v) {
                        if(frictionRead(t))return super.visitMemberSelect(t,v);
                        var e=elt(getCurrentPath());
                        if(!legacy&&tick&&t.getIdentifier().contentEquals(FLAG)&&!known.contains(t)) {
                            requires(e!=null&&e.getEnclosingElement().equals(author)
                                &&e.asType().getKind()==TypeKind.BOOLEAN&&t.getExpression().toString().equals("this"),
                                "Wrong generated field read");
                            sites.add("get");
                        }
                        if(e!=null&&e.getKind()==ElementKind.FIELD) {
                            requires(!Set.of("needsRandomTick","ticksRandomly").contains(e.getSimpleName().toString()),
                                "Direct native random tick field access is held");
                            if(sound)requires(!Set.of("blockSoundType","soundType").contains(e.getSimpleName().toString()),
                                "Direct native sound field access is held");
                            if(!e.getSimpleName().contentEquals(FLAG))normal.add("field:"+e.getEnclosingElement()+"."+e.getSimpleName()+":"+e.asType());
                        }
                        return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v) {
                        if(frictionRead(t))return super.visitIdentifier(t,v);
                        var e=elt(getCurrentPath());
                        requires(e==null || e.getKind()!=ElementKind.FIELD ||
                            !Set.of("needsRandomTick","ticksRandomly").contains(e.getSimpleName().toString()),
                            "Direct native random tick field access is held");
                        if(sound)requires(e==null||e.getKind()!=ElementKind.FIELD||
                            !Set.of("blockSoundType","soundType").contains(e.getSimpleName().toString()),
                            "Direct native sound field access is held");
                        return super.visitIdentifier(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v) {
                        throw new IllegalArgumentException("Method references in random-tick owner are held");
                    }
                }
                var scope=new Scope();
                scope.scan(unit,null);
                requires(counts[0]>0&&(!tick||counts[1]>0)&&(!sound||counts[4]>0)&&(!friction||counts[10]>0),
                    "No exact closed block constructor and selected setter pair");
                if(legacy){
                    int at=scope.end(top)-1;
                    requires(src.charAt(at)=='}',"Generated block update insertion point not exact");
                    String emitted="";
                    if(tick) {
                        requires(!src.contains(FLAG),"Generated random tick name conflicts");
                        emitted="\n    private boolean "+FLAG+";\n    "+OVERRIDE+"\n";
                    }
                    if(sound) {
                        for(String id:List.of(SOUND_VALUE,SOUND_ASSIGNED,SOUND_SET,SOUND_GET))
                            requires(!src.contains(id),"Generated sound name conflicts");
                        emitted+="\n    private "+SOUND+" "+SOUND_VALUE+";\n    private boolean "+SOUND_ASSIGNED
                            +";\n    "+SOUND_SET_BODY+"\n    "+SOUND_GET_BODY+"\n    "+SOUND_OVERRIDE+"\n";
                    }
                    if(friction) {
                        for(String id:List.of(FRICTION_VALUE,FRICTION_ASSIGNED,FRICTION_SET))
                            requires(!src.contains(id),"Generated friction name conflicts");
                        emitted+="\n    private float "+FRICTION_VALUE+";\n    private boolean "+FRICTION_ASSIGNED
                            +";\n    "+FRICTION_SET_BODY+"\n    "+FRICTION_OVERRIDE+"\n";
                    }
                    scope.edit(at,at,emitted);
                }else {
                    if(tick)requires(counts[2]==1&&counts[3]==1,"Target generated random-tick state hook not exact");
                    if(sound)requires(counts[5]==1&&counts[6]==1&&counts[7]==1&&counts[8]==1&&counts[9]==1,
                        "Target generated sound state hook not exact");
                    if(friction)requires(counts[11]==1&&counts[12]==1&&counts[13]==1&&counts[14]==1,
                        "Target generated friction state hook not exact");
                }
            }
            return new Proof(List.copyOf(edits), List.copyOf(normal), List.copyOf(sites));
        }
    }
    private static void requires(boolean predicate,String message) { if(!predicate)throw new IllegalArgumentException(message); }
}
