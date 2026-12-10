package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Types;
import javax.tools.*;

/** Historical ABI proof and mechanical source-token preview only. It never installs an issuer or writes a project. */
public final class TypedBiomeEventFamilyProof {
    private static final String EVENT="net.minecraftforge.event.world.BiomeLoadingEvent";
    private static final String CATEGORY="net.minecraft.world.level.biome.Biome.BiomeCategory";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String TARGET_EVENT="com.modporter.compat.biomeoccurrence.LegacyBiomeLoadingEvent";
    private static final String TARGET_CATEGORY="com.modporter.compat.biomeoccurrence.LegacyBiomeCategory";
    private static final String FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String EVENT_BUS="81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9";
    private static final String PATCHED_GAME="fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180";
    private static final String VANILLA_GAME="21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be";
    private static final String LOC="net.minecraft.resources.ResourceLocation";
    private static final String CLIMATE="net.minecraft.world.level.biome.Biome.ClimateSettings";
    private static final String EFFECTS="net.minecraft.world.level.biome.BiomeSpecialEffects";
    private static final String GEN="net.minecraftforge.common.world.BiomeGenerationSettingsBuilder";
    private static final String SPAWN="net.minecraftforge.common.world.MobSpawnSettingsBuilder";
    private static final Map<String,String> HISTORICAL_ACCESSORS=Map.of(
        "getName","()->"+LOC,"getCategory","()->"+CATEGORY,"getClimate","()->"+CLIMATE,
        "getEffects","()->"+EFFECTS,"getGeneration","()->"+GEN,"getSpawns","()->"+SPAWN,
        "setCategory","("+CATEGORY+")->void","setClimate","("+CLIMATE+")->void","setEffects","("+EFFECTS+")->void");
    private static final Set<String> ENUM_FIELDS=Set.of("NONE","TAIGA","EXTREME_HILLS","JUNGLE","MESA","PLAINS",
        "SAVANNA","ICY","THEEND","BEACH","FOREST","OCEAN","DESERT","RIVER","SWAMP","MUSHROOM","NETHER","UNDERGROUND","MOUNTAIN");
    private TypedBiomeEventFamilyProof(){}

    public record Edit(int start,int end,String original,String replacement){}
    public record FilePlan(String path,String sourceSha,List<Edit> edits) {
        public FilePlan{edits=List.copyOf(edits);}
        public String preview(String unchangedSource){
            require(TypedDictionaryProof.textSha(unchangedSource).equals(sourceSha),"old source snapshot drift");
            var out=new StringBuilder(unchangedSource);
            for(int j=edits.size()-1;j>=0;j--){
                var patch=edits.get(j);
                require(unchangedSource.substring(patch.start(),patch.end()).equals(patch.original()),"old token drift");
                out.replace(patch.start(),patch.end(),patch.replacement());
            }
            return out.toString();
        }
    }
    public record Family(List<FilePlan> files,List<String> roots,List<String> methods,
                         List<String> callEdges,List<String> nativeAccessors,List<String> publicAbiHolds){
        public Family {files=List.copyOf(files);roots=List.copyOf(roots);methods=List.copyOf(methods);
            callEdges=List.copyOf(callEdges);nativeAccessors=List.copyOf(nativeAccessors);publicAbiHolds=List.copyOf(publicAbiHolds);}
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
    private static final class Snapshot extends SimpleJavaFileObject{
        final Path path;final String text;
        Snapshot(Path path,String text){super(path.toUri(),Kind.SOURCE);this.path=path;this.text=text;}
        @Override public CharSequence getCharContent(boolean unused){return text;}
    }

    /** The provider supplies the manifest fingerprint from explicit operator evidence, not from the source tree. */
    public static Family proveApproved(Path sourceRoot,Path explicitArtifactManifest,String independentlyApprovedSha)throws Exception {
        require(independentlyApprovedSha!=null&&independentlyApprovedSha.matches("[0-9a-f]{64}")&&
                explicitArtifactManifest.isAbsolute()&&explicitArtifactManifest.equals(explicitArtifactManifest.toRealPath())&&
                Files.isRegularFile(explicitArtifactManifest,LinkOption.NOFOLLOW_LINKS)&&Files.size(explicitArtifactManifest)<=65536&&
                independentlyApprovedSha.equals(TypedDictionaryProof.sha(explicitArtifactManifest)),
                "original event classpath manifest not approved");
        var plan=prove(sourceRoot,explicitArtifactManifest);
        require(independentlyApprovedSha.equals(TypedDictionaryProof.sha(explicitArtifactManifest)),"manifest changed during proof");
        return plan;
    }

    private static Family prove(Path sourceRoot,Path explicitArtifactManifest)throws Exception {
        require(Files.isDirectory(sourceRoot,LinkOption.NOFOLLOW_LINKS),"missing original sources");
        var root=sourceRoot.toRealPath();
        require(root.equals(sourceRoot.toAbsolutePath().normalize()),"ambiguous original source root");
        var classpath=verifiedClasspath(explicitArtifactManifest);
        var snapshot=new LinkedHashMap<Path,Snapshot>();long bytes=0;
        try(var walk=Files.walk(root)){
            var paths=walk.sorted().limit(12001).toList();
            require(paths.size()<=12000&&paths.stream().noneMatch(Files::isSymbolicLink),"ambiguous source closure");
            for(var path:paths)if(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&path.toString().endsWith(".java")){
                var n=Files.size(path);bytes+=n;
                require(n<=4_000_000&&bytes<=32_000_000&&snapshot.size()<2500,"unbounded source closure");
                var text=Files.readString(path,StandardCharsets.UTF_8);
                require(text.getBytes(StandardCharsets.UTF_8).length==n,"source changed while snapping");
                snapshot.put(path,new Snapshot(path,text));
            }
        }
        var plan=analyze(root,snapshot,classpath);
        require(classpath.equals(verifiedClasspath(explicitArtifactManifest)),"old classpath changed during source proof");
        return plan;
    }

    // Same authenticated JDK lane for byte-exact in-memory source snapshots, without writing fixtures to disk.
    static Family proveSnapshots(Map<String,String> sources,Path explicitArtifactManifest)throws Exception {
        require(sources!=null&&!sources.isEmpty()&&sources.size()<=2500,"invalid old snapshot input");
        var root=Path.of("/modporter-reviewed-source");
        var snapshot=new LinkedHashMap<Path,Snapshot>();long total=0L;
        for(var row:new TreeMap<>(sources).entrySet()) {
            var rel=Path.of(row.getKey());
            require(!rel.isAbsolute()&&rel.normalize().equals(rel)&&!rel.startsWith("..")&&rel.toString().endsWith(".java"),
                "ambiguous old source snapshot identity");
            long bytes=row.getValue().getBytes(StandardCharsets.UTF_8).length;total+=bytes;
            require(bytes<=4_000_000&&total<=32_000_000,"old source over budget");
            var path=root.resolve(rel);
            snapshot.put(path,new Snapshot(path,row.getValue()));
        }
        return analyze(root,snapshot,verifiedClasspath(explicitArtifactManifest));
    }
    private static Family analyze(Path root,Map<Path,Snapshot> snapshot,List<Path> classpath)throws Exception {
        require(!snapshot.isEmpty(),"empty original source closure");
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var jdk=ToolProvider.getSystemJavaCompiler();require(jdk!=null,"JDK required");
        try(var mm=jdk.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            mm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            mm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            return analyzeAttributed(root,snapshot,(JavacTask)jdk.getTask(null,mm,diagnostics,
                List.of("--release","17","-proc:none","-implicit:none"),null,snapshot.values()),diagnostics);
        }
    }

    private static Family analyzeAttributed(Path root,Map<Path,Snapshot> snapshot,JavacTask task,
              DiagnosticCollector<JavaFileObject> diagnostics) throws java.io.IOException {

            var units=new ArrayList<CompilationUnitTree>();task.parse().forEach(units::add);
            task.analyze();
            var errors=diagnostics.getDiagnostics().stream().filter(d->d.getKind()==Diagnostic.Kind.ERROR).toList();
            require(errors.isEmpty(),"unresolved original source closure: "+errors.size()+
                (errors.isEmpty()?"":"; "+errors.get(0).getMessage(Locale.ROOT)));
            var trees=Trees.instance(task);
            var types=task.getTypes();var elements=task.getElements();
            for(var fq:List.of(EVENT,CATEGORY,SUBSCRIBE,SUBSCRIBER,FML_BUS)){
                var owner=elements.getTypeElement(fq);
                require(owner!=null&&trees.getPath(owner)==null,"old owner is not exact binary "+fq);
            }

            var methods=new LinkedHashMap<ExecutableElement,Boolean>();
            var graph=new LinkedHashMap<ExecutableElement,Set<ExecutableElement>>();
            var inventory=new TreeSet<String>();var out=new ArrayList<FilePlan>();
            for(var unit:units) {
                var path=Path.of(unit.getSourceFile().toUri()).toAbsolutePath().normalize();
                require(snapshot.containsKey(path),"non-approved source unit");
                var s=snapshot.get(path).text;String rel=root.relativize(path).toString();
                var edits=new ArrayList<Edit>();
                new TreePathScanner<Void,Void>() {
                    private ExecutableElement inMethod;
                    private int deferredLambdaDepth;
                    private boolean inProvenMethod(){return inMethod!=null&&methods.containsKey(inMethod)&&deferredLambdaDepth==0;}
                    private void patch(Tree node,String replacement,boolean importTree){
                        var positions=trees.getSourcePositions();
                        var begin=positions.getStartPosition(unit,node);var end=positions.getEndPosition(unit,node);
                        require(begin>=0&&end>begin&&end<=s.length(),"uncertain source span "+rel);
                        var token=s.substring((int)begin,(int)end);
                        // Never replace arbitrary statements, Unicode escape spellings, or comments inside a token.
                        require(importTree?token.matches("import[ \\t]+[A-Za-z0-9_.]+[ \\t]*;"):
                            token.matches("[A-Za-z_$][A-Za-z0-9_$.]*"),"unsupported token spelling "+rel);
                        edits.add(new Edit((int)begin,(int)end,token,replacement));
                    }
                    private boolean declared(TreePath target,String fq){return owner(trees.getElement(target)).equals(fq);}
                    @Override public Void visitImport(ImportTree node,Void ignored){
                        var text=node.getQualifiedIdentifier().toString();
                        if(text.equals(EVENT)||text.equals(CATEGORY)){
                            var p=new TreePath(getCurrentPath(),node.getQualifiedIdentifier());
                            require(!node.isStatic()&&declared(p,text),"unattributed historical import "+rel);
                            patch(node,"",true);
                        } else require(!text.startsWith(EVENT+".")&&!text.startsWith(CATEGORY+".")&&
                                       !text.equals("net.minecraftforge.event.world.*"),
                                       "unchecked historical import "+rel);
                        return null;
                    }
                    @Override public Void visitClass(ClassTree node,Void ignored){
                        var type=owner(trees.getElement(getCurrentPath()));
                        require(!Set.of(EVENT,CATEGORY,TARGET_EVENT,TARGET_CATEGORY,SUBSCRIBE,SUBSCRIBER,FML_BUS).contains(type),"historical owner shadow "+rel);
                        return super.visitClass(node,ignored);
                    }
                    @Override public Void visitMethod(MethodTree node,Void ignored){
                        var original=inMethod;inMethod=(ExecutableElement)trees.getElement(getCurrentPath());
                        if(inMethod!=null&&legacy(inMethod.asType(),0)){
                            var pars=inMethod.getParameters();
                            var annotations=inMethod.getAnnotationMirrors();
                            boolean subscribed=annotations.stream().anyMatch(a->owner(a.getAnnotationType().asElement()).equals(SUBSCRIBE));
                            require(inMethod.getKind()==ElementKind.METHOD&&inMethod.getModifiers().contains(Modifier.STATIC)&&
                                inMethod.getReturnType().getKind()==TypeKind.VOID&&node.getBody()!=null&&
                                pars.stream().filter(p->qualified(p.asType(),types).equals(EVENT)).count()==1&&
                                pars.stream().allMatch(p->qualified(p.asType(),types).equals(EVENT)||!legacy(p.asType(),0)),
                                "unreviewed event method boundary "+rel+" "+node.getName());
                            if(subscribed)require(pars.size()==1&&inMethod.getModifiers().contains(Modifier.PUBLIC)&&
                                forgeGlobalSubscriber(inMethod,elements),"historical listener not a proven Forge global registration "+rel);
                            methods.put(inMethod,subscribed);
                        }
                        try{return super.visitMethod(node,ignored);}finally{inMethod=original;}
                    }
                    @Override public Void visitLambdaExpression(LambdaExpressionTree node,Void ignored){
                        ++deferredLambdaDepth;
                        try{return super.visitLambdaExpression(node,ignored);}finally{--deferredLambdaDepth;}
                    }
                    @Override public Void visitVariable(VariableTree node,Void ignored){
                        var member=trees.getElement(getCurrentPath());
                        if(member!=null&&member.getKind().isField())
                            require(!legacy(member.asType(),0),"external event field ABI "+rel);
                        return super.visitVariable(node,ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree node,Void ignored){
                        var member=trees.getElement(getCurrentPath());
                        require(member==null||!legacy(member.asType(),0),"unproved event method reference "+rel);
                        return super.visitMemberReference(node,ignored);
                    }
                    @Override public Void visitNewClass(NewClassTree node,Void ignored){
                        var member=trees.getElement(getCurrentPath());
                        require(member==null||!(legacy(member.asType(),0)||owner(member.getEnclosingElement()).equals(EVENT)),
                                "historical event constructor/identity "+rel);
                        return super.visitNewClass(node,ignored);
                    }
                    private boolean boundedCategoryValue(TreePath valuePath){
                        Tree value=valuePath.getLeaf();
                        var above=valuePath.getParentPath();
                        while(above!=null&&above.getLeaf() instanceof ParenthesizedTree){
                            value=above.getLeaf();above=above.getParentPath();
                        }
                        if(above==null)return false;
                        if(above.getLeaf() instanceof BinaryTree equality&&
                                Set.of(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO).contains(equality.getKind())){
                            var other=equality.getLeftOperand()==value?equality.getRightOperand():equality.getLeftOperand();
                            var t=trees.getTypeMirror(new TreePath(above,other));
                            return t!=null&&qualified(t,types).equals(CATEGORY);
                        }
                        if(above.getLeaf() instanceof MethodInvocationTree call&&call.getArguments().size()==1&&call.getArguments().get(0)==value){
                            var method=trees.getElement(new TreePath(above,call.getMethodSelect()));
                            return method instanceof ExecutableElement setter&&owner(setter.getEnclosingElement()).equals(EVENT)&&
                                setter.getSimpleName().contentEquals("setCategory")&&abi(setter,types).equals(HISTORICAL_ACCESSORS.get("setCategory"));
                        }
                        return false;
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                        var select=new TreePath(getCurrentPath(),call.getMethodSelect());
                        var el=trees.getElement(select);
                        if(el instanceof ExecutableElement callee){
                            var enclosing=owner(callee.getEnclosingElement());
                            var name=callee.getSimpleName().toString();
                            var actual=abi(callee,types);
                            if(call.getMethodSelect() instanceof MemberSelectTree selection){
                                var receiver=trees.getTypeMirror(new TreePath(select,selection.getExpression()));
                                require(receiver==null||!qualified(receiver,types).equals(CATEGORY),
                                    "unproved old category identity/method operation "+rel+" "+name);
                            }
                            boolean legacyArgument=call.getArguments().stream().anyMatch(a->
                                legacy(trees.getTypeMirror(new TreePath(getCurrentPath(),a)),0));
                            if(enclosing.equals(EVENT)){
                                require(HISTORICAL_ACCESSORS.getOrDefault(name,"").equals(actual)&&inProvenMethod(),
                                    "unsupported or escaped original Forge event accessor "+rel+" "+name);
                                if(name.equals("getCategory"))
                                    require(boundedCategoryValue(getCurrentPath()),"unreviewed category value escape "+rel);
                                inventory.add(name+actual);
                            }else if(legacy(callee.asType(),0)||legacyArgument){
                                require(trees.getPath(callee)!=null&&inProvenMethod()&&legacy(callee.asType(),0),
                                    "foreign or unchecked ABI edge "+rel+" "+callee);
                                graph.computeIfAbsent(inMethod,k->new LinkedHashSet<>()).add(callee);
                            }else if(name.equals("getClass")&&call.getMethodSelect() instanceof MemberSelectTree qualified){
                                require(!legacy(trees.getTypeMirror(new TreePath(select,qualified.getExpression())),0),"old event reflection "+rel);
                            }
                        }
                        return super.visitMethodInvocation(call,ignored);
                    }
                    @Override public Void visitLiteral(LiteralTree node,Void ignored){
                        if(node.getValue() instanceof String literal)require(!literal.equals(EVENT)&&!literal.equals(CATEGORY)&&
                            !literal.equals(CATEGORY.replace(".BiomeCategory","$BiomeCategory")),"lexical reflection target "+rel);
                        return super.visitLiteral(node,ignored);
                    }
                    private boolean exactEventValueUse(IdentifierTree id){
                        var parent=getCurrentPath().getParentPath();
                        if(parent==null)return false;
                        if(parent.getLeaf() instanceof MemberSelectTree select&&select.getExpression()==id){
                            var enclosing=parent.getParentPath();
                            if(enclosing==null||!(enclosing.getLeaf() instanceof MethodInvocationTree call)||call.getMethodSelect()!=select)return false;
                            var method=trees.getElement(parent);
                            return method instanceof ExecutableElement m&&owner(m.getEnclosingElement()).equals(EVENT);
                        }
                        if(parent.getLeaf() instanceof MethodInvocationTree call&&call.getArguments().stream().anyMatch(a->a==id)){
                            var method=trees.getElement(new TreePath(parent,call.getMethodSelect()));
                            return method instanceof ExecutableElement m&&trees.getPath(m)!=null&&legacy(m.asType(),0);
                        }
                        if(parent.getLeaf() instanceof BinaryTree comparison&&Set.of(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO).contains(comparison.getKind())){
                            var other=comparison.getLeftOperand()==id?comparison.getRightOperand():comparison.getLeftOperand();
                            return other.getKind()==Tree.Kind.NULL_LITERAL;
                        }
                        return false;
                    }
                    @Override public Void visitIdentifier(IdentifierTree node,Void ignored){
                        var element=trees.getElement(getCurrentPath());
                        if(element instanceof VariableElement v&&qualified(v.asType(),types).equals(EVENT))
                            require(inProvenMethod()&&exactEventValueUse(node),"old event value escaped the supported typed receiver/helper boundary "+rel);
                        var name=owner(element);
                        if(name.equals(EVENT)||name.equals(CATEGORY)){
                            require(inProvenMethod(),"historical type appeared outside a verified callback/helper "+rel);
                            patch(node,name.equals(EVENT)?TARGET_EVENT:TARGET_CATEGORY,false);
                            return null;
                        }
                        return super.visitIdentifier(node,ignored);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree node,Void ignored){
                        var e=trees.getElement(getCurrentPath());var name=owner(e);
                        if(node.getIdentifier().contentEquals("class")){
                            require(!legacy(trees.getTypeMirror(new TreePath(getCurrentPath(),node.getExpression())),0),"observed old class identity "+rel);
                        }
                        if(e!=null&&owner(e.getEnclosingElement()).equals(CATEGORY)&&e.getKind()==ElementKind.ENUM_CONSTANT)
                            require(ENUM_FIELDS.contains(e.getSimpleName().toString())&&boundedCategoryValue(getCurrentPath()),
                                "unreviewed old enum field or escape "+rel);
                        if(name.equals(EVENT)||name.equals(CATEGORY)){
                            require(inProvenMethod(),"historical type appeared outside a verified callback/helper "+rel);
                            patch(node,name.equals(EVENT)?TARGET_EVENT:TARGET_CATEGORY,false);
                            return null;
                        }
                        return super.visitMemberSelect(node,ignored);
                    }
                }.scan(unit,null);
                if(!edits.isEmpty()){
                    edits.sort(Comparator.comparingInt(Edit::start));
                    int end=0;
                    for(var e:edits){require(e.start()>=end,"overlapping typed plans "+rel);end=e.end();}
                    out.add(new FilePlan(rel,TypedDictionaryProof.textSha(s),edits));
                }
            }
            // Resolve the closed, acyclic-or-cyclic local helper graph only after all authored units were visited.
            require(!methods.isEmpty()||out.isEmpty(),"old event types exist without a supported ABI root");
            var roots=methods.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).toList();
            var work=new ArrayDeque<>(roots);var declaredReachable=new HashSet<ExecutableElement>();
            while(!work.isEmpty()){
                var at=work.removeFirst();
                if(declaredReachable.add(at))for(var to:graph.getOrDefault(at,Set.of())){
                    require(methods.containsKey(to),"reachable helper is outside verified historical ABI "+to);
                    work.addLast(to);
                }
            }
            require(declaredReachable.equals(methods.keySet()),"disconnected old event signature must not be rewritten");
            var stableEdges=new TreeSet<String>();
            graph.forEach((k,v)->v.forEach(end->stableEdges.add(label(k,types)+" → "+label(end,types))));
            var publicHelpers=methods.keySet().stream().filter(m->!methods.get(m)&&m.getModifiers().contains(Modifier.PUBLIC)).
                map(m->label(m,types)).sorted().toList();
            return new Family(out,roots.stream().map(m->label(m,types)).sorted().toList(),
                methods.keySet().stream().map(m->label(m,types)).sorted().toList(),List.copyOf(stableEdges),
                List.copyOf(inventory),publicHelpers);
    }

    private static boolean forgeGlobalSubscriber(ExecutableElement method,javax.lang.model.util.Elements elements){
        if(!(method.getEnclosingElement() instanceof TypeElement type))return false;
        for(var metadata:type.getAnnotationMirrors()){
            if(!owner(metadata.getAnnotationType().asElement()).equals(SUBSCRIBER))continue;
            for(var entry:elements.getElementValuesWithDefaults(metadata).entrySet()){
                if(!entry.getKey().getSimpleName().contentEquals("bus"))continue;
                if(entry.getValue().getValue() instanceof VariableElement value &&
                   value.getKind()==ElementKind.ENUM_CONSTANT&&owner(value.getEnclosingElement()).equals(FML_BUS)&&
                   value.getSimpleName().contentEquals("FORGE"))return true;
            }
        }
        return false; // manual registrations have no source proof in this rule yet
    }

    private static String owner(Element e){return e instanceof TypeElement type?type.getQualifiedName().toString():"";}
    private static String qualified(TypeMirror t,Types types){return types.erasure(t).toString();}
    private static String abi(ExecutableElement m,Types types){
        return "("+String.join(",",m.getParameters().stream().map(v->qualified(v.asType(),types)).toList())+")->"+qualified(m.getReturnType(),types);
    }
    private static String label(ExecutableElement m,Types types){
        return owner(m.getEnclosingElement())+"#"+m.getSimpleName()+abi(m,types);
    }
    private static boolean legacy(TypeMirror type,int depth){
        return legacy(type,depth,Collections.newSetFromMap(new IdentityHashMap<>()));
    }
    private static boolean legacy(TypeMirror type,int depth,Set<TypeMirror> seen){
        if(type==null||!seen.add(type))return false;
        if(depth>48)return true;
        int next=depth+1;
        var recurse=(java.util.function.Predicate<TypeMirror>)v->legacy(v,next,seen);
        return switch(type.getKind()){
            case DECLARED,ERROR -> {var d=(DeclaredType)type;var name=owner(d.asElement());
                yield name.equals(EVENT)||name.equals(CATEGORY)||d.getTypeArguments().stream().anyMatch(recurse)
                    ||recurse.test(d.getEnclosingType());}
            case ARRAY -> recurse.test(((ArrayType)type).getComponentType());
            case EXECUTABLE -> {var f=(ExecutableType)type;yield recurse.test(f.getReturnType())||
                f.getParameterTypes().stream().anyMatch(recurse)||f.getThrownTypes().stream().anyMatch(recurse);}
            case TYPEVAR -> {var v=(TypeVariable)type;yield recurse.test(v.getUpperBound())||recurse.test(v.getLowerBound());}
            case WILDCARD -> {var w=(WildcardType)type;yield recurse.test(w.getExtendsBound())||recurse.test(w.getSuperBound());}
            case INTERSECTION -> ((IntersectionType)type).getBounds().stream().anyMatch(recurse);
            case UNION -> ((UnionType)type).getAlternatives().stream().anyMatch(recurse);
            default -> false;
        };
    }
    // Version identities, not project identities. The named pair's full JAR digests come from the
    // independently admitted operator manifest (the project's actual AT may alter unrelated classes).
    private static final String NAMED_HEADER="modporter-original-forge1182-named-v1";
    private static final String JOINED_SRG="6b7e7177c539669b891fdc5f8ae83cc5500cf235d71d0d2dc3b2ca412376d5b5";
    private static final String MAPPER="86a5c5d35b87e19c3ea99ffdc6d8e12b2bca3067a646a40a9fd91b6dc0d9376c";
    private static final String MAP="17161b701085fa6cae3947c9aab68f00ce5aa6bedd184f7fdc8b95f991cb18fb";
    private static final String ACCESS_TRANSFORMER="3225e2a513f658df686fe8b2ae5b4808525851a2c238ce65e38847cc4ffc6441";
    private static final String CATEGORY_ENTRY="net/minecraft/world/level/biome/Biome$BiomeCategory.class";
    private static final String CAT_PATCHED_NAMED="93fad18fc7caa71a766734a0bfc9d5867882ee8afa33f850b0e1f54210715ccc";
    private static final String CAT_JOINED_NAMED="755bdeebf4dc35caaab466e8d671c6cb622077a4e759b9e49b39759fe0b8276b";
    private static final Map<String,Set<String>> NAMED_PATCHED_CORE=Map.of(
        CATEGORY_ENTRY,Set.of(CAT_PATCHED_NAMED),
        "net/minecraft/resources/ResourceLocation.class",Set.of("0bf610a403d7c767f22c22ca0487ecd91a7a82e85762a31da1ba49f3d7bb6a29"),
        "net/minecraft/world/level/biome/Biome$ClimateSettings.class",Set.of("2b1d0804b49f5d5531229487771195898cb0dbe13d95b4a349b2f9619cb1f459"),
        "net/minecraft/world/level/biome/Biome.class",Set.of("ae9d61cb06b1ba356e39cc49e3b64b32b133e5e4428a4c1b6642fb1a2c6b248f"),
        "net/minecraft/world/level/biome/BiomeSpecialEffects.class",Set.of("8497c4a911ff0768605593eddb77eb03d963add5b3f2e2b5e57726f1c9d46523"));
    private static final Map<String,Set<String>> NAMED_JOINED_CORE=Map.of(
        CATEGORY_ENTRY,Set.of(CAT_JOINED_NAMED),
        "net/minecraft/resources/ResourceLocation.class",Set.of("2f93c4d988f5dc51c42f4aedcdc46c032554137bfb6c13ff5615ae3da953ce73"),
        "net/minecraft/world/level/biome/Biome$ClimateSettings.class",Set.of("ccfef2f76dfa352f0a13db7863c464665558d8ccbcde0387e8c12dc58317209b"),
        "net/minecraft/world/level/biome/Biome.class",Set.of("cda7b9e134b3ddd6d7f8017a18334adde86d44649c64200a5b38055ac876bba9"),
        "net/minecraft/world/level/biome/BiomeSpecialEffects.class",Set.of("f079f2a61456d724cb107f77b568722ba8093507889075ddcef1e0ab45772370"));
    private static final String FML_JAVA="842b3750055dada682402889791d9f2871a3fab0fa2934176a7411b7570d151c";
    private static final String SUBSCRIBER="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String FML_BUS=SUBSCRIBER+".Bus";
    private static final Map<String,String> UNIQUE_FORGE_OWNERS=Map.of(
        EVENT.replace('.','/')+".class",FORGE,
        GEN.replace('.','/')+".class",FORGE,
        SPAWN.replace('.','/')+".class",FORGE,
        "net/minecraftforge/common/ForgeHooks.class",FORGE,
        SUBSCRIBE.replace('.','/')+".class",EVENT_BUS,
        "net/minecraftforge/fml/common/Mod.class",FML_JAVA,
        "net/minecraftforge/fml/common/Mod$EventBusSubscriber.class",FML_JAVA,
        "net/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus.class",FML_JAVA);
    private static String measuredEntry(JarFile jar,java.util.jar.JarEntry e)throws Exception{
        require(e.getSize()>0&&e.getSize()<65536,"unbounded protected class entry");
        try(var in=jar.getInputStream(e)){
            byte[] b=in.readNBytes(65536);
            require(b.length==e.getSize(),"protected class entry size drift");
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        }
    }
    private static List<Path> verifiedClasspath(Path manifest)throws Exception{
        require(Files.isRegularFile(manifest,LinkOption.NOFOLLOW_LINKS)&&Files.size(manifest)<=65536,"no old artifact manifest");
        var rows=Files.readAllLines(manifest);
        boolean named=!rows.isEmpty()&&rows.get(0).equals(NAMED_HEADER);
        var classpath=new ArrayList<Path>();var gameroles=new ArrayList<String>();long size=0;
        var ownerCount=new HashMap<String,Integer>();
        if(named){
            require(rows.size()>9&&rows.get(1).equals("patched-origin\t"+PATCHED_GAME)&&
                rows.get(2).equals("joined-origin\t"+JOINED_SRG)&&rows.get(3).equals("renamer\t"+MAPPER)&&
                rows.get(4).equals("official-map\t"+MAP)&&
                rows.get(5).equals("access-transformer\t"+ACCESS_TRANSFORMER)&&
                rows.get(6).equals("forge-at\td317d8570d0aab0ec29048f0c15553264a25e4c5d3f39a5ca9db5152fef9e18f")&&rows.get(7).matches("project-at\\t[0-9a-f]{64}"),
                "undeclared old named derivation");
        }
        boolean firstNamedRow=true;
        for(var row:rows.subList(named?8:0,rows.size())){
            var pair=row.split("\t",named?3:2);
            require(pair.length==(named?3:2)&&pair[named?1:0].matches("[0-9a-f]{64}"),"invalid original artifact pin");
            var hash=pair[named?1:0];var role=named?pair[0]:"";
            require(!named||Set.of("patched-named","joined-named","dependency").contains(role),"unknown old named owner role");
            if(named&&firstNamedRow)require(role.equals("patched-named"),"old patched-named owner must be first");
            firstNamedRow=false;
            var jar=Path.of(pair[named?2:1]);
            require(jar.isAbsolute()&&Files.isRegularFile(jar,LinkOption.NOFOLLOW_LINKS)&&jar.equals(jar.toRealPath())&&
                classpath.stream().noneMatch(jar::equals),"unverified or aliased original dependency");
            for(var other:classpath)require(!Files.isSameFile(other,jar),"physically duplicate old dependency");
            size+=Files.size(jar);require(size<=450_000_000L&&classpath.size()<100&&hash.equals(TypedDictionaryProof.sha(jar)),"old classpath drift or over budget");
            try(var jarInput=new JarFile(jar.toFile(),false)){
                inspectOriginalArchive(jarInput,named,role,hash,ownerCount,gameroles);
            }
            classpath.add(jar);
        }
        require(ownerCount.keySet().equals(UNIQUE_FORGE_OWNERS.keySet())&&
            gameroles.equals(named?List.of("patched-named","joined-named"):List.of(PATCHED_GAME,VANILLA_GAME)),
            "missing or reordered authentic old Forge event and game owners");
        return List.copyOf(classpath);
    }
    private static void inspectOriginalArchive(JarFile jar,boolean named,String role,String hash,
                Map<String,Integer> ownerCount,List<String> gameRoles)throws Exception{
        require(jar.size()<100000,"old JAR over budget");
        var mf=jar.getManifest();
        require(mf==null||(mf.getMainAttributes().getValue(java.util.jar.Attributes.Name.CLASS_PATH)==null&&
            mf.getEntries().values().stream().noneMatch(a->a.getValue(java.util.jar.Attributes.Name.CLASS_PATH)!=null)),
            "unreviewed old Class-Path expansion");
        Map<String,Set<String>> expectedCore=named
            ? switch(role){case "patched-named" -> NAMED_PATCHED_CORE;case "joined-named" -> NAMED_JOINED_CORE;default -> Map.of();}
            : Map.of();
        var seenCore=new HashSet<String>();
        var all=jar.entries();
        while(all.hasMoreElements()){
            var e=all.nextElement();var name=e.getName();
            var key=name.startsWith("META-INF/versions/")?name.replaceFirst("^META-INF/versions/[0-9]+/",""):name;
            var expected=UNIQUE_FORGE_OWNERS.get(key);
            if(expected!=null){
                require(name.equals(key)&&hash.equals(expected)&&(!named||role.equals("dependency")),
                    "old Forge binary owner shadow "+key);
                require(ownerCount.merge(key,1,Integer::sum)==1,"duplicate old Forge owner "+key);
            }
            if(NAMED_PATCHED_CORE.containsKey(key)){
                require(name.equals(key)&&seenCore.add(key),"old native core shadow or duplicate "+key);
                if(named)require(expectedCore.getOrDefault(key,Set.of()).contains(measuredEntry(jar,e)),
                    "unreviewed old named native owner "+key+" "+role);
                else require(Set.of(PATCHED_GAME,VANILLA_GAME).contains(hash),"old native core owner shadow "+key);
            }
        }
        if(named&&!role.equals("dependency")) require(seenCore.equals(expectedCore.keySet()),"named archive lacks required native owners");
        if(seenCore.contains(CATEGORY_ENTRY)) gameRoles.add(named?role:hash);
    }
}
