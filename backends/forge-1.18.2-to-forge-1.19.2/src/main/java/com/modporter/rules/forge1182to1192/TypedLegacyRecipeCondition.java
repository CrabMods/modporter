package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

final class TypedLegacyRecipeCondition {
    static final String API = "net.minecraftforge.common.crafting.conditions.ICondition";
    static final String CTX = API + ".IContext";
    static final String SERIALIZER = "net.minecraftforge.common.crafting.conditions.IConditionSerializer";
    static final String HELPER = "net.minecraftforge.common.crafting.CraftingHelper";
    record Edit(int from, int to, String text) {}
    record Plan(String file, String sha, int line, String binary, String oldBody, List<Edit> edits, String hold) {}

    static List<Plan> inspect(List<HistoricJavaAttribution.Unit> units, Set<String> target) {
        List<Plan> result = new ArrayList<>();
        for (var u : units) new TreePathScanner<Void,Void>() {
            @Override public Void visitClass(ClassTree cls, Void ignored) {
                if (!(u.trees().getElement(getCurrentPath()) instanceof TypeElement t) ||
                    t.getInterfaces().stream().noneMatch(i -> nativeType(u,i,API)))
                    return super.visitClass(cls, ignored);
                String binary = u.elements().getBinaryName(t).toString();
                if (target != null && !target.contains(binary)) return super.visitClass(cls, ignored);
                var methods = cls.getMembers().stream().filter(MethodTree.class::isInstance).map(MethodTree.class::cast)
                    .filter(m -> m.getName().contentEquals("test")).toList();
                if (target != null) {
                    if (methods.size() != 2) throw new IllegalArgumentException("Target overload closure changed");
                    var older = methods.stream().filter(m -> m.getParameters().isEmpty()).findFirst().orElseThrow();
                    var bridge = methods.stream().filter(m -> m.getParameters().size()==1).findFirst().orElseThrow();
                    if (!(binding(u,bridge) instanceof ExecutableElement b) || !nativeType(u,b.getParameters().get(0).asType(),CTX)
                        || !overrides(u,b,t,1) || !exactDelegation(u, bridge, older))
                        throw new IllegalArgumentException("Target bridge is not an exact Forge context override delegating to its original body");
                    add(cls,binary,raw(u,older.getBody()),List.of(),null);
                    return super.visitClass(cls, ignored);
                }
                if (methods.isEmpty() || methods.stream().noneMatch(m -> m.getParameters().isEmpty()))
                    return super.visitClass(cls, ignored);
                List<Edit> edits = new ArrayList<>();
                try {
                    if (t.getKind()!=ElementKind.CLASS || t.getNestingKind()!=NestingKind.MEMBER ||
                        !t.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) ||
                        t.getInterfaces().size()!=1 || !nativeType(u,t.getSuperclass(),"java.lang.Object") ||
                        !t.getTypeParameters().isEmpty() || methods.size()!=1)
                        throw new IllegalArgumentException("Open, inherited, or existing context condition implementation");
                    var m=methods.get(0);
                    if (!(binding(u,m) instanceof ExecutableElement original) || !overrides(u,original,t,0) ||
                        m.getBody()==null || original.getParameters().size()!=0 || original.getReturnType().getKind()!=TypeKind.BOOLEAN ||
                        !original.getModifiers().contains(Modifier.PUBLIC) || !m.getThrows().isEmpty())
                        throw new IllegalArgumentException("Original no-argument condition method was not the exact Forge override");
                    var annotations=m.getModifiers().getAnnotations().stream()
                        .filter(a -> binding(u,a.getAnnotationType()) instanceof TypeElement e&&nativeType(u,e.asType(),"java.lang.Override")).toList();
                    if (annotations.size()!=1 || !Set.of("@Override","@java.lang.Override").contains(raw(u,annotations.get(0))))
                        throw new IllegalArgumentException("Isolated original @Override token was not proven");
                    checkBody(u,cls);
                    verifyConsumerClosure(units,t);
                    Tree annotation=annotations.get(0);
                    edits.add(new Edit(position(u,annotation,false),position(u,annotation,true),""));
                    int end=position(u,cls,true);
                    if (end<1 || end>u.source().length() || u.source().charAt(end-1)!='}')
                        throw new IllegalArgumentException("Unproved class terminator");
                    String nl=u.source().contains("\r\n")?"\r\n":"\n";
                    edits.add(new Edit(end-1,end-1,nl+"    @java.lang.Override public boolean test("+
                        CTX+" modporterUnusedContext) { return this.test(); }"+nl));
                    add(cls,binary,raw(u,m.getBody()),List.copyOf(edits),null);
                } catch(IllegalArgumentException e) { add(cls,binary,"",List.of(),e.getMessage()); }
                return super.visitClass(cls, ignored);
            }
            private void add(Tree at,String binary,String body,List<Edit> edits,String why) {
                int pos=position(u,at,false);
                result.add(new Plan(u.relativePath(),u.sourceSha(),pos<0?0:(int)u.tree().getLineMap().getLineNumber(pos),binary,body,edits,why));
            }
        }.scan(u.tree(),null);
        return List.copyOf(result);
    }

    private static void checkBody(HistoricJavaAttribution.Unit u,ClassTree owner) {
        new TreePathScanner<Void,Void>(){
            @Override public Void visitIdentifier(IdentifierTree id,Void unused) {
                if(position(u,id,true)>=0 && (id.getName().contentEquals("super") || id.getName().contentEquals("this") &&
                    !(getCurrentPath().getParentPath().getLeaf() instanceof MemberSelectTree)))
                    throw new IllegalArgumentException("Condition body may expose its receiver identity");
                return super.visitIdentifier(id,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                if(binding(u,call.getMethodSelect()) instanceof ExecutableElement m &&
                    m.getEnclosingElement() instanceof TypeElement t &&
                    (t.getQualifiedName().contentEquals("java.lang.Object") && m.getSimpleName().contentEquals("getClass")
                     || t.getQualifiedName().toString().startsWith("java.lang.reflect.") ||
                     t.getQualifiedName().toString().startsWith("java.lang.invoke.") ||
                     t.getQualifiedName().contentEquals("java.lang.Class")))
                    throw new IllegalArgumentException("Condition body observes reflective or nominal identity");
                return super.visitMethodInvocation(call,unused);
            }
        }.scan(TreePath.getPath(u.tree(),owner),null);
    }

    private static boolean exactDelegation(HistoricJavaAttribution.Unit u,MethodTree bridge,MethodTree legacy) {
        var body=bridge.getBody();
        if(body==null||body.getStatements().size()!=1||!(body.getStatements().get(0) instanceof ReturnTree ret)||
            !(ret.getExpression() instanceof MethodInvocationTree call)||!call.getArguments().isEmpty()||
            !(call.getMethodSelect() instanceof MemberSelectTree member)||!member.getExpression().toString().equals("this"))
            return false;
        return Objects.equals(binding(u,legacy),binding(u,call.getMethodSelect()));
    }

    private static boolean overrides(HistoricJavaAttribution.Unit u,ExecutableElement m,TypeElement owner,int arity) {
        var api=u.elements().getTypeElement(API);
        return api!=null && u.trees().getPath(api)==null && api.getEnclosedElements().stream().anyMatch(e ->
            e instanceof ExecutableElement e0&&e0.getSimpleName().contentEquals("test")&&e0.getParameters().size()==arity &&
                u.elements().overrides(m,e0,owner));
    }

    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror type,String name) {
        return type instanceof DeclaredType d&&d.asElement() instanceof TypeElement t &&
            t.getQualifiedName().contentEquals(name) && u.trees().getPath(t)==null;
    }
    private static Element binding(HistoricJavaAttribution.Unit u,Tree at) {
        if (at==null) return null;
        var path=TreePath.getPath(u.tree(),at);
        return path==null?null:u.trees().getElement(path);
    }
    private static int position(HistoricJavaAttribution.Unit u,Tree at,boolean end) {
        var sp=u.trees().getSourcePositions();
        return Math.toIntExact(end?sp.getEndPosition(u.tree(),at):sp.getStartPosition(u.tree(),at));
    }
    private static String raw(HistoricJavaAttribution.Unit u,Tree t) {
        if(t==null) throw new IllegalArgumentException("Unproved source subtree");
        int a=position(u,t,false),b=position(u,t,true);
        if(a<0||b<=a||b>u.source().length())throw new IllegalArgumentException("Unproved source subtree");
        return u.source().substring(a,b);
    }

    // Deliberately only sealed native serializer creation and direct native serialize arguments.
    // No inference about variable aliases, public factories, or arbitrary polymorphic consumers.
    private static void verifyConsumerClosure(List<HistoricJavaAttribution.Unit> units,TypeElement condition) {
        var serializers=new HashSet<TypeElement>();
        for(var u:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitNewClass(NewClassTree call,Void unused) {
                if(binding(u,call) instanceof ExecutableElement ctor && Objects.equals(ctor.getEnclosingElement(),condition)) {
                    TreePath p=getCurrentPath().getParentPath();
                    if(!(p.getLeaf() instanceof MethodInvocationTree invocation &&
                        invocation.getArguments().size()==1 && invocation.getArguments().get(0)==call &&
                        binding(u,invocation.getMethodSelect()) instanceof ExecutableElement m &&
                        m.getSimpleName().contentEquals("serialize") &&
                        nativeType(u,m.getEnclosingElement().asType(),HELPER))
                        && !returnedOnlyByExactSerializer(p) && !singleStockSerializeLocal(p)) {
                        throw new IllegalArgumentException("Condition allocation escapes the stock serializer scope");
                    }
                }
                return super.visitNewClass(call,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused) {
                denyInterfaceRead(binding(u,t.getMethodSelect()));
                return super.visitMethodInvocation(t,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void unused) {
                denyInterfaceRead(binding(u,t));
                if(binding(u,t) instanceof ExecutableElement x && Objects.equals(x.getEnclosingElement(),condition))
                    throw new IllegalArgumentException("Condition constructor or member-reference alias escapes proof");
                return super.visitMemberReference(t,unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree t,Void unused) {
                if(t.getIdentifier().contentEquals("class")&&Objects.equals(binding(u,t.getExpression()),condition))
                    throw new IllegalArgumentException("Condition nominal class escapes proof");
                return super.visitMemberSelect(t,unused);
            }
            private boolean singleStockSerializeLocal(TreePath p) {
                if(!(p.getLeaf() instanceof VariableTree v) ||
                    !(binding(u,v) instanceof VariableElement local) || local.getKind()!=ElementKind.LOCAL_VARIABLE ||
                    !(p.getParentPath().getLeaf() instanceof BlockTree block)) return false;
                var statements=block.getStatements();
                int i=statements.indexOf(v);
                if(i<0 || i+1>=statements.size() || !(statements.get(i+1) instanceof VariableTree next) ||
                    !(next.getInitializer() instanceof MethodInvocationTree method) ||
                    method.getArguments().size()!=1 || !(method.getArguments().get(0) instanceof IdentifierTree id) ||
                    !Objects.equals(binding(u,id),local) || !(binding(u,method.getMethodSelect()) instanceof ExecutableElement m) ||
                    !m.getSimpleName().contentEquals("serialize") || !nativeType(u,m.getEnclosingElement().asType(),HELPER))
                    return false;
                var n=new int[]{0};
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitIdentifier(IdentifierTree x,Void ignored) {
                        if(Objects.equals(binding(u,x),local)) n[0]++;
                        return super.visitIdentifier(x,ignored);
                    }
                }.scan(p.getParentPath(),null);
                return n[0]==1;
            }
            private boolean returnedOnlyByExactSerializer(TreePath p) {
                if(!(p.getLeaf() instanceof ReturnTree)) return false;
                for(var a=p.getParentPath();a!=null;a=a.getParentPath()){
                    if(a.getLeaf() instanceof LambdaExpressionTree) return false;
                    if(a.getLeaf() instanceof MethodTree mt&&binding(u,mt) instanceof ExecutableElement m &&
                        m.getEnclosingElement() instanceof TypeElement owner){
                        if(!m.getSimpleName().contentEquals("read")||m.getParameters().size()!=1 ||
                            !owner.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))||
                            !Objects.equals(u.types().asElement(m.getReturnType()),condition))return false;
                        var nativeApi=u.elements().getTypeElement(SERIALIZER);
                        boolean exact=nativeApi!=null && u.trees().getPath(nativeApi)==null &&
                            nativeApi.getEnclosedElements().stream().anyMatch(e -> e instanceof ExecutableElement n &&
                                n.getSimpleName().contentEquals("read") && u.elements().overrides(m,n,owner));
                        if(exact) serializers.add(owner);
                        return exact;
                    }
                }
                return false;
            }
            private void denyInterfaceRead(Element object) {
                if(object instanceof ExecutableElement m&&m.getSimpleName().contentEquals("test")&&
                    m.getParameters().isEmpty()&&nativeType(u,m.getEnclosingElement().asType(),API))
                    throw new IllegalArgumentException("Original ICondition.test() interface use cannot retain its ABI");
            }
        }.scan(u.tree(),null);
        if(serializers.isEmpty()) throw new IllegalArgumentException("No exact Forge serializer consumption was proved");
        for(var type:serializers){
            int[] registrations={0};
            for(var u:units) new TreePathScanner<Void,Void>() {
                @Override public Void visitNewClass(NewClassTree n,Void ignored) {
                    if(binding(u,n) instanceof ExecutableElement c&&Objects.equals(c.getEnclosingElement(),type)) {
                        Tree p=getCurrentPath().getParentPath().getLeaf();
                        if(!(p instanceof MethodInvocationTree call) || call.getArguments().size()!=1 ||
                            call.getArguments().get(0)!=n || !(binding(u,call.getMethodSelect()) instanceof ExecutableElement m) ||
                            !nativeType(u,m.getEnclosingElement().asType(),HELPER) || !m.getSimpleName().contentEquals("register") ||
                            m.getParameters().size()!=1 || !nativeType(u,m.getParameters().get(0).asType(),SERIALIZER))
                            throw new IllegalArgumentException("Condition serializer allocation escapes stock registration");
                        registrations[0]++;
                    }
                    return super.visitNewClass(n,ignored);
                }
                @Override public Void visitMethod(MethodTree tree,Void ignored) {
                    if(!(binding(u,tree) instanceof ExecutableElement m)||!Objects.equals(m.getEnclosingElement(),type)||
                        !m.getSimpleName().contentEquals("write")) return super.visitMethod(tree,ignored);
                    if(m.getParameters().size()!=2||!Objects.equals(u.types().asElement(m.getParameters().get(1).asType()),condition)||
                        tree.getBody()==null) throw new IllegalArgumentException("Unproved serializer writer");
                    var input=m.getParameters().get(1);
                    new TreePathScanner<Void,Void>() {
                        @Override public Void visitIdentifier(IdentifierTree id,Void none) {
                            if(Objects.equals(binding(u,id),input)) {
                                if(!(getCurrentPath().getParentPath().getLeaf() instanceof MemberSelectTree s)||
                                    s.getExpression()!=id || !(binding(u,s) instanceof VariableElement field) ||
                                    !Objects.equals(field.getEnclosingElement(),condition) ||
                                    !field.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.FINAL)) ||
                                    !(field.asType().getKind().isPrimitive()||nativeType(u,field.asType(),"java.lang.String")))
                                    throw new IllegalArgumentException("Serializer writer may observe or expose the concrete condition");
                            }
                            return super.visitIdentifier(id,none);
                        }
                    }.scan(getCurrentPath(),null);
                    return super.visitMethod(tree,ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored) {
                    if(binding(u,call.getMethodSelect()) instanceof ExecutableElement m&&Objects.equals(m.getEnclosingElement(),type))
                        throw new IllegalArgumentException("Author caller observes direct serializer behavior outside Forge");
                    return super.visitMethodInvocation(call,ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree x,Void ignored) {
                    if(binding(u,x) instanceof ExecutableElement m&&Objects.equals(m.getEnclosingElement(),type))
                        throw new IllegalArgumentException("Condition serializer reference escapes Forge");
                    return super.visitMemberReference(x,ignored);
                }
                @Override public Void visitMemberSelect(MemberSelectTree x,Void ignored) {
                    if(x.getIdentifier().contentEquals("class")&&Objects.equals(binding(u,x.getExpression()),type))
                        throw new IllegalArgumentException("Condition serializer class identity is exposed");
                    return super.visitMemberSelect(x,ignored);
                }
            }.scan(u.tree(),null);
            if(registrations[0]!=1) throw new IllegalArgumentException("Condition serializer registration is absent or ambiguous");
        }
    }
}

