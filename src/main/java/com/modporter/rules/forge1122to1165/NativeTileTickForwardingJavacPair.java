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
    private static final String TICK="\n    @Override\n    public void tick() { this.update(); }\n";

    record Evidence(String owner,String key,String sameBody,List<String> callbackFacts,List<String> otherInterfaces,int interfaceAt,int memberAt) {}
    record Plan(String owner,String key,String output) {}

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
        check(before.owner.equals(check.owner)&&before.key.equals(check.key)&&before.sameBody.equals(check.sameBody)&&before.callbackFacts.equals(check.callbackFacts)
            &&before.otherInterfaces.equals(check.otherInterfaces),
            "Forwarder changed a previously admitted contract");
        return new Plan(before.owner,before.key,after);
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
            if(!old){
                var ctorCall=(MethodInvocationTree)superPath.getLeaf();
                var bodyType=j.getElements().getTypeElement(TYPE);
                check(bodyType!=null&&nativeOwner(t,bodyType)&&ctorCall.getArguments().size()==1,"Missing native TileEntityType");
                var field=t.getElement(child(superPath,ctorCall.getArguments().get(0)));
                check(field!=null&&field.getKind()==ElementKind.FIELD&&owner.equals(field.getEnclosingElement())
                    &&field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
                    &&field.asType() instanceof DeclaredType dt&&bodyType.equals(dt.asElement())
                    &&dt.getTypeArguments().size()==1&&j.getTypes().isSameType(dt.getTypeArguments().get(0),owner.asType()),
                    "Target constructor does not bind the same owner's exact typed tile registry field");
                typeField=field;
                verifyBuiltType(t,field,owner,ctor);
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
            check(bindings.size()==1,"Expected one exact author tile registry binding");
            var prior=top.getImplementsClause();
            int at=(int)t.getSourcePositions().getEndPosition(u,prior.isEmpty()?top.getExtendsClause():prior.get(prior.size()-1));
            int end=(int)t.getSourcePositions().getEndPosition(u,top)-1;
            check(at>0&&end>at&&code.charAt(end)=='}',"Unstable source insertion points");
            return new Evidence(owner.getQualifiedName().toString(),bindings.get(0),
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

    private static void verifyBuiltType(Trees t,Element field,TypeElement owner,ExecutableElement ctor){
        var decl=t.getPath(field);var v=(VariableTree)decl.getLeaf();var p=child(decl,v.getInitializer());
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
