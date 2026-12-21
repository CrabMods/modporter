package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** A closed automatic subscriber whose only events are the genuine Block/Item registration phases. */
final class NativeRegistrationBusJavacPair {
    private static final String SUB="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String BEFORE="net.minecraftforge.fml.common.eventhandler.SubscribeEvent";
    private static final String AFTER="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String REGISTER="net.minecraftforge.event.RegistryEvent.Register";
    private static final String BUS=SUB+".Bus", MOD=BUS+".MOD";
    private static final Set<String> ROLES=Set.of("net.minecraft.block.Block","net.minecraft.item.Item");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,String subscriber,String owner,String modId,List<String> roleMethods) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        return inspect(libs,filename,raw,legacy,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean joint)throws Exception {
        return inspect(libs,filename,raw,legacy,joint,NativeRegistryCompilerCompanions.Scope.empty());
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean joint,NativeRegistryCompilerCompanions.Scope support)throws Exception {
        var javac=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diags=new DiagnosticCollector<JavaFileObject>();
        try(var fm=javac.getStandardFileManager(diags,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)javac.getTask(null,fm,diags,List.of("--release","8","-proc:none","-implicit:none"),null,NativeRegistryCompilerCompanions.units(input,support));
            var units=task.parse();task.analyze();
            for(var d:diags.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native registration subscriber attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var unit=units.iterator().next();check(NativeRegistryCompilerCompanions.isPrimary(unit,input));var root=new TreePath(unit);
            var edits=new ArrayList<Edit>();var roleMethods=new ArrayList<String>();var soundFactories=new HashSet<ExecutableElement>();
            var c=new Object(){
                Element symbol(TreePath p){return trees.getElement(p);}
                String nominal(TreePath p){return task.getTypes().erasure(trees.getTypeMirror(p)).toString();}
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String replacement){
                    if(!legacy)return;var old=span(t);
                    check(!old.contains("//")&&!old.contains("/*"));edits.add(new Edit(start(t),end(t),old,replacement));
                }
                TreePath annotationType(TreePath annot){
                    return child(annot,((AnnotationTree)annot.getLeaf()).getAnnotationType());
                }
                TreePath annotation(TreePath declaration,ModifiersTree m,String name){
                    TreePath out=null;var mp=child(declaration,m);
                    for(var a:m.getAnnotations()){
                        var ap=child(mp,a);
                        if(!nominal(annotationType(ap)).equals(name))continue;
                        check(out==null);out=ap;
                    }
                    return out;
                }
            };

            // Exactly one top-level or one nested declared automatic owner. All subscriber-local
            // methods are visible below; no inheritance or initialization-time side effects.
            check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
            var top=(ClassTree)unit.getTypeDecls().get(0);var topPath=child(root,top);
            var candidates=new ArrayList<TreePath>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree t,Void notUsed){
                    var p=getCurrentPath();
                    if(c.annotation(p,t.getModifiers(),SUB)!=null)candidates.add(p);
                    return super.visitClass(t,notUsed);
                }
            }.scan(unit,null);
            check(candidates.size()==1);
            var cp=candidates.get(0);var klass=(ClassTree)cp.getLeaf();
            var nested=klass!=top;
            boolean holdsSlots=joint&&c.annotation(cp,klass.getModifiers(),legacy?NativeObjectHolderJavacPair.OLD:NativeObjectHolderJavacPair.NEW)!=null;
            check(!nested||cp.getParentPath().getLeaf()==top);
            check(klass.getKind()==Tree.Kind.CLASS&&klass.getExtendsClause()==null&&klass.getImplementsClause().isEmpty()&&klass.getTypeParameters().isEmpty()&&
                (klass.getModifiers().getFlags().equals(nested?Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL):Set.of(Modifier.PUBLIC,Modifier.FINAL))||
                    (support.enabled()&&nested&&klass.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC))))&&
                klass.getModifiers().getAnnotations().size()==(holdsSlots?2:1));
            var ap=Objects.requireNonNull(c.annotation(cp,klass.getModifiers(),SUB));
            var annot=(AnnotationTree)ap.getLeaf();
            check(annot.getArguments().size()==(legacy?1:2));
            String modId=null;boolean modBus=false;
            for(var a:annot.getArguments()){
                check(a instanceof AssignmentTree);
                var assignment=(AssignmentTree)a;
                if(assignment.getVariable().toString().equals("modid")){
                    check(modId==null);
                    modId=NativeRegistryCompilerCompanions.string(child(child(ap,a),assignment.getExpression()),trees,support.enabled());
                    check(modId.matches("[a-z][a-z0-9_]{1,63}"));
                }else{
                    check(!legacy&&!modBus&&assignment.getVariable().toString().equals("bus"));
                    var target=c.symbol(child(child(ap,a),assignment.getExpression()));
                    check(target!=null&&target.getKind()==ElementKind.ENUM_CONSTANT&&target.getEnclosingElement().toString().equals(BUS)&&
                        target.getSimpleName().contentEquals("MOD"));
                    modBus=true;
                }
            }
            check(modId!=null&&(legacy||modBus));
            if(legacy){
                var at=c.span(annot);check(at.endsWith(")"));
                c.edit(annot,at.substring(0,at.length()-1)+", bus = "+MOD+")");
            }
            for(var i:unit.getImports()){
                var ip=child(child(root,i),i.getQualifiedIdentifier());
                var n=c.symbol(ip);
                if(legacy&&n!=null&&n.toString().equals(BEFORE)){
                    check(!i.isStatic()&&!i.getQualifiedIdentifier().toString().endsWith(".*"));c.edit(i.getQualifiedIdentifier(),AFTER);
                }
            }
            var fp=(TypeElement)c.symbol(cp);var low=fp.getSimpleName().toString();
            var kinds=new HashSet<String>();var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var node:klass.getMembers()){
                var p=child(cp,node);
                if(node instanceof VariableTree v){
                    var flags=v.getModifiers().getFlags();
                    var field=c.symbol(p);
                    if(holdsSlots&&flags.equals(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))){
                        // This field is independently validated by NativeObjectHolderJavacPair in the joint profile.
                        continue;
                    }
                    check(flags.equals(Set.of(Modifier.STATIC))||flags.equals(Set.of(Modifier.PRIVATE,Modifier.STATIC)));
                    check(v.getInitializer()==null&&v.getModifiers().getAnnotations().isEmpty()&&field.asType().getKind()==TypeKind.INT);
                    continue;
                }
                check(node instanceof MethodTree);var f=(MethodTree)node;
                if(f.getReturnType()==null){
                    // javac may expose the implicit constructor at this stage. Explicit constructors are out of scope.
                    check(c.end(f)<0);continue;
                }
                if(support.enabled()&&f.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                    f.getModifiers().getAnnotations().isEmpty()&&f.getBody()!=null){
                    var privateHelper=(ExecutableElement)c.symbol(p);
                    soundFactory(p,f,privateHelper,trees,support,modId,legacy);
                    check(soundFactories.add(privateHelper));
                    roleMethods.add("private-stock-sound:"+privateHelper);
                    continue;
                }
                check(f.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&f.getModifiers().getAnnotations().size()==1&&
                    f.getParameters().size()==1&&f.getThrows().isEmpty()&&f.getTypeParameters().isEmpty()&&f.getBody()!=null);
                var method=(ExecutableElement)c.symbol(p);
                check(method.getReturnType().getKind()==TypeKind.VOID);
                var a=c.annotation(p,f.getModifiers(),legacy?BEFORE:AFTER);
                check(a!=null&&((AnnotationTree)a.getLeaf()).getArguments().isEmpty());
                admitted.add(a.getLeaf());
                var parameter=method.getParameters().get(0).asType();
                check(parameter instanceof DeclaredType);var t=(DeclaredType)parameter;
                var roleType=t.getTypeArguments();
                check(t.asElement().toString().equals(REGISTER)&&roleType.size()==1&&
                    (ROLES.contains(roleType.get(0).toString())||(joint&&roleType.get(0).toString().equals("net.minecraft.util.SoundEvent"))));
                var role=roleType.get(0).toString();check(kinds.add(role));
                roleMethods.add(f.getName()+":"+role);
                if(legacy&&c.span(c.annotationType(a).getLeaf()).equals(BEFORE))c.edit(c.annotationType(a).getLeaf(),AFTER);
            }
            check(!kinds.isEmpty());
            new TreePathScanner<Void,Void>(){
                @Override public Void visitAnnotation(AnnotationTree t,Void n){
                    var p=getCurrentPath();var annotation=c.nominal(c.annotationType(p));
                    if(annotation.equals(legacy?BEFORE:AFTER))check(admitted.contains(t));
                    return super.visitAnnotation(t,n);
                }
                void checkManual(TreePath p){
                    var auth=c.symbol(p);
                    if(auth==null)return;
                    var e=auth.getEnclosingElement();if(e==null)return;
                    var owner=e.toString();
                    check(!owner.equals("net.minecraftforge.fml.common.eventhandler.EventBus")&&
                        !owner.equals("net.minecraftforge.eventbus.api.IEventBus")&&
                        !(owner.equals("net.minecraftforge.common.MinecraftForge")&&auth.getSimpleName().contentEquals("EVENT_BUS")));
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void n){
                    var p=getCurrentPath();checkManual(p);
                    if(soundFactories.contains(c.symbol(p))) {
                        check(t.getMethodSelect() instanceof IdentifierTree&&t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&
                            t.getArguments().get(0) instanceof LiteralTree l&&l.getValue() instanceof String key&&key.matches("[a-z0-9/._-]+"));
                    }
                    return super.visitMethodInvocation(t,n);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void n){
                    checkManual(getCurrentPath());check(!soundFactories.contains(c.symbol(getCurrentPath())));return super.visitMemberReference(t,n);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void n){
                    checkManual(getCurrentPath());return super.visitMemberSelect(t,n);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void n){
                    checkManual(getCurrentPath());return super.visitIdentifier(t,n);
                }
            }.scan(unit,null);
            return new Proof(List.copyOf(edits),low,fp.getQualifiedName().toString(),modId,List.copyOf(roleMethods));
        }
    }
    private static void soundFactory(TreePath path,MethodTree fn,ExecutableElement symbol,Trees trees,
                                     NativeRegistryCompilerCompanions.Scope scope,String namespace,boolean legacy) {
        String location="net.minecraft.util.ResourceLocation", sound="net.minecraft.util.SoundEvent";
        check(symbol.getReturnType().toString().equals(sound)&&symbol.getTypeParameters().isEmpty()&&
            symbol.getThrownTypes().isEmpty()&&symbol.getParameters().size()==1&&
            symbol.getParameters().get(0).asType().toString().equals("java.lang.String"));
        var b=child(path,fn.getBody());var statements=fn.getBody().getStatements();
        check(statements.size()==2&&statements.get(0) instanceof VariableTree&&statements.get(1) instanceof ReturnTree);
        var v=(VariableTree)statements.get(0);var vp=child(b,v);
        check(v.getInitializer() instanceof NewClassTree);
        var id=(NewClassTree)v.getInitializer();var ip=child(vp,id);
        constructor(ip,id,trees,location,List.of("java.lang.String","java.lang.String"));
        check(namespace.equals(NativeRegistryCompilerCompanions.string(child(ip,id.getArguments().get(0)),trees,scope.enabled()))&&
            plainRead(child(ip,id.getArguments().get(1)),trees,symbol.getParameters().get(0)));
        var ret=(ReturnTree)statements.get(1);check(ret.getExpression() instanceof MethodInvocationTree);
        var call=(MethodInvocationTree)ret.getExpression();var cp=child(child(b,ret),call);
        check(call.getArguments().size()==1&&call.getTypeArguments().isEmpty()&&call.getMethodSelect() instanceof MemberSelectTree);
        var selection=(MemberSelectTree)call.getMethodSelect();var selected=trees.getElement(cp);
        check(selected instanceof ExecutableElement);
        var registry=(ExecutableElement)selected;
        check(registry.getSimpleName().contentEquals("setRegistryName")&&
            registry.getEnclosingElement().toString().equals(legacy?
                "net.minecraftforge.registries.IForgeRegistryEntry.Impl":"net.minecraftforge.registries.ForgeRegistryEntry")&&
            registry.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
            registry.getParameters().size()==1&&registry.getParameters().get(0).asType().toString().equals(location));
        var local=trees.getElement(vp);
        check(plainRead(child(cp,call.getArguments().get(0)),trees,local)&&selection.getExpression() instanceof NewClassTree);
        var fresh=(NewClassTree)selection.getExpression();var fp=child(child(cp,selection),fresh);
        constructor(fp,fresh,trees,sound,List.of(location));
        check(plainRead(child(fp,fresh.getArguments().get(0)),trees,local));
    }

    private static boolean plainRead(TreePath path,Trees trees,Element symbol) {
        return path.getLeaf() instanceof IdentifierTree&&Objects.equals(trees.getElement(path),symbol);
    }

    private static void constructor(TreePath path,NewClassTree node,Trees trees,String owner,List<String> args) {
        check(node.getClassBody()==null&&node.getEnclosingExpression()==null&&node.getArguments().size()==args.size()&&node.getTypeArguments().isEmpty()&&
            trees.getElement(path) instanceof ExecutableElement ctor&&ctor.getEnclosingElement().toString().equals(owner)&&
            ctor.getParameters().stream().map(p->p.asType().toString()).toList().equals(args));
    }

    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected one closed native automatic Block/Item registry subscriber; mixed/manual/initialized owners are held");}
}
