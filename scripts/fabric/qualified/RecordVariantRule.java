import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import java.util.stream.*;
import com.google.gson.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Fabric official 1.20.1 -> 1.21.1: migrate a proven private normalized
 * string interning hook when the selected constructor becomes a record.
 * Approval is a separate, trusted, exact impact document. An input mod
 * cannot authorize its own behavior change. No fixture-specific names.
 */
public final class RecordVariantRule {
    static final String REV="fabric.normalized-record-pool.v1";
    static final String R="net/minecraft/resources/ResourceLocation";
    static final String T="net/minecraft/client/resources/model/ModelResourceLocation";
    static final String S="Ljava/lang/String;", ID="L"+R+";", MODEL="L"+T+";";
    static final String NORMAL="("+S+")"+S, D="("+ID+S+")V";
    static final String MX="Lorg/spongepowered/asm/mixin/";
    static final String CB="Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    static final Gson JSON=new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    static void ok(boolean b,String why){ if(!b) throw new IllegalArgumentException(why); }
    static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    static String hash(String s) throws Exception { return hash(s.getBytes(StandardCharsets.UTF_8)); }
    static ClassNode read(byte[] b){
        var c=new ClassNode();new ClassReader(b).accept(c,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        return c;
    }
    static <T> T one(List<T> list,String role){ok(list.size()==1,"expected one "+role+", got "+list.size());return list.getFirst();}
    static MethodNode method(ClassNode c,String name,String desc){
        return one(c.methods.stream().filter(x->x.name.equals(name)&&x.desc.equals(desc)).toList(),c.name+"."+name+desc);
    }
    static FieldNode field(ClassNode c,String name,String desc){
        return one(c.fields.stream().filter(x->x.name.equals(name)&&x.desc.equals(desc)).toList(),c.name+"."+name);
    }
    static List<AbstractInsnNode> code(MethodNode m){
        ok(m.tryCatchBlocks.isEmpty(),"exceptional control flow in "+m.name);
        return Arrays.stream(m.instructions.toArray()).filter(n-> n.getOpcode()>=0).toList();
    }
    static String insn(AbstractInsnNode n){
        String prefix=n.getOpcode()+":";
        if(n instanceof MethodInsnNode m)return prefix+m.owner+"."+m.name+m.desc;
        if(n instanceof FieldInsnNode f)return prefix+f.owner+"."+f.name+":"+f.desc;
        if(n instanceof VarInsnNode v)return prefix+v.var;
        if(n instanceof TypeInsnNode t)return prefix+t.desc;
        if(n instanceof LdcInsnNode l&&l.cst instanceof String s)return prefix+s;
        if(n instanceof InsnNode)return prefix;
        throw new IllegalArgumentException("unreviewed instruction "+n.getOpcode());
    }
    static String i(int op){return op+":";}
    static String l(int slot){return i(ALOAD)+slot;}
    static String v(String owner,String name,String desc){return i(INVOKEVIRTUAL)+owner+"."+name+desc;}
    static String c(String owner,String desc){return i(INVOKESPECIAL)+owner+".<init>"+desc;}
    static String s(String owner,String name,String desc){return i(INVOKESTATIC)+owner+"."+name+desc;}
    static void sequence(MethodNode m,String... expected){
        var actual=code(m).stream().map(RecordVariantRule::insn).toList();
        ok(actual.equals(List.of(expected)),"unsupported instructions in "+m.name+m.desc+": "+actual);
    }
    static AnnotationNode annotation(List<AnnotationNode> list,String desc){
        ok(list!=null,"missing "+desc);return one(list.stream().filter(a->a.desc.equals(desc)).toList(),desc);
    }
    static void plain(List<AnnotationNode> list,String... desc){
        ok(list!=null && list.size()==desc.length,"unexpected annotation count");
        for(String d:desc)ok(annotation(list,MX+d+";").values==null,"custom annotation arguments");
    }
    static boolean mixin(ClassNode n,String owner){
        if(n.invisibleAnnotations==null)return false;
        return n.invisibleAnnotations.stream().anyMatch(x->x.desc.equals(MX+"Mixin;")
                &&Objects.equals(x.values,List.of("value",List.of(Type.getObjectType(owner)))));
    }
    static final String DEFAULT_NS="(Ljava/lang/String;)"+ID;
    static final String VANILLA="("+S+S+")"+MODEL, INVENTORY="("+ID+")"+MODEL;
    static void checkGame(ClassNode old,ClassNode current,ClassNode oldId,ClassNode id) {
        ok(old.superName.equals(R)&&current.superName.equals("java/lang/Record")
                && (current.access&(ACC_RECORD|ACC_FINAL))==(ACC_RECORD|ACC_FINAL)
                && (id.access&ACC_FINAL)!=0, "not an identifier-to-record transition");
        for(var n:List.of(old,current)){
            ok(field(n,"variant",S).access==(ACC_PRIVATE|ACC_FINAL),"unexpected variant visibility");
            sequence(method(n,"lowercaseVariant",NORMAL),l(0),i(GETSTATIC)+"java/util/Locale.ROOT:Ljava/util/Locale;",
                    v("java/lang/String","toLowerCase","(Ljava/util/Locale;)"+S),i(ARETURN));
        }
        for(var n:List.of(oldId,id))for(String part:List.of("Path","Namespace")){
            String key=part.toLowerCase(Locale.ROOT);
            ok(field(n,key,S).access==(ACC_PRIVATE|ACC_FINAL),"unexpected identifier "+key);
            sequence(method(n,"get"+part,"()"+S),l(0),i(GETFIELD)+R+"."+key+":"+S,i(ARETURN));
        }
        String dummy="L"+R+"$Dummy;";
        sequence(method(oldId,"<init>","("+S+S+dummy+")V"),l(0),c("java/lang/Object","()V"),
                l(0),l(1),i(PUTFIELD)+R+".namespace:"+S,l(0),l(2),i(PUTFIELD)+R+".path:"+S,i(RETURN));
        sequence(method(old,"<init>",D),l(0),l(1),v(R,"getNamespace","()"+S),l(1),v(R,"getPath","()"+S),l(2),
                s(T,"lowercaseVariant",NORMAL),i(ACONST_NULL),c(T,"("+S+S+S+dummy+")V"),i(RETURN));
        sequence(method(old,"<init>","("+S+S+S+dummy+")V"),l(0),l(1),l(2),l(4),c(R,"("+S+S+dummy+")V"),
                l(0),l(3),i(PUTFIELD)+T+".variant:"+S,i(RETURN));
        sequence(method(old,"vanilla",VANILLA),i(NEW)+T,i(DUP),i(LDC)+"minecraft",l(0),l(1),c(T,"("+S+S+S+")V"),i(ARETURN));
        sequence(method(old,"<init>","("+S+S+S+")V"),l(0),l(1),l(2),c(R,"("+S+S+")V"),l(0),l(3),
                s(T,"lowercaseVariant",NORMAL),i(PUTFIELD)+T+".variant:"+S,i(RETURN));
        ok(field(current,"id",ID).access==(ACC_PRIVATE|ACC_FINAL),"expected immutable identifier");
        ok(current.recordComponents.stream().map(x->x.name+":"+x.descriptor).toList().equals(List.of("id:"+ID,"variant:"+S)),
                "wrong record components");
        ok(current.methods.stream().filter(x->x.name.equals("<init>")).count()==1,"multiple record constructors");
        sequence(method(current,"<init>",D),l(0),c("java/lang/Record","()V"),l(2),s(T,"lowercaseVariant",NORMAL),
                i(ASTORE)+"2",l(0),l(1),i(PUTFIELD)+T+".id:"+ID,l(0),l(2),i(PUTFIELD)+T+".variant:"+S,i(RETURN));
        sequence(method(current,"vanilla",VANILLA),i(NEW)+T,i(DUP),l(0),s(R,"withDefaultNamespace",DEFAULT_NS),l(1),c(T,D),i(ARETURN));
        sequence(method(current,"inventory",INVENTORY),i(NEW)+T,i(DUP),l(0),i(LDC)+"inventory",c(T,D),i(ARETURN));
        sequence(method(current,"getVariant","()"+S),l(0),i(GETFIELD)+T+".variant:"+S,i(ARETURN));
        sequence(method(current,"id","()"+ID),l(0),i(GETFIELD)+T+".id:"+ID,i(ARETURN));
    }
    static final class Game {
        final ClassNode model,id;
        final SortedMap<String,Integer> calls=new TreeMap<>();
        final SortedMap<String,String> digests=new TreeMap<>();
        void call(String caller,String owner,String name,String desc,String kind) {
            if(owner.equals(T) && Set.of("<init>","vanilla","inventory").contains(name))
                calls.merge(caller+" -> "+kind+" "+name+desc,1,Integer::sum);
        }
        Game(Path jar) throws Exception {
            try(var j=new JarFile(jar.toFile())) {
                var cs=new HashMap<String,ClassNode>();
                var seen=new HashSet<String>();
                for(var e:Collections.list(j.entries()))if(e.getName().endsWith(".class")){
                    ok(seen.add(e.getName()) && e.getSize()>0 && e.getSize()<16_000_000,"duplicate or invalid game class");
                    byte[] raw;try(var stream=j.getInputStream(e)){raw=stream.readNBytes(16_000_000);ok(raw.length==e.getSize(),"invalid game class length");}
                    if(!new String(raw,StandardCharsets.ISO_8859_1).contains(T)&&!e.getName().equals(R+".class")) continue;
                    ClassNode n=read(raw);
                    ok(e.getName().equals(n.name+".class"),"non-canonical game class");
                    if(n.name.equals(T)||n.name.equals(R)){ok(cs.put(n.name,n)==null,"duplicate class");digests.put(n.name,hash(raw));}
                    for(var m:n.methods)for(var ins:m.instructions) {
                        String caller=n.name+"."+m.name+m.desc;
                        if(ins instanceof MethodInsnNode x)call(caller,x.owner,x.name,x.desc,"call");
                        if(ins instanceof InvokeDynamicInsnNode indy)for(var arg:indy.bsmArgs)if(arg instanceof Handle h)
                            call(caller,h.getOwner(),h.getName(),h.getDesc(),"lambda");
                        if(ins instanceof LdcInsnNode k && k.cst instanceof Handle h)
                            call(caller,h.getOwner(),h.getName(),h.getDesc(),"ldc");
                    }
                }
                model=Objects.requireNonNull(cs.get(T));id=Objects.requireNonNull(cs.get(R));
            }
        }
    }
    // A private interner can also leak through method handles.  Count those
    // references even if javac represented them as indy bootstrap arguments.
    static void noPoolAlias(Object arg, String owner, String map, String method) {
        if (arg instanceof Handle h) {
            ok(!h.getOwner().equals(owner) || !Set.of(map, method).contains(h.getName()),
                    "interner escapes by handle");
        } else if (arg instanceof ConstantDynamic c) {
            noPoolAlias(c.getBootstrapMethod(), owner, map, method);
            for (int k=0; k<c.getBootstrapMethodArgumentCount(); k++)
                noPoolAlias(c.getBootstrapMethodArgument(k), owner, map, method);
        }
    }
    static final String CLIENT="net/minecraft/client/Minecraft";
    static final String RENDER="net/minecraft/client/renderer/entity/ItemRenderer";
    static final String RENDER_INIT="(L"+CLIENT+";Lnet/minecraft/client/renderer/texture/TextureManager;"
            +"Lnet/minecraft/client/resources/model/ModelManager;Lnet/minecraft/client/color/item/ItemColors;"
            +"Lnet/minecraft/client/renderer/BlockEntityWithoutLevelRenderer;)V";
    static void registrationAnchor(Path game, int version) throws Exception {
        try (JarFile j=new JarFile(game.toFile())) {
            var mc=StateContract.read(j,CLIENT,version);
            var ctor=one(mc.methods.stream().filter(x->x.name.equals("<init>")).toList(),"game constructor");
            ok(ctor.desc.equals("(Lnet/minecraft/client/main/GameConfig;)V"),"unreviewed game constructor");
            var calls=Arrays.stream(ctor.instructions.toArray()).filter(n->n instanceof MethodInsnNode call
                    && call.name.equals("<init>") && call.owner.equals(RENDER) && call.desc.equals(RENDER_INIT)
                    && call.getOpcode()==INVOKESPECIAL).count();
            ok(calls==1,"reload registration needs exactly one item renderer anchor");
        }
    }
    static void checkRegistration(ClassNode caller, MethodNode callback, MethodInsnNode call) {
        ok(mixin(caller,CLIENT) && callback.access==ACC_PRIVATE
                && callback.desc.equals("(Lnet/minecraft/client/main/GameConfig;"+CB+")V")
                && callback.visibleAnnotations.size()==1,"unexpected listener caller");
        var a=annotation(callback.visibleAnnotations,MX+"injection/Inject;");
        ok(a.values.size()==4 && a.values.get(0).equals("method") && a.values.get(1).equals(List.of("<init>"))
                && a.values.get(2).equals("at") && a.values.get(3) instanceof List<?> entries
                && entries.size()==1 && entries.getFirst() instanceof AnnotationNode at
                && at.desc.equals(MX+"injection/At;")
                && at.values.equals(List.of("value","INVOKE","target","L"+RENDER+";<init>"+RENDER_INIT)),
                "reload registration changed");
        sequence(callback,s(call.owner,call.name,"()V"),i(RETURN));
    }
    record Hook(String handler,String accessor,String helper,String factory,String reset,String listener) {}
    static Hook checkAuthor(ClassNode n,Map<String,ClassNode> classes){
        ok(n.methods.size()==2&&n.fields.size()==1&&n.interfaces.isEmpty()&&n.superName.equals("java/lang/Object"),
                "only a single unshared private hook is supported");
        var f=field(n,"variant",S);ok(f.access==ACC_PRIVATE,"not a private shadow");
        plain(f.visibleAnnotations,"Shadow","Final","Mutable");
        var m=one(n.methods.stream().filter(x->x.desc.equals("("+ID+S+CB+")V")).toList(),"callback");
        ok(m.access==ACC_PRIVATE && m.visibleAnnotations.size()==1,"callback is not an isolated private hook");
        var an=annotation(m.visibleAnnotations,MX+"injection/Inject;");
        ok(an.values.size()==4&&an.values.get(0).equals("method")&&an.values.get(1).equals(List.of("<init>"+D))
                &&an.values.get(2).equals("at")&&an.values.get(3) instanceof List<?> points&&points.size()==1
                && points.getFirst() instanceof AnnotationNode at && at.desc.equals(MX+"injection/At;")&&at.values.equals(List.of("value","TAIL")),
                "not a single constructor TAIL");
        var b=code(m);ok(b.size()==16&&b.get(1) instanceof TypeInsnNode && b.get(13) instanceof MethodInsnNode,"different callback shape");
        String a=((TypeInsnNode)b.get(1)).desc;
        var helper=(MethodInsnNode)b.get(13);
        sequence(m,l(0),i(CHECKCAST)+a,l(1),v(R,"getPath","()"+S),i(INVOKEINTERFACE)+a+".setPath("+S+")V",
                l(0),i(CHECKCAST)+a,l(1),v(R,"getNamespace","()"+S),i(INVOKEINTERFACE)+a+".setNamespace("+S+")V",
                l(0),l(0),i(GETFIELD)+n.name+".variant:"+S,s(helper.owner,helper.name,NORMAL),
                i(PUTFIELD)+n.name+".variant:"+S,i(RETURN));
        var access=classes.get(a);
        ok(access!=null&&mixin(access,R)&&(access.access&ACC_INTERFACE)!=0&&access.methods.size()==2,
                "identifier accessor not intact");
        for(String part:List.of("Path","Namespace"))plain(method(access,"set"+part,"("+S+")V").visibleAnnotations,"gen/Accessor","Mutable");
        var host=classes.get(helper.owner);
        ok(host!=null, "pool owner is not local");
        var method=method(host,helper.name,NORMAL);
        ok(method.access==(ACC_PUBLIC|ACC_STATIC),"expected shared public static string normalizer");
        String map="Ljava/util/Map;";
        var init=code(method).getFirst();
        ok(init instanceof FieldInsnNode field&&field.owner.equals(host.name),"pool is not local");
        String name=((FieldInsnNode)init).name, key=host.name+"."+name+":"+map;
        ok(field(host,name,map).access==(ACC_PRIVATE|ACC_STATIC|ACC_FINAL),"pool field is not private constant reference");
        sequence(method,i(GETSTATIC)+key,l(0),s("java/util/function/Function","identity","()Ljava/util/function/Function;"),
                i(INVOKEINTERFACE)+"java/util/Map.computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;",
                i(CHECKCAST)+"java/lang/String",i(ARETURN));
        var clinit=code(method(host,"<clinit>","()V"));
        String chm="java/util/concurrent/ConcurrentHashMap";
        ok(clinit.subList(0,4).stream().map(RecordVariantRule::insn).toList().equals(
                List.of(i(NEW)+chm,i(DUP),c(chm,"()V"),i(PUTSTATIC)+key)),"not an owned concurrent pool");
        var clear=new ArrayList<String>();
        int refs=0, poolCalls=0;
        for(var other:classes.values())for(var fn:other.methods)for(var ins:fn.instructions){
            if(ins instanceof InvokeDynamicInsnNode invoked) {
                noPoolAlias(invoked.bsm,host.name,name,helper.name);
                for(Object arg:invoked.bsmArgs) noPoolAlias(arg,host.name,name,helper.name);
            }
            if(ins instanceof LdcInsnNode ldc) noPoolAlias(ldc.cst,host.name,name,helper.name);
            if(ins instanceof FieldInsnNode x && x.owner.equals(host.name)&&x.name.equals(name)){
                refs++;
                if(other!=host){
                    ok(ins.getOpcode()==GETSTATIC && other.superName.equals("net/minecraft/server/packs/resources/SimplePreparableReloadListener")
                            &&fn.name.equals("apply")&&ins.getNext() instanceof MethodInsnNode y && y.owner.equals("java/util/Map")
                            &&y.name.equals("clear")&&y.desc.equals("()V"),"unexpected pool observer");
                    clear.add(other.name);
                }
            }
            if(ins instanceof MethodInsnNode x&&x.owner.equals(helper.owner)&&x.name.equals(helper.name)&&x.desc.equals(NORMAL))poolCalls++;
            if(other!=n&&ins instanceof TypeInsnNode x&&x.desc.equals(a))throw new IllegalArgumentException("accessor has additional typed consumers");
        }
        ok(refs==3&&poolCalls==1,"unexpected interner alias or use");
        String reset=one(clear,"reloader");
        var listener=new ArrayList<String>();
        for(var fn:host.methods)for(var ins:fn.instructions)if(ins instanceof TypeInsnNode x&&x.desc.equals(reset)&&x.getOpcode()==NEW){
            ok(fn.access==(ACC_PUBLIC|ACC_STATIC)&&fn.desc.equals("()V")&&ins.getNext().getOpcode()==DUP
                &&ins.getNext().getNext() instanceof MethodInsnNode ctor && ctor.owner.equals(reset) && ctor.name.equals("<init>")
                &&ctor.getNext() instanceof MethodInsnNode reg && reg.owner.equals("net/minecraft/server/packs/resources/ReloadableResourceManager")
                &&reg.name.equals("registerReloadListener"),"listener not registered directly");
            for(var other:classes.values())for(var cb:other.methods)for(var use:cb.instructions)
                if(use instanceof MethodInsnNode x2&&x2.owner.equals(host.name)&&x2.name.equals(fn.name)&&x2.desc.equals(fn.desc)){
                    checkRegistration(other,cb,x2);
                    listener.add(other.name);
                }
        }
        return new Hook(m.name,a,helper.owner,helper.name,reset,one(listener,"listener registration callback"));
    }
    record Change(Path name,String content) {}
    static Change render(Path root,Path source,Hook hook) throws Exception {
        var compiler=ToolProvider.getSystemJavaCompiler();
        String raw=Files.readString(source);
        ok(!raw.contains("\\u")&&!raw.contains("modporter$poolNormalized"),"escaped tokens or existing lowering");
        try(var files=compiler.getStandardFileManager(null,Locale.ROOT,StandardCharsets.UTF_8)){
            var diag=new DiagnosticCollector<JavaFileObject>();
            var task=(JavacTask)compiler.getTask(null,files,diag,List.of("-proc:none","--release","17"),null,files.getJavaFileObjects(source));
            var unit=task.parse().iterator().next();
            ok(diag.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"parse failed");
            var p=Trees.instance(task).getSourcePositions();
            var type=(ClassTree)one(unit.getTypeDecls(),"top-level class");
            ok(type.getMembers().size()==2&&type.getMembers().get(0) instanceof VariableTree field
                    &&field.getName().contentEquals("variant")&&type.getMembers().get(1) instanceof MethodTree m
                    &&m.getName().contentEquals(hook.handler())&&m.getBody().getStatements().size()==3,
                    "source and bytecode do not match one private field and hook");
            int start=Math.toIntExact(p.getStartPosition(unit,type.getMembers().get(0)));
            int end=Math.toIntExact(p.getEndPosition(unit,type.getMembers().get(1)));
            String nl=raw.contains("\r\n")?"\r\n":"\n";
            String annotated="""
                    // The record keeps the exact identifier. The original variant pool now also
                        // sees vanilla/inventory via the shared constructor (reviewed intent).
                        @org.spongepowered.asm.mixin.injection.ModifyVariable(
                                method = "<init>%s", at = @org.spongepowered.asm.mixin.injection.At("STORE"),
                                index = 2, argsOnly = true, require = 1, allow = 1)
                        private java.lang.String modporter$poolNormalized(java.lang.String normalized) {
                            return %s.%s(normalized);
                        }""".formatted(D,hook.helper().replace('/','.'),hook.factory());
            ok(start>=0&&end<=raw.length()&&end>start,"invalid source positions");
            return new Change(root.relativize(source),raw.substring(0,start)+annotated.replace("\n",nl)+raw.substring(end));
        }
    }
    static String top(String name){int p=name.indexOf('$');return p<0?name:name.substring(0,p);}
    static List<Path> inputs(Path root,Path list) throws IOException{
        Set<Path> seen=new LinkedHashSet<>();
        for(String line:Files.readAllLines(list)){
            Path p=Path.of(line);
            ok(p.isAbsolute()&&p.equals(p.toRealPath())&&p.startsWith(root)&&Files.isRegularFile(p)
                    &&p.toString().endsWith(".java")&&Files.size(p)<2_000_000&&seen.add(p),"unreviewed source");
        }
        ok(!seen.isEmpty()&&seen.size()<=10000,"unbounded input set");
        return List.copyOf(seen);
    }
    static void compile(List<Path> sources,Path classes,String classpath)throws Exception{
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        try(var files=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=compiler.getTask(null,files,diag,List.of("-proc:none","--release","17",
                    "-implicit:none","-sourcepath","","-classpath",classpath,"-d",classes.toString()),
                    null,files.getJavaFileObjectsFromPaths(sources));
            if(!task.call())throw new IllegalArgumentException("old ABI compile failed: "+diag.getDiagnostics().stream().filter(x->x.getKind()==Diagnostic.Kind.ERROR).limit(3).toList());
        }
    }
    static String summary(String[] args) throws Exception {
        ok(args.length==8||args.length==11,
           "ROOT LIST OLD_CP OLD_NAMED NEW_NAMED NEW_WORK_DIR MIXIN_CONFIG UNCONDITIONAL_CLIENT_LIST [TRUSTED_INTENT TRUSTED_SHA NEW_OVERLAY]");
        Path root=Path.of(args[0]).toRealPath(), work=Path.of(args[5]).toAbsolutePath().normalize();
        ok(!work.startsWith(root)&&!root.startsWith(work)&&work.getParent().equals(work.getParent().toRealPath())
                && !Files.exists(work,LinkOption.NOFOLLOW_LINKS),"fresh working directory required");
        List<Path> paths=inputs(root,Path.of(args[1]));
        Path oldApi=Path.of(args[3]).toRealPath();
        ok(Path.of(args[2].split(java.io.File.pathSeparator,-1)[0]).toRealPath().equals(oldApi),"old API must be first on classpath");
        var newApi=Path.of(args[4]).toRealPath();
        StateContract.verify(oldApi,newApi);
        registrationAnchor(oldApi,V17);
        registrationAnchor(newApi,V21);
        var old=new Game(oldApi);var now=new Game(newApi);
        checkGame(old.model,now.model,old.id,now.id);
        var classmap=new TreeMap<String,ClassNode>();
        Files.createDirectory(work);
        Path out=Files.createDirectory(work.resolve("classes"));
        var pre=new HashMap<Path,String>();
        for(Path p:paths) pre.put(p,hash(Files.readAllBytes(p)));
        compile(paths,out,args[2]);
        try(var walk=Files.walk(out)){
            for(Path f:walk.filter(x->x.toString().endsWith(".class")).toList()){
                var n=read(Files.readAllBytes(f));ok(classmap.put(n.name,n)==null,"overlapping compiled class");
            }
        }
        var m=one(classmap.values().stream().filter(x->mixin(x,T)).toList(),"selected model mixin");
        Hook h=checkAuthor(m,classmap);
        ok(Files.readAllLines(Path.of(args[7])).contains(h.listener()),
                "reload listener registration is not an unconditional active client mixin");
        ok(!h.helper().contains("$")&&!m.name.contains("$"),"unsupported nested class name");
        var owners=new TreeMap<String,String>();
        var sources=new HashMap<String,Path>();
        for(String name:new TreeSet<>(List.of(m.name,h.accessor(),h.helper(),h.listener(),top(h.reset())))) {
            Path p=one(paths.stream().filter(x->x.endsWith(name+".java")).toList(),"owner of "+name);
            sources.put(name,p);
            owners.put(root.relativize(p).toString().replace('\\','/'),pre.get(p));
        }
        Path config=Path.of(args[6]);
        ok(config.isAbsolute()&&config.toRealPath().equals(config)&&config.startsWith(root)
                &&Files.size(config)<1_000_000&&config.getFileName().toString().endsWith(".json"),"unowned Mixin configuration");
        String cfg=Files.readString(config);
        var doc=JsonParser.parseString(cfg).getAsJsonObject();
        String pkg=doc.get("package").getAsString();
        var enabled=new HashSet<String>();
        for(var entry:doc.getAsJsonArray("client"))enabled.add((pkg+"."+entry.getAsString()).replace('.','/'));
        ok(enabled.contains(m.name)&&enabled.contains(h.accessor())&&doc.get("required").getAsBoolean()
                &&doc.getAsJsonObject("injectors").get("defaultRequire").getAsInt()==1,"missing mandatory hook or accessor");
        owners.put(root.relativize(config).toString().replace('\\','/'),hash(cfg));
        if(doc.has("plugin")){
            String plugin=doc.get("plugin").getAsString().replace('.','/');
            Path p=one(paths.stream().filter(x->x.endsWith(plugin+".java")).toList(),"config plugin");
            owners.put(root.relativize(p).toString().replace('\\','/'),pre.get(p));
        }
        var change=render(root,sources.get(m.name),h);
        for(Path p:paths)ok(pre.get(p).equals(hash(Files.readAllBytes(p))),"source changed during analysis");
        ok(Files.readString(config).equals(cfg),"Mixin configuration changed");
        var intent=new LinkedHashMap<String,Object>();
        intent.put("schema",1);intent.put("rule",REV);
        intent.put("site",m.name+"."+h.handler());
        intent.put("target",T+".<init>"+D);
        intent.put("selected_behavior","pool-normalized-variant-in-shared-canonical-constructor");
        intent.put("delta",List.of("vanilla and inventory calls enter the same pool as direct constructor calls",
                "additional same-content String references may coalesce until the existing reload clear",
                "run the interner after ROOT lowercasing, before the single final write, not at TAIL"));
        intent.put("preserved",List.of("same namespace/path object references via stored identifier","both original identifier accessors",
                "same private concurrent pool, registration, config plugin and reload clear", "no write to record final fields"));
        intent.put("alternative","hold migration; never delete the hook or infer callers from stack inspection");
        intent.put("old_calls",old.calls);intent.put("new_calls",now.calls);
        intent.put("old_api",old.digests);intent.put("new_api",now.digests);intent.put("affected_sources",owners);
        intent.put("replacement_sha256",hash(change.content()));
        String json=JSON.toJson(intent)+"\n";
        if(args.length==8)return json;
        byte[] approved=Files.readAllBytes(Path.of(args[8]));
        ok(args[9].matches("[0-9a-f]{64}")&&hash(approved).equals(args[9])&&Arrays.equals(approved,json.getBytes(StandardCharsets.UTF_8)),
                "no matching trusted intent; generated impact differs from the reviewed choice");
        Path dest=Path.of(args[10]).toAbsolutePath().normalize();
        ok(!dest.startsWith(root)&&!root.startsWith(dest)&&dest.getParent().equals(dest.getParent().toRealPath())
                &&!Files.exists(dest,LinkOption.NOFOLLOW_LINKS),"fresh independent overlay required");
        Files.createDirectory(dest);
        Path target=dest.resolve(change.name());Files.createDirectories(target.getParent());
        Files.writeString(target,change.content(),StandardOpenOption.CREATE_NEW);
        return "APPLIED "+REV+" "+hash(approved)+" "+change.name()+" "+hash(change.content())+"\n";
    }
    public static void main(String[] args)throws Exception{System.out.print(summary(args));}
}
