import java.util.*;
import java.util.zip.*;
import java.nio.file.*;
import java.io.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import com.google.gson.*;

/** Verify the deliberately narrow, single-owner Mixin shapes of a reviewed client run. */
public final class ReadWeave {
    static final String MX="Lorg/spongepowered/asm/mixin/";
    static final String MERGED=MX+"transformer/meta/MixinMerged;";
    static final Gson GSON=new Gson();
    static void check(boolean ok, String msg){
        if (!ok) throw new IllegalArgumentException(msg);
    }
    static String sig(MethodNode m){return m.name+m.desc;}
    static String ref(FieldNode f){return f.name+":"+f.desc;}
    static String member(String owner,String name,String desc){return "L"+owner+";"+name+desc;}
    static ClassNode parse(byte[] bytes,String expected){
        var c=new ClassNode();
        new ClassReader(bytes).accept(c,ClassReader.SKIP_FRAMES|ClassReader.SKIP_DEBUG);
        check(c.name.equals(expected), "class path mismatch: "+expected);
        return c;
    }
    static ClassNode read(ZipFile jar,String name) throws IOException{
        check(name.matches("[a-zA-Z0-9_$/]+"), "unreviewed name");
        var e=jar.getEntry(name+".class");
        check(e!=null && e.getSize()>0 && e.getSize()<4*1024*1024,"missing game or mod class: "+name);
        try(var stream=jar.getInputStream(e)){return parse(stream.readAllBytes(), name);}
    }
    static <T> List<T> both(List<T> first,List<T> second){
        var all=new ArrayList<T>();
        if(first!=null)all.addAll(first);
        if(second!=null)all.addAll(second);
        return all;
    }
    static AnnotationNode find(List<AnnotationNode> annotations,String desc){
        var list=annotations.stream().filter(a->a.desc.equals(desc)).toList();
        check(list.size()<=1,"ambiguous annotation "+desc);
        return list.isEmpty()?null:list.getFirst();
    }
    static Object attr(AnnotationNode annotation,String key,Object fallback){
        if (annotation==null||annotation.values==null)return fallback;
        for(int i=0;i<annotation.values.size();i+=2)
            if(annotation.values.get(i).equals(key))return annotation.values.get(i+1);
        return fallback;
    }
    static String text(AnnotationNode a,String k,String fallback){
        return (String)attr(a,k,fallback);
    }
    static String target(ClassNode owner,Map<String,String> refmap){
        var a=find(both(owner.visibleAnnotations,owner.invisibleAnnotations),MX+"Mixin;");
        check(a!=null,"not a Mixin: "+owner.name);
        var names=new ArrayList<String>();
        for(Object type:(List<?>)attr(a,"value",List.of()))names.add(((Type)type).getInternalName());
        for(Object name:(List<?>)attr(a,"targets",List.of()))
            names.add(refmap.getOrDefault(name,name.toString().replace('.','/')));
        check(names.size()==1 && names.getFirst().matches("net/minecraft/class_[0-9]+(\\$class_[0-9]+)*"),
              "expected one intermediary game owner: "+names);
        return names.getFirst();
    }
    static Map<String,String> object(JsonObject o){
        var out=new TreeMap<String,String>();
        if(o!=null)for(var row:o.entrySet())out.put(row.getKey(),row.getValue().getAsString());
        return out;
    }
    static String lineage(MethodNode m){
        var a=find(both(m.visibleAnnotations,m.invisibleAnnotations),MERGED);
        return text(a,"mixin","").replace('.','/');
    }
    static String role(MethodNode m){
        var names=both(m.visibleAnnotations,m.invisibleAnnotations).stream().map(a->a.desc)
                .filter(d->d.startsWith(MX) && !Set.of(MX+"Mutable;", MX+"Final;").contains(d)).map(d->d.substring(MX.length(),d.length()-1)).toList();
        check(names.size()<=1,"unexpected extra Mixin annotation on "+sig(m));
        return names.isEmpty()?"method":names.getFirst();
    }

    static List<AbstractInsnNode> code(MethodNode m){
        var out=new ArrayList<AbstractInsnNode>();
        for(var insn:m.instructions)if(insn.getOpcode()>=0)out.add(insn);
        return out;
    }
    static String self(String name,String source,String dest){
        return name.equals(source)?dest:name;
    }
    static List<String> operations(MethodNode m,String source,String dest){
        // Compare instructions, not line numbers or frames. Record the actual
        // member/call endpoints, local slots, constants and branch targets.
        var body=code(m);
        var ops=new ArrayList<String>();
        for(var op:body){
            String v=switch(op){
                case MethodInsnNode i -> self(i.owner,source,dest)+"."+i.name+i.desc+":"+i.itf;
                case FieldInsnNode f -> self(f.owner,source,dest)+"."+f.name+":"+f.desc;
                case VarInsnNode a -> Integer.toString(a.var);
                case TypeInsnNode a -> self(a.desc,source,dest);
                case LdcInsnNode c -> c.cst.getClass().getName()+":"+c.cst;
                case IntInsnNode n -> Integer.toString(n.operand);
                case JumpInsnNode n -> Integer.toString(label(body,n.label));
                case IincInsnNode n -> n.var+":"+n.incr;
                case InsnNode ignored -> "";
                default -> throw new IllegalArgumentException("unreviewed body instruction "+op.getOpcode());
            };
            ops.add(op.getOpcode()+" "+v);
        }
        for(var block:m.tryCatchBlocks)
            ops.add("try "+label(body,block.start)+" "+label(body,block.end)+" "+
                    label(body,block.handler)+" "+block.type);
        return ops;
    }

    static int label(List<AbstractInsnNode> body, LabelNode l){
        AbstractInsnNode next=l;
        while(next!=null && next.getOpcode()<0)next=next.getNext();
        if(next==null)return body.size();
        int index=body.indexOf(next);
        check(index>=0,"branch without target");
        return index;
    }

    static <T> T one(Collection<T> rows,String field){
        check(rows.size()==1, "expected exactly one "+field+", saw "+rows.size());
        return rows.iterator().next();
    }
    static MethodNode exact(ClassNode c, String key){
        return one(c.methods.stream().filter(m->sig(m).equals(key)).toList(),c.name+"."+key);
    }
    static FieldNode field(ClassNode c,String key){
        return one(c.fields.stream().filter(f->ref(f).equals(key)).toList(),c.name+"."+key);
    }
    static boolean sameStatic(int left,int right){return ((left^right)&Opcodes.ACC_STATIC)==0;}

    static String accessor(MethodNode method,MethodNode after,ClassNode game,ClassNode result,Map<String,String> map){
        var marker=find(both(method.visibleAnnotations,method.invisibleAnnotations),MX+"gen/Accessor;");
        var kind=method.name.startsWith("get")?"get":method.name.startsWith("set")?"set":"";
        check(!kind.isEmpty() && method.name.length()>3,"unreviewed accessor "+method.name);
        String raw=text(marker,"value",Character.toLowerCase(method.name.charAt(3))+method.name.substring(4));
        String member=map.get(raw);
        check(member!=null, "unmapped accessor "+raw);
        var base=field(game,member);
        var live=field(result,member);
        var ops=code(after);
        boolean setter=kind.equals("set");
        check((base.access&Opcodes.ACC_STATIC)==0 && sameStatic(base.access,live.access)
                && (setter?"("+base.desc+")V":"()"+base.desc).equals(after.desc)
                && ops.size()==(setter?4:3) && ops.getFirst() instanceof VarInsnNode first && first.var==0 && first.getOpcode()==Opcodes.ALOAD
                && ops.getLast().getOpcode()==Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)
                && ops.get(ops.size()-2) instanceof FieldInsnNode f && f.owner.equals(result.name)
                && (f.name+":"+f.desc).equals(member)
                && f.getOpcode()==(setter?Opcodes.PUTFIELD:Opcodes.GETFIELD)
                && (!setter || ((live.access&Opcodes.ACC_FINAL)==0 && ops.get(1) instanceof VarInsnNode val && val.var==1
                       && val.getOpcode()==Type.getType(base.desc).getOpcode(Opcodes.ILOAD))),
                "incorrect access for "+method.name+" -> "+member);
        return member;
    }
    static String callKey(MethodInsnNode call){
        return member(call.owner,call.name,call.desc);
    }
    static String atTarget(String value,String at,Map<String,String> map){
        String selected=map.getOrDefault(value,value);
        if(at.equals("NEW")){
            var t=Type.getMethodType(selected);
            return member(t.getReturnType().getInternalName(),"<init>",Type.getMethodDescriptor(Type.VOID_TYPE,t.getArgumentTypes()));
        }
        return selected;
    }
    static List<Integer> calls(List<AbstractInsnNode> body,String target){
        var positions=new ArrayList<Integer>();
        for(int i=0;i<body.size();i++)if(body.get(i) instanceof MethodInsnNode op && callKey(op).equals(target))
            positions.add(i);
        return positions;
    }

    static List<MethodNode> select(ClassNode before,List<?> selectors,Map<String,String> map,
                                   boolean remap,List<String> unresolved){
        var selected=new LinkedHashMap<String,MethodNode>();
        for(Object key:selectors){
            String raw=(String)key;
            String mapped=remap?map.getOrDefault(raw,raw):raw;
            var matches=before.methods.stream().filter(m->mapped.equals(m.name)||mapped.equals(sig(m))||
                     mapped.equals(member(before.name,m.name,m.desc))||
                     (raw.equals("/<init>/") && m.name.equals("<init>"))).toList();
            if(matches.isEmpty()){
                // Non-remapped name arrays often include names from other
                // namespaces/integrations. Record those; never infer a hit.
                check(!remap && selectors.size()>1 && raw.matches("[a-zA-Z_$][a-zA-Z0-9_$]*"),
                        "missing mapped selector "+raw);
                unresolved.add(raw);
                continue;
            }
            check(matches.size()==1 || raw.equals("/<init>/"),"ambiguous selector "+raw);
            for(var m:matches)selected.put(sig(m),m);
        }
        check(!selected.isEmpty(),"no applicable call site");
        return new ArrayList<>(selected.values());
    }

    static boolean local(AbstractInsnNode n,int op,int number){
        return n instanceof VarInsnNode v && v.getOpcode()==op && v.var==number;
    }

    // Accept only the two reviewed non-static redirect shapes. Check which
    // operands go into the replacement, not just that the old call disappeared.
    static void redirect(MethodNode old, MethodNode handler, List<AbstractInsnNode> base,
                         List<AbstractInsnNode> now, String key, int site, String pair){
        int was=one(calls(base,key),"old target "+pair);
        var oldCall=(MethodInsnNode)base.get(was);
        check(calls(now,key).isEmpty() && (handler.access&Opcodes.ACC_STATIC)==0,
                "unexpected redirect "+pair);
        var inputs=new ArrayList<>(Arrays.asList(Type.getArgumentTypes(oldCall.desc)));
        if(oldCall.name.equals("<init>")){
            // NEW + DUP + this.<field> + invokespecial + ARETURN.
            check(handler.desc.equals(Type.getMethodDescriptor(Type.getObjectType(oldCall.owner),
                            inputs.toArray(Type[]::new))) && was==4 && base.size()==6 && site==3 && now.size()==12
                    && base.get(0) instanceof TypeInsnNode create && create.getOpcode()==Opcodes.NEW
                    && create.desc.equals(oldCall.owner) && base.get(1).getOpcode()==Opcodes.DUP
                    && local(base.get(2),Opcodes.ALOAD,0) && base.get(3) instanceof FieldInsnNode f
                    && f.getOpcode()==Opcodes.GETFIELD && base.get(5).getOpcode()==Opcodes.ARETURN
                    && local(now.get(0),Opcodes.ALOAD,0) && local(now.get(1),Opcodes.ALOAD,0)
                    && now.get(2) instanceof FieldInsnNode g && g.getOpcode()==Opcodes.GETFIELD
                    && g.name.equals(f.name) && g.owner.equals(f.owner) && g.desc.equals(f.desc),
                  "constructor redirect "+pair);
            check(now.get(4).getOpcode()==Opcodes.DUP && now.get(5) instanceof JumpInsnNode branch
                    && branch.getOpcode()==Opcodes.IFNONNULL && label(now,branch.label)==11
                    && now.get(6) instanceof TypeInsnNode npe && npe.getOpcode()==Opcodes.NEW
                    && npe.desc.equals("java/lang/NullPointerException") && now.get(7).getOpcode()==Opcodes.DUP
                    && now.get(8) instanceof LdcInsnNode constant && constant.cst instanceof String
                    && now.get(9) instanceof MethodInsnNode init && init.getOpcode()==Opcodes.INVOKESPECIAL
                    && init.owner.equals(npe.desc) && init.name.equals("<init>") && init.desc.equals("(Ljava/lang/String;)V")
                    && now.get(10).getOpcode()==Opcodes.ATHROW && now.get(11).getOpcode()==Opcodes.ARETURN,
                  "missing constructor result guard "+pair);
            return;
        }
        check(oldCall.getOpcode()==Opcodes.INVOKEINTERFACE,"unreviewed invocation "+pair);
        inputs.addFirst(Type.getObjectType(oldCall.owner));
        int count=inputs.size(), first=site-2*count-1;
        check(handler.desc.equals(Type.getMethodDescriptor(Type.getReturnType(oldCall.desc),inputs.toArray(Type[]::new)))
                && first>=count+1 && was>=count+1 && local(now.get(first+count),Opcodes.ALOAD,0),
              "replacement signature or receiver "+pair);
        var slots=new HashSet<Integer>();
        for(int i=0;i<count;i++){
            check(now.get(site-count+i) instanceof VarInsnNode read && read.getOpcode()==Opcodes.ALOAD
                    && read.var>=old.maxLocals && slots.add(read.var)
                    && local(now.get(first+count-i-1),Opcodes.ASTORE,read.var),
                  "argument spill/reload "+pair);
        }
        // The reviewed receiver is this.field and all actual arguments are
        // unmodified local reference loads in the same order.
        check(local(base.get(was-count-1),Opcodes.ALOAD,0) && local(now.get(first-count-1),Opcodes.ALOAD,0)
                && base.get(was-count) instanceof FieldInsnNode a && now.get(first-count) instanceof FieldInsnNode b
                && a.getOpcode()==Opcodes.GETFIELD && b.getOpcode()==Opcodes.GETFIELD
                && a.owner.equals(b.owner) && a.name.equals(b.name) && a.desc.equals(b.desc),
              "redirected field "+pair);
        for(int i=1;i<count;i++)
            check(base.get(was-i) instanceof VarInsnNode v && v.getOpcode()==Opcodes.ALOAD
                    && local(now.get(first-i),Opcodes.ALOAD,v.var),"redirected arguments "+pair);
    }
    static int callback(List<AbstractInsnNode> now, MethodNode handler, int site, String pair){
        int n=Type.getArgumentCount(handler.desc);
        check(n>=1 && (handler.access&Opcodes.ACC_STATIC)==0 && site>=n+1
                && now.get(site-1).getOpcode()==Opcodes.ACONST_NULL, "callback "+pair);
        for(int i=0;i<n;i++)
            check(local(now.get(site-n-1+i),Opcodes.ALOAD,i), "callback arguments "+pair);
        return site-n-1;
    }

    static final Set<String> sessions=new TreeSet<>();
    static Map<String,Object> inspectCall(MethodNode source,MethodNode added,ClassNode before,ClassNode after,Map<String,String> map){
        var marker=find(both(source.visibleAnnotations,source.invisibleAnnotations),MX+role(source)+";");
        var raw=attr(marker,"at",null);
        var at=raw instanceof List<?> list?(AnnotationNode)one(list,"at"):(AnnotationNode)raw;
        check(at!=null,"missing injection point");
        var placement=text(at,"value","");
        for(var entry : List.of(marker,at)){
            var allowed=entry==marker?Set.of("method","at","index","argsOnly","require","allow","remap")
                                     :Set.of("value","target","remap");
            for(int i=0;i<entry.values.size();i+=2)
                check(allowed.contains(entry.values.get(i)), "unsupported injection option "+entry.values.get(i));
        }
        var key=atTarget(text(at,"target",""),placement,(boolean)attr(at,"remap",true)?map:Map.of());
        var ignored=new ArrayList<String>();
        var original=select(before,(List<?>)attr(marker,"method",List.of()),map,(boolean)attr(marker,"remap",true),ignored);
        var hits=new ArrayList<String>();
        var self=member(after.name,added.name,added.desc);
        for(var old:original){
            var base=code(old);
            var now=code(exact(after,sig(old)));
            int site=one(calls(now,self),self+" invocation in "+sig(old));
            var pair=sig(old)+" -> "+sig(added)+" @"+placement;
            switch(role(source)+"/"+placement){
                case "injection/Inject/HEAD" -> check(callback(now,added,site,pair)==0,"head "+pair);
                case "injection/Inject/TAIL" -> {
                    callback(now,added,site,pair);
                    check(site==now.size()-2&&now.getLast().getOpcode()==Opcodes.RETURN,"tail "+pair);
                }
                case "injection/Inject/INVOKE" -> {
                    callback(now,added,site,pair);
                    one(calls(base,key),"old target "+pair);
                    check(one(calls(now,key),"new target "+pair)==site+1, "target order "+pair);
                }
                case "injection/Redirect/NEW","injection/Redirect/INVOKE" -> redirect(old,added,base,now,key,site,pair);
                case "injection/ModifyVariable/STORE" -> {
                    int index=(int)attr(marker,"index",-1);
                    check(index>=1 && (boolean)attr(marker,"argsOnly",false)
                        && (int)attr(marker,"require",-1)==1 && (int)attr(marker,"allow",-1)==1,"unreviewed store selector "+pair);
                    java.util.function.Predicate<AbstractInsnNode> store=op->op instanceof VarInsnNode v &&
                            v.var==index && op.getOpcode()==Opcodes.ASTORE;
                    check(base.stream().filter(store).count()==1 && now.stream().filter(store).count()==2
                         && site>=2 && now.get(site-1) instanceof VarInsnNode v && v.var==index && v.getOpcode()==Opcodes.ALOAD
                         && store.test(now.get(site+1)), "variable load/store "+pair);
                    int receiver=(added.access&Opcodes.ACC_STATIC)==0?1:0;
                    int atStore=site-2-receiver;
                    check(atStore>=0 && store.test(now.get(atStore))
                          && (receiver==0 || now.get(site-2) instanceof VarInsnNode selfLoad
                              && selfLoad.getOpcode()==Opcodes.ALOAD && selfLoad.var==0),
                          "variable adjustment moved from original store "+pair);
                    var remaining=new ArrayList<>(now);
                    remaining.subList(atStore+1,site+2).clear();
                    check(remaining.size()==base.size(),"extra adjusted instructions "+pair);
                    // The reviewed canonical constructor is straight-line. Removing
                    // the injected load/call/store must recover its entire body.
                    var clone=new MethodNode();
                    clone.tryCatchBlocks=new ArrayList<>();
                    for(var n:remaining){
                        check(!(n instanceof JumpInsnNode),"branching assignment");
                        clone.instructions.add(n.clone(Map.of()));
                    }
                    check(old.tryCatchBlocks.isEmpty() && exact(after,sig(old)).tryCatchBlocks.isEmpty()
                            && operations(old,before.name,before.name).equals(operations(clone,before.name,before.name)),
                          "nonlocal variable adjustment "+pair);
                }
                default -> throw new IllegalArgumentException("unsupported selector "+pair);
            }
            hits.add(sig(old));
        }
        check(after.methods.stream().mapToInt(m->calls(code(m),self).size()).sum()==hits.size(), "extra invocation "+self);
        return Map.of("at",placement,"target",key,"hits",hits,"absentAliases",ignored);
    }

    static void capture(ClassNode a,ClassNode b,ClassNode c,Map<String,String> mapping){
        var fields=new ArrayList<Map<String,Object>>();
        var methods=new ArrayList<Map<String,Object>>();
        var observed=new HashSet<MethodNode>();
        for(var f:a.fields){
            var annotations=both(f.visibleAnnotations,f.invisibleAnnotations);
            boolean shadow=find(annotations,MX+"Shadow;")!=null;
            boolean mutable=find(annotations,MX+"Mutable;")!=null;
            var live=field(c,ref(f));
            if(shadow)check(sameStatic(f.access,field(b,ref(f)).access),"shadow static "+ref(f));
            else check(b.fields.stream().noneMatch(o->ref(f).equals(ref(o))),"preexisting "+ref(f));
            check(sameStatic(live.access,f.access) && (!mutable || (live.access&Opcodes.ACC_FINAL)==0),"field "+ref(f));
            fields.add(Map.of("member",ref(f),"shadow",shadow,"mutable",mutable));
        }
        for(var m:a.methods){
            String direct=sig(m);
            if(m.name.equals("<init>")){
                var src=operations(m,a.name,b.name);
                check(m.desc.equals("()V") && src.getFirst().equals("25 0") && src.get(1).equals("183 java/lang/Object.<init>()V:false") && src.getLast().equals("177 "), "constructor claims "+a.name);
                if(src.size()>3){
                    check(src.size()==6 && src.get(2).equals("25 0")&& src.get(3).equals("3 ")&&src.get(4).startsWith("181 "+b.name+"."),"unknown initializer "+a.name);
                    int n=0;
                    for(var ctor:c.methods)if(ctor.name.equals("<init>")){
                        var inst=code(ctor);
                        check(inst.size()>=6 && inst.get(1) instanceof MethodInsnNode su && su.name.equals("<init>") && su.owner.equals(c.superName)
                                && inst.get(2) instanceof VarInsnNode receiver && receiver.var==0 && receiver.getOpcode()==Opcodes.ALOAD
                                && inst.get(3).getOpcode()==Opcodes.ICONST_0 && inst.get(4) instanceof FieldInsnNode store
                                && (store.getOpcode()+" "+store.owner+"."+store.name+":"+store.desc).equals(src.get(4)), "missing field initializer "+ctor.desc);
                        ++n;
                    }
                    check(n>0,"unapplied initializer");
                }
                continue;
            }
            var role=role(m);
            check(Set.of("Shadow","gen/Accessor","method","Overwrite","injection/Redirect","injection/Inject",
                    "injection/ModifyVariable").contains(role), "unreviewed role "+role);
            if(role.equals("Shadow")){
                check(sameStatic(m.access,exact(b,direct).access)&&sameStatic(m.access,exact(c,direct).access),"shadow "+direct);
                methods.add(Map.of("member",direct,"role",role));
                continue;
            }
            boolean handler=role.startsWith("injection/");
            var actual=one(c.methods.stream().filter(n->lineage(n).equals(a.name) && n.desc.equals(m.desc) &&
                (handler?n.name.endsWith("$"+m.name):n.name.equals(m.name))).toList(),a.name+"."+direct);
            check(observed.add(actual)&&sameStatic(m.access,actual.access),"ambiguous "+direct);
            var data=find(both(actual.visibleAnnotations,actual.invisibleAnnotations),MERGED);
            var mixin=find(both(a.visibleAnnotations,a.invisibleAnnotations),MX+"Mixin;");
            check(Objects.equals(attr(data,"priority",null),attr(mixin,"priority",1000)), "priority change "+direct);
            var session=text(data,"sessionId","");
            check(!session.isBlank(),"session "+direct); sessions.add(session);
            check(sessions.size()==1,"different export sessions");
            var row=new LinkedHashMap<String,Object>();
            row.put("member",direct);row.put("actual",sig(actual));row.put("role",role);
            if(role.equals("gen/Accessor")){
                check(c.interfaces.contains(a.name) && b.methods.stream().noneMatch(n -> sig(n).equals(direct)),
                        "missing generated accessor interface or collision "+direct);
                row.put("field",accessor(m,actual,b,c,mapping));
            }
            else{
                if(role.equals("Overwrite"))check(sameStatic(m.access,exact(b,direct).access),"overwrite "+direct);
                else check(b.methods.stream().noneMatch(n->sig(n).equals(sig(actual))),"collision "+direct);
                var expected=operations(m,a.name,b.name);
                var seen=operations(actual,b.name,b.name);
                if(!expected.equals(seen)){
                    for(int i=0;i<Math.min(expected.size(),seen.size());i++)if(!expected.get(i).equals(seen.get(i)))
                        throw new IllegalArgumentException(a.name+"."+direct+" #"+i+" "+expected.get(i)+" <> "+seen.get(i));
                    throw new IllegalArgumentException("instruction count "+a.name+"."+direct);
                }
                row.put("ops",seen.size());
                if(handler)row.put("placement",inspectCall(m,actual,b,c,mapping));
            }
            methods.add(row);
        }
        check(!observed.isEmpty(),"no verifiable merge for "+a.name);
        check(c.methods.stream().filter(m->!lineage(m).isEmpty()).allMatch(observed::contains),"unowned merged members in "+c.name);
        System.out.println(GSON.toJson(Map.of("mixin",a.name,"owner",b.name,"fields",fields,"methods",methods)));
    }
    // Inspect the pin-bound archive before launching any mod code. The
    // owner list is generated here from @Mixin, never supplied by callers.
    public static void main(String[] args) throws Exception {
        check(args.length==2 || args.length==4, "expected archive, plan [, pristine game, observed exports]");
        var info=JsonParser.parseString(Files.readString(Path.of(args[1]))).getAsJsonObject();
        var maps=info.getAsJsonObject("mappings");
        var owners=new LinkedHashSet<String>();
        try(var jar=new ZipFile(args[0]);var game=args.length==4?new ZipFile(args[2]):null) {
            for(var e:info.getAsJsonArray("mixins")){
                String entry=e.getAsString();
                var refs=object(maps.getAsJsonObject(entry));
                var source=read(jar,entry);
                String owner=target(source,refs);
                check(owners.add(owner),"multiple active mixins on "+owner);
                if(game==null){
                    System.out.println(owner);
                    continue;
                }
                var old=read(game,owner);
                var path=Path.of(args[3]).resolve(owner+".class");
                check(path.toRealPath().equals(path) && Files.size(path)<4*1024*1024,"invalid export");
                capture(source,old,parse(Files.readAllBytes(path),owner),refs);
            }
            check(!owners.isEmpty(),"no mixin target");
        }
    }
}
