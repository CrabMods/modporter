package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Emits only a registration unit; accepts a compiler-issued current target block holder. */
final class NativeTargetTileRegistrationSource {
    private static final String BLOCK="net.minecraft.block.Block";
    private static final String TILE="net.minecraft.tileentity.TileEntity";
    private static final String TYPE="net.minecraft.tileentity.TileEntityType";
    private static final String REGISTER="net.minecraftforge.registries.DeferredRegister";
    private static final String REGOBJ="net.minecraftforge.fml.RegistryObject";
    private static final String FORGE="net.minecraftforge.registries.ForgeRegistries";
    private static final String LOADING="net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";

    record Plan(String relative,String source,String targetBlockHolder,NativeLinkedTileCallback.Output tick,NativeLinkedTileBlockFactory.Output factory) {}
    private record Inspection(Holder holder,NativeLinkedTileCallback.Shape tick, NativeLinkedTileBlockFactory.Anchor block) {}
    private record Holder(String owner,String field) {}

    static Plan generate(List<Path> cp,Map<String,String> target,NativeLegacyTileRegistrationGraph.Legacy legacy)throws Exception {
        return generate(cp,target,legacy,null);
    }

    static Plan generate(List<Path> cp,Map<String,String> target,NativeLegacyTileRegistrationGraph.Legacy legacy,NativeLinkedTileCallback.Shape original)throws Exception {
        return generate(cp,target,legacy,original,false);
    }

    static Plan generate(List<Path> cp,Map<String,String> target,NativeLegacyTileRegistrationGraph.Legacy legacy,NativeLinkedTileCallback.Shape original,boolean withFactory)throws Exception {
        var before=compile(cp,target,legacy,null,original==null?-1:1,withFactory);
        var holder=before.holder();
        var tick=original==null?null:NativeLinkedTileCallback.rewrite(original,before.tick(),target);
        var full=legacy.tile();
        int i=full.lastIndexOf('.');
        check(i>0,"Generated registration owner requires a named package");
        String pkg=full.substring(0,i), simple=full.substring(i+1);
        String generated="ModPorterTileType_"+simple;
        String qualified=pkg+"."+generated;
        String rkey[]=legacy.tileId().split(":",2);
        String body="package "+pkg+";\n\n"
            +"import net.minecraft.tileentity.TileEntityType;\n"
            +"import net.minecraftforge.fml.RegistryObject;\n"
            +"import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;\n"
            +"import net.minecraftforge.registries.DeferredRegister;\n"
            +"import net.minecraftforge.registries.ForgeRegistries;\n\n"
            +"public final class "+generated+" {\n"
            +"    private static final DeferredRegister<TileEntityType<?>> TYPES = DeferredRegister.create(ForgeRegistries.TILE_ENTITIES, \""+rkey[0]+"\");\n"
            +"    public static final RegistryObject<TileEntityType<"+full+">> TYPE = TYPES.register(\""+rkey[1]+"\",\n"
            +"        () -> TileEntityType.Builder.create("+generated+"::instantiate, "+holder.owner+"."+holder.field+".get()).build(null));\n"
            +"    private "+generated+"() {}\n"
            +"    private static "+full+" instantiate() { return new "+full+"(TYPE.get()); }\n"
            +"    public static void bind() { TYPES.register(FMLJavaModLoadingContext.get().getModEventBus()); }\n"
            +"}\n";
        var after=new LinkedHashMap<>(target);
        check(after.put(generated+".java",body)==null,"Generated source filename already exists");
        if(tick!=null)after.put(tick.filename(),tick.text());
        var factory=withFactory?NativeLinkedTileBlockFactory.rewrite(before.block(),legacy,target,qualified):null;
        if(factory!=null)after.put(factory.filename(),factory.text());
        var second=compile(cp,after,legacy,qualified,original==null?-1:2,withFactory);
        if(tick!=null)NativeLinkedTileCallback.same(original,second.tick());
        check(holder.equals(second.holder()),"The emitted unit changes the authenticated block-holder binding");
        return new Plan(qualified.replace('.','/')+".java",body,holder.owner+"."+holder.field,tick,factory);
    }

    private static Inspection compile(List<Path> cp,Map<String,String> units,NativeLegacyTileRegistrationGraph.Legacy legacy,String generated,int phase,boolean withFactory)throws Exception {
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var sources=new ArrayList<JavaFileObject>();
            for (var e:units.entrySet()) sources.add(NativeRegistryCompilerCompanions.unit(e.getKey(),e.getValue()));
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,sources);
            var parsed=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Target tile/block graph attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var block=task.getElements().getTypeElement(legacy.block());
            var tile=task.getElements().getTypeElement(legacy.tile());
            var nativeBlock=task.getElements().getTypeElement(BLOCK);
            var nativeTile=task.getElements().getTypeElement(TILE);
            check(block!=null&&tile!=null&&trees.getPath(block)!=null&&trees.getPath(tile)!=null&&nativeBlock!=null&&nativeTile!=null&&
                trees.getPath(nativeBlock)==null&&trees.getPath(nativeTile)==null&&task.getTypes().isSubtype(block.asType(),nativeBlock.asType())&&
                task.getTypes().isSameType(tile.getSuperclass(),nativeTile.asType()),"Exact paired target Block/TileEntity source is missing");
            check(block.getModifiers().contains(Modifier.PUBLIC)&&tile.getModifiers().contains(Modifier.PUBLIC),"Transformed nominal owner must be accessible");
            var ctors=tile.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x&&x.getKind()==ElementKind.CONSTRUCTOR)
                .map(e->(ExecutableElement)e).toList();
            check(ctors.size()==1,"Target TileEntity must expose one explicit injectable type constructor");
            var ctor=ctors.get(0);
            check(ctor.getModifiers().contains(Modifier.PUBLIC)&&ctor.getParameters().size()==1&&
                ctor.getParameters().get(0).asType() instanceof DeclaredType d&&d.asElement().toString().equals(TYPE)
                &&d.getTypeArguments().size()==1&&(d.getTypeArguments().get(0) instanceof WildcardType w&&w.getExtendsBound()==null&&w.getSuperBound()==null
                ||task.getTypes().isSameType(d.getTypeArguments().get(0),tile.asType())),"Wrong target TileEntityType constructor role");
            var ctorPath=trees.getPath(ctor);var ctorTree=(MethodTree)ctorPath.getLeaf();var ctorBody=ctorTree.getBody();
            check(ctorBody!=null&&ctorBody.getStatements().size()==1&&ctorBody.getStatements().get(0) instanceof ExpressionStatementTree,
                "Additional constructor effects require separate proof");
            var statement=(ExpressionStatementTree)ctorBody.getStatements().get(0);
            var sp=child(child(child(ctorPath,ctorBody),statement),statement.getExpression());
            check(sp.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect().toString().equals("super")&&
                call.getArguments().size()==1&&ctor.getParameters().get(0).equals(trees.getElement(child(sp,call.getArguments().get(0)))),
                "Target TileEntity constructor does not forward the issued type unchanged");
            nativeCall(trees,sp,TILE,"<init>");
            var holdings=new ArrayList<Holder>();
            Set<String> seenBus=new HashSet<>();
            for(var unit:parsed)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                String literal(TreePath p){
                    if(p.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof String value)return value;
                    throw new IllegalArgumentException("Expected a literal current target block registry key");
                }
                boolean nativeTileRegistry(Element e){
                    if(e==null||e.getKind()!=ElementKind.FIELD||trees.getPath(e.getEnclosingElement())!=null)return false;
                    String owner=e.getEnclosingElement().toString(), name=e.getSimpleName().toString();
                    return owner.equals(FORGE)&&name.equals("TILE_ENTITIES")||
                        owner.equals("net.minecraft.util.registry.Registry")&&name.equals("BLOCK_ENTITY_TYPE");
                }
                boolean isEmittedOwner(TreePath p){
                    if(generated==null)return false;
                    for(var q=p;q!=null;q=q.getParentPath())if(q.getLeaf() instanceof ClassTree){
                        var e=sym(q);
                        if(e instanceof TypeElement type&&type.getQualifiedName().contentEquals(generated))return true;
                    }
                    return false;
                }
                void rejectExistingTileRegistry(TreePath p){
                    if(nativeTileRegistry(sym(p)))check(isEmittedOwner(p),
                        "Selected target inputs already contain a native tile registry path; do not issue a second type attachment");
                }
                @Override public Void visitMemberSelect(MemberSelectTree x,Void ignored){
                    rejectExistingTileRegistry(getCurrentPath());return super.visitMemberSelect(x,ignored);
                }
                @Override public Void visitIdentifier(IdentifierTree x,Void ignored){
                    rejectExistingTileRegistry(getCurrentPath());return super.visitIdentifier(x,ignored);
                }
                @Override public Void visitVariable(VariableTree a,Void ignored){
                    var p=getCurrentPath();var symbol=sym(p);
                    if(symbol instanceof VariableElement field&&field.getKind()==ElementKind.FIELD&&
                        field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&
                        field.asType() instanceof DeclaredType object&&object.asElement().toString().equals(REGOBJ)&&
                        object.getTypeArguments().size()==1&&object.getTypeArguments().get(0).toString().equals(BLOCK)&&
                        a.getInitializer() instanceof MethodInvocationTree register){
                        var reg=child(p,register);
                        if(sym(reg) instanceof ExecutableElement ex&&ex.getEnclosingElement().toString().equals(REGISTER)&&
                            ex.getSimpleName().contentEquals("register")&&register.getArguments().size()==2&&
                            register.getArguments().get(1) instanceof MemberReferenceTree maker&&maker.getMode()==MemberReferenceTree.ReferenceMode.NEW&&
                            sym(child(reg,maker)) instanceof ExecutableElement ref&&block.equals(ref.getEnclosingElement())&&ref.getParameters().isEmpty()){
                            nativeCall(trees,reg,REGISTER,"register");
                            var holder=sym(qualifiedReceiver(reg,register));
                            check(holder instanceof VariableElement h&&h.getKind()==ElementKind.FIELD&&
                                h.getEnclosingElement().equals(field.getEnclosingElement())&&h.asType() instanceof DeclaredType raw&&raw.asElement().toString().equals(REGISTER)
                                &&raw.getTypeArguments().size()==1&&raw.getTypeArguments().get(0).toString().equals(BLOCK)&&h.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)),
                                "Target block holder does not come from its exact owned deferred registry");
                            var d=trees.getPath(holder);var def=(VariableTree)d.getLeaf();var init=child(d,def.getInitializer());
                            check(init.getLeaf() instanceof MethodInvocationTree,"Target Block deferred registry factory is not present");
                            var create=(MethodInvocationTree)init.getLeaf();
                            nativeCall(trees,init,REGISTER,"create");
                            check(create.getArguments().size()==2,"Expected exact Forge block registry with literal namespace");
                            var forge=sym(child(init,create.getArguments().get(0)));
                            check(forge!=null&&forge.getSimpleName().contentEquals("BLOCKS")&&forge.getEnclosingElement().toString().equals(FORGE)&&
                                trees.getPath(forge.getEnclosingElement())==null,"Target holder is not bound to actual native Forge BLOCKS");
                            String id=literal(child(init,create.getArguments().get(1)))+":"+literal(child(reg,register.getArguments().get(0)));
                            check(legacy.blockId().equals(id),"Target registered block ID differs from the original compiler-issued block ownership");
                            var holderOwner=(TypeElement)field.getEnclosingElement();
                            check(holderOwner.getModifiers().contains(Modifier.PUBLIC),"Inaccessible registered block holder");
                            verifyBus(trees,trees.getPath(holderOwner),holder,seenBus);
                            holdings.add(new Holder(holderOwner.getQualifiedName().toString(),field.getSimpleName().toString()));
                        }
                    }
                    return super.visitVariable(a,ignored);
                }
            }.scan(unit,null);
            check(holdings.size()==1,"Expected one unique paired target block supplier and registry ID");
            if(generated!=null){
                var type=task.getElements().getTypeElement(generated);
                check(type!=null&&trees.getPath(type)!=null,"Generated registration unit was not present in the target compiler");
                Set<String> nativeMembers=new HashSet<>();
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void value){
                        var e=trees.getElement(getCurrentPath());
                        if(e instanceof ExecutableElement m&&trees.getPath(m.getEnclosingElement())==null)
                            nativeMembers.add(m.getEnclosingElement()+":"+m.getSimpleName());
                        return super.visitMethodInvocation(call,value);
                    }
                }.scan(trees.getPath(type),null);
                check(nativeMembers.containsAll(Set.of(REGISTER+":create",REGISTER+":register",REGOBJ+":get",
                    TYPE+".Builder:create",TYPE+".Builder:build",LOADING+":getModEventBus")),
                    "Generated registration stage failed its native postimage symbol checks");
            }
            return new Inspection(holdings.get(0),phase<0?null:NativeLinkedTileCallback.read(task,tile,units,phase),
                withFactory?NativeLinkedTileBlockFactory.inspect(task,block,tile,units,generated):null);
        }
    }

    private static void verifyBus(Trees t,TreePath owner,Element holder,Set<String> used){
        check(used.add(owner.getLeaf().toString()+"#"+holder.getSimpleName()),"Ambiguous repeated target registry owner");
        var exact=new int[1];
        new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree c,Void p){
                var q=getCurrentPath();
                if(c.getMethodSelect() instanceof MemberSelectTree&&holder.equals(t.getElement(qualifiedReceiver(q,c)))&&c.getArguments().size()==1){
                    nativeCall(t,q,REGISTER,"register");
                    var bus=child(q,c.getArguments().get(0));nativeCall(t,bus,LOADING,"getModEventBus");
                    var ctx=qualifiedReceiver(bus,(MethodInvocationTree)bus.getLeaf());nativeCall(t,ctx,LOADING,"get");
                    exact[0]++;
                }
                return super.visitMethodInvocation(c,p);
            }
        }.scan(owner,null);
        check(exact[0]==1,"Expected one exact target block binding to its native FML mod bus");
    }

    private static void nativeCall(Trees t,TreePath p,String owner,String n){
        var m=t.getElement(p);
        check(m instanceof ExecutableElement e&&e.getEnclosingElement().toString().equals(owner)&&e.getSimpleName().contentEquals(n)
            &&t.getPath(e.getEnclosingElement())==null,"Wrong pinned target binding: "+owner+"."+n);
    }
    private static TreePath qualifiedReceiver(TreePath p,MethodInvocationTree c){
        check(c.getMethodSelect() instanceof MemberSelectTree,"Expected a qualified registry expression");
        var m=(MemberSelectTree)c.getMethodSelect();return child(child(p,m),m.getExpression());
    }
    private static TreePath child(TreePath p,Tree value){return new TreePath(p,Objects.requireNonNull(value));}
    private static void check(boolean b,String why){if(!b)throw new IllegalArgumentException(why);}
}
