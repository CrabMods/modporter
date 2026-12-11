package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** One direct, registered tile unit. Never derives a target type, dispatch site, key or tick body. */
final class NativeTileTickForwardingJavacPair {
    private static final String TILE="net.minecraft.tileentity.TileEntity";
    private static final String TYPE="net.minecraft.tileentity.TileEntityType";
    private static final String LEGACY="net.minecraft.util.ITickable";
    private static final String TARGET="net.minecraft.tileentity.ITickableTileEntity";
    private static final String OLD_REG="net.minecraftforge.fml.common.registry.GameRegistry";
    private static final String NEW_REG="net.minecraft.util.registry.Registry";
    private static final String DEFERRED="net.minecraftforge.registries.DeferredRegister";
    private static final String REGISTRY_OBJECT="net.minecraftforge.fml.RegistryObject";
    private static final String FORGE_REGISTRIES="net.minecraftforge.registries.ForgeRegistries";
    private static final String MOD_CONTEXT="net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    private static final String TICK="\n    @Override\n    public void tick() { this.update(); }\n";

    record Evidence(String owner,String key,String registryForm,String sameBody,List<String> callbackFacts,List<String> otherInterfaces,int interfaceAt,int memberAt) {}
    record Plan(String owner,String key,String registryForm,String output) {}

    static Plan plan(List<Path> oldPath,List<Path> newPath,String filename,String original,String target)throws Exception {
        var legacy=read(oldPath,filename,original,0);
        var before=read(newPath,filename,target,1);
        check(legacy.owner.equals(before.owner)&&legacy.key.equals(before.key)
            &&legacy.sameBody.equals(before.sameBody)&&legacy.callbackFacts.equals(before.callbackFacts)
            &&legacy.otherInterfaces.equals(before.otherInterfaces),"Source and target owner, registry ID, prior interfaces or update() contract differ");
        var changes=new StringBuilder(target);
        changes.insert(before.memberAt,TICK);
        changes.insert(before.interfaceAt,(before.otherInterfaces.isEmpty()?" implements ":", ")+TARGET+" ");
        var after=changes.toString();
        var check=read(newPath,filename,after,2);
        check(before.owner.equals(check.owner)&&before.key.equals(check.key)&&before.registryForm.equals(check.registryForm)&&before.sameBody.equals(check.sameBody)&&before.callbackFacts.equals(check.callbackFacts)
            &&before.otherInterfaces.equals(check.otherInterfaces),
            "Forwarder changed a previously admitted contract");
        return new Plan(before.owner,before.key,before.registryForm,after);
    }

    static Evidence read(List<Path> cp,String fileName,String code,int phase)throws Exception {
        boolean old=phase==0;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var ds=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(ds,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var in=NativeRegistryCompilerCompanions.unit(fileName,code);
            var j=(JavacTask)compiler.getTask(null,fm,ds,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(in));
            var parsed=j.parse();j.analyze();
            for(var d:ds.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Tile tick compiler attribution failed: "+d.getMessage(Locale.ROOT));
            var t=Trees.instance(j);var u=parsed.iterator().next();
            check(u.getTypeDecls().size()==1&&u.getTypeDecls().get(0) instanceof ClassTree,"Expected one top-level tile source");
            var top=(ClassTree)u.getTypeDecls().get(0);
            var p=TreePath.getPath(u,top);var owner=(TypeElement)t.getElement(p);
            var tile=j.getElements().getTypeElement(TILE);
            var tick=j.getElements().getTypeElement(old?LEGACY:TARGET);
            check(tile!=null&&tick!=null&&nativeOwner(t,tile)&&nativeOwner(t,tick)
                &&top.getExtendsClause()!=null&&tile.equals(t.getElement(child(p,top.getExtendsClause())))
                &&top.getKind()==Tree.Kind.CLASS&&!(owner.getModifiers().contains(Modifier.ABSTRACT)),
                "Expected the direct concrete native TileEntity subtype");
            var priorInterfaces=new ArrayList<String>();
            int countTick=0;
            for(var implemented:top.getImplementsClause()){
                var path=child(p,implemented);
                var symbol=t.getElement(path);
                check(symbol instanceof TypeElement,"Unresolved author interface");
                if(tick.equals(symbol))countTick++;
                else {
                    check(!Set.of(LEGACY,TARGET).contains(symbol.toString()),"Other native ticking interface present");
                    priorInterfaces.add(t.getTypeMirror(path).toString());
                }
            }
            check(countTick==(phase==1?0:1),"Wrong native ticking interface");
            var declarations=owner.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement).map(e->(ExecutableElement)e).toList();
            var updates=declarations.stream().filter(e->e.getSimpleName().contentEquals("update")&&e.getParameters().isEmpty()).toList();
            check(updates.size()==1&&isPublicVoid(updates.get(0)),"Missing one public instance update()V");
            var update=updates.get(0);
            var updateTree=t.getPath(update);
            var body=((MethodTree)updateTree.getLeaf()).getBody();
            check(body!=null&&update.getThrownTypes().isEmpty(),"Missing or unsupported retained update body");
            check(update.getAnnotationMirrors().stream().allMatch(a->a.getAnnotationType().toString().equals("java.lang.Override")),
                "Special update annotations require independent proof");
            var callbackFacts=verifyBody(t,owner,update,child(updateTree,body));
            var constructors=declarations.stream().filter(e->e.getKind()==ElementKind.CONSTRUCTOR).toList();
            check(constructors.size()==1&&constructors.get(0).getParameters().isEmpty()
                &&constructors.get(0).getModifiers().contains(Modifier.PUBLIC),"Expected one explicit public no-arg author factory");
            var ctor=constructors.get(0);
            var ctorPath=t.getPath(ctor);
            var ctorBody=((MethodTree)ctorPath.getLeaf()).getBody();
            check(ctorBody!=null&&ctorBody.getStatements().size()==1&&ctorBody.getStatements().get(0) instanceof ExpressionStatementTree,
                "Additional constructor effects are outside the initial contract");
            var stmt=(ExpressionStatementTree)ctorBody.getStatements().get(0);
            var superPath=child(child(child(ctorPath,ctorBody),stmt),stmt.getExpression());
            check(superPath.getLeaf() instanceof MethodInvocationTree s&&s.getMethodSelect().toString().equals("super")
                &&t.getElement(superPath) instanceof ExecutableElement ctorMethod
                &&tile.equals(ctorMethod.getEnclosingElement())&&ctorMethod.getParameters().size()==(old?0:1),
                "Constructor does not target the admitted native TileEntity");
            Element typeField=null;
            DeferredWitness deferred=null;
            if(!old){
                var ctorCall=(MethodInvocationTree)superPath.getLeaf();
                var bodyType=j.getElements().getTypeElement(TYPE);
                check(bodyType!=null&&nativeOwner(t,bodyType)&&ctorCall.getArguments().size()==1,"Missing native TileEntityType");
                var argument=child(superPath,ctorCall.getArguments().get(0));
                if(argument.getLeaf() instanceof MethodInvocationTree getter){
                    var ref=qualifier(argument,getter);
                    var field=t.getElement(ref);
                    exactMember(t,argument,REGISTRY_OBJECT,"get");
                    check(getter.getArguments().isEmpty()&&typedNested(t.getTypeMirror(argument),TYPE,owner,j.getTypes())
                        &&ownFinal(field,owner)&&typedDeferredField(field.asType(),owner,j.getTypes()),
                        "Target constructor must unwrap this owner's exact RegistryObject<TileEntityType<Self>>");
                    deferred=deferredWitness(t,field,owner,ctor,ref.getLeaf());
                }else{
                    var field=t.getElement(argument);
                    check(ownFinal(field,owner)&&typedNested(field.asType(),TYPE,owner,j.getTypes()),
                        "Target constructor does not bind this owner's exact typed tile registry field");
                    typeField=field;
                    verifyBuiltType(t,field,ctor);
                }
            }
            var allTicks=j.getElements().getAllMembers(owner).stream().filter(e->e instanceof ExecutableElement f&&
                f.getSimpleName().contentEquals("tick")&&f.getParameters().isEmpty()).map(e->(ExecutableElement)e).toList();
            if(phase==2){
                check(allTicks.size()==1&&owner.equals(allTicks.get(0).getEnclosingElement())&&isPublicVoid(allTicks.get(0)),
                    "Target tick() is missing, inherited or ambiguous");
                var callback=allTicks.get(0);
                var nativeMethod=tick.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x&&
                    x.getSimpleName().contentEquals("tick")&&x.getParameters().isEmpty()).map(e->(ExecutableElement)e).findFirst().orElseThrow();
                check(j.getElements().overrides(callback,nativeMethod,owner),"Generated tick is not a native override");
                var m=t.getPath(callback);var block=((MethodTree)m.getLeaf()).getBody();
                check(block.getStatements().size()==1&&block.getStatements().get(0) instanceof ExpressionStatementTree,
                    "Target callback has more than a single forwarding call");
                var statement=(ExpressionStatementTree)block.getStatements().get(0);
                check(statement.getExpression() instanceof MethodInvocationTree invoke&&invoke.getArguments().isEmpty()&&
                    invoke.getMethodSelect().toString().equals("this.update")&&update.equals(t.getElement(child(child(child(m,block),statement),invoke))),
                    "Forwarder does not call the existing public virtual update()");
            }else check(allTicks.isEmpty(),"Existing tick() signature would be shadowed");
            final Element field=typeField;
            final DeferredWitness deferredInput=deferred;
            List<String> bindings=new ArrayList<>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                    var q=getCurrentPath();var m=t.getElement(q);
                    if(m instanceof ExecutableElement x&&x.getEnclosingElement().toString().equals(old?OLD_REG:NEW_REG)
                            &&x.getSimpleName().contentEquals(old?"registerTileEntity":"register")){
                        check(nativeOwner(t,x.getEnclosingElement())&&x.getModifiers().contains(Modifier.STATIC),"Foreign registration owner");
                        var args=call.getArguments();
                        if(old){
                            check(args.size()==2&&args.get(0) instanceof MemberSelectTree typeLit&&typeLit.getIdentifier().contentEquals("class")
                                &&owner.equals(t.getElement(child(child(q,typeLit),typeLit.getExpression()))),"Legacy registration does not register this tile");
                        }else{
                            check(deferredInput==null,"A deferred witness cannot also perform direct native registry registration in this unit");
                            check(args.size()==3&&field.equals(t.getElement(child(q,args.get(2)))),"Target registry does not install the same type field used by the constructor");
                            var reg=t.getElement(child(q,args.get(0)));
                            check(reg!=null&&reg.getSimpleName().contentEquals("BLOCK_ENTITY_TYPE")
                                &&reg.getEnclosingElement().toString().equals(NEW_REG)&&nativeOwner(t,reg.getEnclosingElement()),"Not the native tile type registry");
                        }
                        bindings.add(key(t,child(q,args.get(1))));
                    }
                    return super.visitMethodInvocation(call,ignored);
                }
            }.scan(p,null);
            if(deferred!=null){
                check(bindings.isEmpty(),"Multiple tile registration forms present");
                verifyDeferredBus(t,p,deferred);
                bindings.add(deferred.key);
            }
            check(bindings.size()==1,"Expected one exact author tile registry binding");
            var prior=top.getImplementsClause();
            int at=(int)t.getSourcePositions().getEndPosition(u,prior.isEmpty()?top.getExtendsClause():prior.get(prior.size()-1));
            int end=(int)t.getSourcePositions().getEndPosition(u,top)-1;
            check(at>0&&end>at&&code.charAt(end)=='}',"Unstable source insertion points");
            return new Evidence(owner.getQualifiedName().toString(),bindings.get(0),old?"legacy":deferred!=null?"forge-deferred":"native-direct",
                code.substring((int)t.getSourcePositions().getStartPosition(u,body),(int)t.getSourcePositions().getEndPosition(u,body)),callbackFacts,List.copyOf(priorInterfaces),at,end);
        }
    }

    /** The first tranche keeps purely local primitive state and exact JDK math bindings. */
    private static List<String> verifyBody(Trees t,TypeElement owner,ExecutableElement update,TreePath body){
        var facts=new ArrayList<String>();
        facts.add("modifiers:"+new TreeSet<>(update.getModifiers()));
        new TreePathScanner<Void,Void>(){
            void field(Tree x){
                if(x.toString().equals("this"))return;
                var e=t.getElement(getCurrentPath());
                if(e instanceof VariableElement v&&v.getKind()==ElementKind.FIELD){
                    check(owner.equals(v.getEnclosingElement())&&v.asType().getKind().isPrimitive(),
                        "Callback observes another owner or non-primitive actor state");
                    var declaration=t.getPath(v);
                    check(declaration!=null&&declaration.getLeaf() instanceof VariableTree,"Unproved original callback field source");
                    var init=((VariableTree)declaration.getLeaf()).getInitializer();
                    check(init==null||init instanceof LiteralTree,"Nonliteral actor state initializer is held");
                    facts.add("field:"+v.getSimpleName()+":"+v.asType()+":"+new TreeSet<>(v.getModifiers())+":"+init+":"+v.getConstantValue());
                }
            }
            @Override public Void visitIdentifier(IdentifierTree x,Void p){field(x);return super.visitIdentifier(x,p);}
            @Override public Void visitMemberSelect(MemberSelectTree x,Void p){field(x);return super.visitMemberSelect(x,p);}
            @Override public Void visitMethodInvocation(MethodInvocationTree x,Void p){
                var e=t.getElement(getCurrentPath());
                check(e instanceof ExecutableElement f&&f.getEnclosingElement().toString().equals("java.lang.Math")
                    &&nativeOwner(t,f.getEnclosingElement())&&Set.of("min","max").contains(f.getSimpleName().toString())
                    &&f.getModifiers().contains(Modifier.STATIC)&&x.getMethodSelect() instanceof MemberSelectTree&&
                    f.getEnclosingElement().equals(t.getElement(child(child(getCurrentPath(),x.getMethodSelect()),((MemberSelectTree)x.getMethodSelect()).getExpression()))),
                    "Unknown or virtual branch in authored update() body");
                facts.add("call:"+e.getSimpleName()+":"+e.asType());
                return super.visitMethodInvocation(x,p);
            }
            @Override public Void visitNewClass(NewClassTree x,Void p){throw new IllegalArgumentException("Allocating callback is outside the scalar scope");}
            @Override public Void visitLambdaExpression(LambdaExpressionTree x,Void p){throw new IllegalArgumentException("Captured callback is outside the scalar scope");}
            @Override public Void visitMemberReference(MemberReferenceTree x,Void p){throw new IllegalArgumentException("Referenced callback is outside the scalar scope");}
        }.scan(body,null);
        return List.copyOf(facts);
    }

    private record DeferredWitness(String key,Element register,Element typeField,Tree declaration,Tree registerRef,Tree ctorRef) {}

    private static boolean ownFinal(Element field,TypeElement owner){
        return field!=null&&field.getKind()==ElementKind.FIELD&&owner.equals(field.getEnclosingElement())
            &&field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL));
    }
    private static boolean typedNested(TypeMirror type,String nominal,TypeElement owner,javax.lang.model.util.Types types){
        return type instanceof DeclaredType dt&&dt.asElement().toString().equals(nominal)
            &&dt.getTypeArguments().size()==1&&types.isSameType(dt.getTypeArguments().get(0),owner.asType());
    }
    private static boolean typedDeferredField(TypeMirror type,TypeElement owner,javax.lang.model.util.Types types){
        return type instanceof DeclaredType dt&&dt.asElement().toString().equals(REGISTRY_OBJECT)
            &&dt.getTypeArguments().size()==1&&typedNested(dt.getTypeArguments().get(0),TYPE,owner,types);
    }
    private static TreePath qualifier(TreePath path, MethodInvocationTree call){
        check(call.getMethodSelect() instanceof MemberSelectTree,"Expected native qualified call");
        var select=(MemberSelectTree)call.getMethodSelect();
        return child(child(path,select),select.getExpression());
    }
    private static TreePath initializer(Trees t,Element field){
        var p=t.getPath(field);
        check(p!=null&&p.getLeaf() instanceof VariableTree,"Registration field requires local source");
        return child(p,((VariableTree)p.getLeaf()).getInitializer());
    }

    private static DeferredWitness deferredWitness(Trees t,Element field,TypeElement owner,ExecutableElement ctor,Tree ctorRef){
        check(field.getModifiers().contains(Modifier.PRIVATE),"Exposed RegistryObject is outside the closed deferred source contract");
        var p=initializer(t,field);
        check(p.getLeaf() instanceof MethodInvocationTree,"Expected direct DeferredRegister.register source");
        var reg=(MethodInvocationTree)p.getLeaf();
        exactMember(t,p,DEFERRED,"register");
        var args=reg.getArguments();
        check(args.size()==2&&args.get(0) instanceof LiteralTree literal&&literal.getValue() instanceof String path
            &&path.matches("[a-z0-9_./-]+")&&args.get(1) instanceof LambdaExpressionTree lambda
            &&lambda.getParameters().isEmpty()&&lambda.getBody() instanceof MethodInvocationTree,
            "Expected a literal resource path and exact one-call typed tile factory");
        var lambda=(LambdaExpressionTree)args.get(1);
        verifyTypeFactory(t,child(child(p,lambda),lambda.getBody()),ctor);
        var registerRef=qualifier(p,reg);
        var declarations=t.getElement(registerRef);
        check(ownFinal(declarations,owner)&&declarations.getModifiers().contains(Modifier.PRIVATE)&&declarations.asType() instanceof DeclaredType dr
            &&dr.asElement().toString().equals(DEFERRED)&&dr.getTypeArguments().size()==1
            &&dr.getTypeArguments().get(0).toString().equals(TYPE+"<?>"),"Expected owned DeferredRegister<TileEntityType<?>>");
        var init=initializer(t,declarations);
        check(init.getLeaf() instanceof MethodInvocationTree,"Missing native DeferredRegister.create");
        var create=(MethodInvocationTree)init.getLeaf();
        exactMember(t,init,DEFERRED,"create");
        check(create.getArguments().size()==2&&create.getArguments().get(1) instanceof LiteralTree ns
            &&ns.getValue() instanceof String namespace&&namespace.matches("[a-z0-9_.-]{2,}"),"Expected a literal deferred registry namespace");
        var forgeReg=t.getElement(child(init,create.getArguments().get(0)));
        check(forgeReg!=null&&forgeReg.getSimpleName().contentEquals("TILE_ENTITIES")
            &&forgeReg.getEnclosingElement().toString().equals(FORGE_REGISTRIES)
            &&nativeOwner(t,forgeReg.getEnclosingElement()),"Wrong native Forge tile type registry");
        return new DeferredWitness(((LiteralTree)create.getArguments().get(1)).getValue()+":"+((LiteralTree)args.get(0)).getValue(),declarations,field,reg,registerRef.getLeaf(),ctorRef);
    }

    private static void verifyDeferredBus(Trees t,TreePath owner,DeferredWitness witness){
        var binds=new ArrayList<MethodInvocationTree>();
        Set<Tree> closed=Collections.newSetFromMap(new IdentityHashMap<>());
        closed.add(witness.registerRef);closed.add(witness.ctorRef);
        new TreePathScanner<Void,Void>(){
            void use(Tree tree){
                var symbol=t.getElement(getCurrentPath());
                if(witness.register.equals(symbol)||witness.typeField.equals(symbol))
                    check(closed.contains(tree),"Deferred tile holder or registry escapes its exact constructor/factory/bus contract");
            }
            @Override public Void visitIdentifier(IdentifierTree x,Void v){use(x);return super.visitIdentifier(x,v);}
            @Override public Void visitMemberSelect(MemberSelectTree x,Void v){use(x);return super.visitMemberSelect(x,v);}
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                var p=getCurrentPath();
                if(call!=witness.declaration&&call.getMethodSelect() instanceof MemberSelectTree&&
                    witness.register.equals(t.getElement(qualifier(p,call)))){
                    exactMember(t,p,DEFERRED,"register");
                    check(call.getArguments().size()==1&&call.getArguments().get(0) instanceof MethodInvocationTree,
                        "Deferred tile type must bind once to the original native FML MOD bus");
                    var bus=child(p,call.getArguments().get(0));
                    exactMember(t,bus,MOD_CONTEXT,"getModEventBus");
                    var busCall=(MethodInvocationTree)bus.getLeaf();
                    check(busCall.getArguments().isEmpty()&&qualifier(bus,busCall).getLeaf() instanceof MethodInvocationTree,"No admitted native mod context receiver");
                    var ctx=qualifier(bus,busCall);
                    exactMember(t,ctx,MOD_CONTEXT,"get");
                    var obtain=(MethodInvocationTree)ctx.getLeaf();
                    var contextOwner=t.getElement(qualifier(ctx,obtain));
                    check(obtain.getArguments().isEmpty()&&contextOwner!=null&&contextOwner.toString().equals(MOD_CONTEXT)
                        &&nativeOwner(t,contextOwner),"Wrong native FML mod context binding");
                    closed.add(qualifier(p,call).getLeaf());
                    binds.add(call);
                }
                return super.visitMethodInvocation(call,ignored);
            }
        }.scan(owner,null);
        check(binds.size()==1,"Expected exactly one real native deferred tile registry/bus binding");
    }

    private static void verifyBuiltType(Trees t,Element field,ExecutableElement ctor){
        verifyTypeFactory(t,initializer(t,field),ctor);
    }

    private static void verifyTypeFactory(Trees t,TreePath p,ExecutableElement ctor){
        check(p.getLeaf() instanceof MethodInvocationTree build&&build.getMethodSelect() instanceof MemberSelectTree
            &&build.getArguments().size()==1&&build.getArguments().get(0).getKind()==Tree.Kind.NULL_LITERAL,
            "Expected the existing native type factory build(null)");
        var build=(MethodInvocationTree)p.getLeaf();var s=(MemberSelectTree)build.getMethodSelect();
        exactMember(t,p,TYPE+".Builder","build");
        var f=child(child(p,s),s.getExpression());
        check(f.getLeaf() instanceof MethodInvocationTree,"No registered block/type factory");
        exactMember(t,f,TYPE+".Builder","create");
        var a=((MethodInvocationTree)f.getLeaf()).getArguments();
        check(a.size()>=2&&a.get(0) instanceof MemberReferenceTree ref&&ref.getMode()==MemberReferenceTree.ReferenceMode.NEW
            &&ctor.equals(t.getElement(child(f,ref))),"Tile registry factory does not construct the same exact owner");
        for(int i=1;i<a.size();i++){
            var sym=t.getElement(child(f,a.get(i)));
            check(sym!=null&&sym.getKind()==ElementKind.FIELD&&sym.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
                &&sym.asType().toString().equals("net.minecraft.block.Block"),"Target registry block binding is not a concrete typed constant");
        }
    }

    private static String key(Trees t,TreePath p){
        check(p.getLeaf() instanceof NewClassTree n&&n.getArguments().size()==2&&n.getClassBody()==null
            &&n.getArguments().get(0) instanceof LiteralTree a&&a.getValue() instanceof String ns
            &&n.getArguments().get(1) instanceof LiteralTree b&&b.getValue() instanceof String path
            &&ns.matches("[a-z0-9_.-]{2,}")&&path.matches("[a-z0-9_./-]+"),"Expected a stable, literal two-part native registry ID");
        exactMember(t,p,"net.minecraft.util.ResourceLocation","<init>");
        var n=(NewClassTree)p.getLeaf();return ((LiteralTree)n.getArguments().get(0)).getValue()+":"+((LiteralTree)n.getArguments().get(1)).getValue();
    }
    private static void exactMember(Trees t,TreePath p,String owner,String name){
        var e=t.getElement(p);check(e instanceof ExecutableElement x&&x.getSimpleName().contentEquals(name)
            &&x.getEnclosingElement().toString().equals(owner)&&nativeOwner(t,x.getEnclosingElement()),"Wrong native binding for "+owner+"."+name);
    }
    private static boolean nativeOwner(Trees t,Element e){return t.getPath(e)==null;}
    private static boolean isPublicVoid(ExecutableElement e){return e.getModifiers().contains(Modifier.PUBLIC)
        &&!e.getModifiers().contains(Modifier.STATIC)&&e.getReturnType().getKind()==TypeKind.VOID&&e.getParameters().isEmpty();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean b,String message){if(!b)throw new IllegalArgumentException(message);}
}
