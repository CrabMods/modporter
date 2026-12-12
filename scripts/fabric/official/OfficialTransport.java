import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;

/**
 * Close every original play S2C buffer over a matching, single, attributed
 * receiver. The payload is a value snapshot; it never retains the player's
 * buffer or mutable BlockPos, and does not expose client symbols to servers.
 */
final class OfficialTransport extends OfficialProjection.Visit {
    static final String MC="net.minecraft.";
    static final String BUF=MC+"network.FriendlyByteBuf";
    static final String XYZ=MC+"world.phys.Vec3";
    static final String POS=MC+"core.BlockPos";
    static final String VEC="org.joml.Vector3f";
    static final String RL=MC+"resources.ResourceLocation";
    static final String FABRIC="net.fabricmc.fabric.api.";
    static final String CLIENT=FABRIC+"client.networking.v1.ClientPlayNetworking";
    static final String NETWORK=FABRIC+"networking.v1.";
    static final String SERVER=NETWORK+"ServerPlayNetworking";
    static final String REGISTRY=NETWORK+"PayloadTypeRegistry";
    static final String PAYLOAD=MC+"network.protocol.common.custom.CustomPacketPayload";
    static final String TYPE=PAYLOAD+".Type";
    static final String CODEC=MC+"network.codec.StreamCodec";
    static final String PLAYER=MC+"server.level.ServerPlayer";
    static final String MINECRAFT=MC+"client.Minecraft";
    static final String PREFIX="ModPorterPlayPayload";
    static final String MSG="porterPayload", CTX="porterContext";
    static final Set<String> ENUMS=Set.of(MC+"world.InteractionHand",MC+"core.Direction");
    static void need(boolean yes,String why){OfficialProjection.require(yes,why);}
    record Part(String writer,String type) {
        String encode(int i){return "b."+writer+"(p.v"+i+");";}
        String decode(){
            return switch(writer){
                case "writeEnum" -> "b.readEnum("+type+".class)";
                case "writeBlockPos" -> "b.readBlockPos()";
                case "writeVector3f" -> "b.readVector3f()";
                case "writeBoolean" -> "b.readBoolean()";
                default -> throw new IllegalArgumentException(writer);
            };
        }
        String capture(String expr){
            return switch(writer){
                case "writeEnum" -> "java.util.Objects.requireNonNull("+expr+")";
                case "writeBlockPos" -> POS+".of("+expr+".asLong())";
                case "writeVector3f" -> "new "+VEC+"("+expr+")";
                case "writeBoolean" -> expr;
                default -> throw new IllegalArgumentException(writer);
            };
        }
    }
    record Channel(String id,boolean writable) {}
    record Place(OfficialTransport in,Tree tree,int start,int end) {}
    record Sender(Place place,List<Part> parts,String player,List<String> args) {}
    record Receiver(Place place,List<Part> parts,String client,List<String> declarations,
                    String call,String symbol) {}
    static final class Family {
        final TreeMap<String,Channel> declarations=new TreeMap<>();
        final Map<String,Integer> keys=new TreeMap<>();
        final Map<String,Sender> senders=new TreeMap<>();
        final Map<String,Receiver> receivers=new TreeMap<>();
        final Map<String,Integer> target=new TreeMap<>();
        final Map<String,Integer> expected=new TreeMap<>();
        final Set<String> active=new TreeSet<>();
        final Set<String> changed=new TreeSet<>();
        Place main;
        int factories;
        void expect(String k){expected.merge(k,1,Integer::sum);}
        void seen(String k){target.merge(k,1,Integer::sum);}
        void complete(String owner){
            need(main!=null&&!senders.isEmpty()&&senders.size()<=32
                &&senders.keySet().equals(receivers.keySet())&&factories==senders.size(),
                "unpaired packet source or receiver");
            StringBuilder hooks=new StringBuilder(),types=new StringBuilder();
            int i=0;
            for(var entry:senders.entrySet()){
                String key=entry.getKey(),name=PREFIX+(++i),fq=owner+"."+name;
                Channel channel=declarations.get(key);
                Sender tx=entry.getValue();
                Receiver rx=receivers.get(key);
                need(channel!=null&&!changed.contains(key)&&keys.getOrDefault(key,0)==2
                     &&active.add(channel.id())&&tx.parts().equals(rx.parts()),
                     "mutable, duplicate, nonlocal, or asymmetric payload "+key);
                List<String> fields=new ArrayList<>(), read=new ArrayList<>(), write=new ArrayList<>();
                List<String> args=new ArrayList<>();
                for(int n=0;n<tx.parts().size();n++) {
                    Part p=tx.parts().get(n);
                    fields.add(p.type()+" v"+n);
                    write.add(p.encode(n));read.add(p.decode());args.add(p.capture(tx.args().get(n)));
                    expect("wire:"+fq+"#"+p.writer());
                    expect("wire:"+fq+"#"+p.writer().replace("write","read"));
                }
                String check=channel.writable()?
                        "      if (!TYPE.id().equals("+key+")) {\n"+
                        "        throw new IllegalStateException(\"Changed play channel after registration\");\n"+
                        "      }\n":"";
                types.append("\n  public static record ").append(name).append('(')
                    .append(String.join(", ",fields)).append(") implements ").append(PAYLOAD).append(" {\n")
                    .append("    private static final ").append(TYPE).append("<").append(name)
                    .append("> TYPE = new ").append(TYPE).append("<>(").append(key).append(");\n")
                    .append("    private static final ").append(CODEC).append("<").append(BUF).append(", ")
                    .append(name).append("> CODEC =\n        ").append(CODEC).append(".of((b, p) -> {\n          ")
                    .append(String.join("\n          ",write)).append("\n        }, b -> new ").append(name)
                    .append("(").append(String.join(", ",read)).append("));\n")
                    .append("    public static ").append(TYPE).append("<").append(name).append("> channel() {\n")
                    .append(check).append("      return TYPE;\n    }\n")
                    .append("    @Override public ").append(TYPE).append("<").append(name)
                    .append("> type() { return TYPE; }\n  }\n");
                hooks.append("    ").append(REGISTRY).append(".playS2C().register(")
                     .append(name).append(".channel(), ").append(name).append(".CODEC);\n");
                String send="var "+MSG+" = new "+fq+"("+String.join(", ",args)+");\n"+
                        "    "+fq+".channel();\n    "+SERVER+".send("+tx.player()+", "+MSG+");";
                swap(tx.place(),send,"typed-play-send",key,fq);
                String receive=CLIENT+".registerGlobalReceiver("+fq+".channel(),\n"+
                    "        ("+MSG+", "+CTX+") -> {\n"+
                    "          var "+rx.client()+" = "+CTX+".client();\n"+
                    "          "+String.join("\n          ",rx.declarations())+"\n"+
                    "          "+rx.call()+";\n        })";
                swap(rx.place(),receive,"typed-play-receive",key,fq);
                expect("send:"+fq);expect("receive:"+fq);expect("register:"+fq);
                expect("callback:"+rx.symbol());
                main.in().site(main.tree(),"typed-play-registration",key,channel.id()+":"+tx.parts());
                if(channel.writable())main.in().site(main.tree(),"play-channel-stability",key,
                        "preserve mutable field; reject changed value after registration");
            }
            main.in().edit(main.start(),main.start(),"  "+hooks.toString().stripLeading()+"  ");
            main.in().edit(main.end(),main.end(),types.toString());
        }
        void swap(Place p,String text,String role,String key,String fq){
            p.in().edit(p.start(),p.end(),text);p.in().site(p.tree(),role,key,fq);
        }
    }
    final Family family;
    final boolean original;
    OfficialTransport(OfficialProjection.Graph g,JavacTask t,CompilationUnitTree u,String p,boolean original)
            throws IOException {
        super(g,t,u,p);
        this.family=g.transport;this.original=original;
        if(original)need(!source.contains(PREFIX)&&!source.contains(MSG)&&!source.contains(CTX),
                "reserved channel name");
    }
    String key(Element e){
        return e instanceof VariableElement f && f.getKind()==ElementKind.FIELD && f.asType().toString().equals(RL)
                ?owner(f.getEnclosingElement())+"."+f.getSimpleName():null;
    }
    String channel(Tree t) {
        String id=key(at(t));
        need(id!=null && t instanceof MemberSelectTree member && at(member.getExpression()) instanceof TypeElement,
                "non-static or unowned play identifier");
        return id;
    }
    String value(Tree t) {
        Object val=t instanceof LiteralTree l?l.getValue():at(t) instanceof VariableElement e?e.getConstantValue():null;
        if (t instanceof MemberSelectTree m && !(at(m.getExpression()) instanceof TypeElement))return "";
        return val instanceof String s?s:"";
    }
    @Override public Void visitVariable(VariableTree tree,Void p){
        if(original){
            Element e=trees.getElement(getCurrentPath());
            String name=key(e);
            if(name!=null && e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                    &&tree.getInitializer() instanceof NewClassTree init&&init.getArguments().size()==2
                    &&init.getClassBody()==null&&kind(init).equals(RL)){
                String ns=value(init.getArguments().get(0)),path=value(init.getArguments().get(1));
                if(ns.matches("[a-z0-9_.-]+")&&path.matches("[a-z0-9/_.-]+")){
                    var top=getCurrentPath().getParentPath().getLeaf();
                    need(top instanceof ClassTree,"unowned ID");
                    ClassTree decl=(ClassTree)top;
                    // Loading a config/registry or client class before the main
                    // initializer completes is not an equivalent side effect.
                    boolean fieldsOnly=decl.getMembers().stream().allMatch(x->x instanceof MethodTree ||
                         x instanceof VariableTree f && f.getModifiers().getFlags().contains(Modifier.STATIC)
                            &&f.getInitializer() instanceof NewClassTree n&&kind(n).equals(RL)
                            &&n.getArguments().size()==2&&value(n.getArguments().getFirst()).matches("[a-z0-9_.-]+")
                            &&value(n.getArguments().getLast()).matches("[a-z0-9/_.-]+"));
                    if(fieldsOnly&&decl.getExtendsClause()==null&&decl.getImplementsClause().isEmpty()&&
                            e.getEnclosingElement().getModifiers().contains(Modifier.PUBLIC)&&
                            ((TypeElement)e.getEnclosingElement()).getNestingKind()==NestingKind.TOP_LEVEL)
                        need(family.declarations.put(name,new Channel(ns+":"+path,
                            !e.getModifiers().contains(Modifier.FINAL)))==null,"duplicate field");
                }
            }
        }
        return super.visitVariable(tree,p);
    }
    void use(){
        if(!original)return;
        String id=key(trees.getElement(getCurrentPath()));
        if(id!=null)family.keys.merge(id,1,Integer::sum);
    }
    @Override public Void visitIdentifier(IdentifierTree t,Void v){
        use();return super.visitIdentifier(t,v);
    }
    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
        use();return super.visitMemberSelect(t,v);
    }
    @Override public Void visitAssignment(AssignmentTree t,Void v){
        String k=key(at(t.getVariable()));
        if(original&&k!=null)family.changed.add(k);
        return super.visitAssignment(t,v);
    }
    @Override public Void visitMethod(MethodTree t,Void v){
        var e=(ExecutableElement)trees.getElement(getCurrentPath());
        if(original&&owner(e.getEnclosingElement()).equals(graph.main)&&e.getSimpleName().contentEquals("onInitialize")
                &&override(e,OfficialProjection.MAIN)){
            Tree decl=getCurrentPath().getParentPath().getLeaf();
            need(family.main==null&&t.getBody()!=null&&decl instanceof ClassTree&&
                    t.getBody().getStatements().stream().allMatch(stmt->stmt instanceof ExpressionStatementTree),
                    "nonlinear main initializer");
            family.main=new Place(this,t,end(t.getBody())-1,end(decl)-1);
        }
        return super.visitMethod(t,v);
    }
    ExecutableElement method(Tree t) {
        if(at(t) instanceof ExecutableElement m)return m;
        throw new IllegalArgumentException("unattributed expression");
    }
    MethodInvocationTree invocation(Tree tree){
        if(tree instanceof ExpressionStatementTree e&&e.getExpression() instanceof MethodInvocationTree c)return c;
        if(tree instanceof MethodInvocationTree c)return c;
        throw new IllegalArgumentException("unexpected packet operation");
    }
    boolean exact(MethodInvocationTree call,String type,String method) {
        var e=method(call);
        return owner(e.getEnclosingElement()).equals(type)&&e.getSimpleName().contentEquals(method);
    }
    MethodTree directStatement(Tree t){
        TreePath p=TreePath.getPath(unit,t);
        need(p!=null && p.getParentPath().getLeaf() instanceof ExpressionStatementTree
                &&p.getParentPath().getParentPath().getLeaf() instanceof BlockTree
                &&p.getParentPath().getParentPath().getParentPath().getLeaf() instanceof MethodTree,
                "nonlinear packet call");
        return (MethodTree)p.getParentPath().getParentPath().getParentPath().getLeaf();
    }
    boolean staticCall(MethodInvocationTree call) {
        return call.getMethodSelect() instanceof MemberSelectTree m && at(m.getExpression()) instanceof TypeElement;
    }
    boolean on(MethodInvocationTree call,Element receiver) {
        return call.getMethodSelect() instanceof MemberSelectTree m && m.getExpression() instanceof IdentifierTree
                && receiver.equals(at(m.getExpression()));
    }
    Part shape(String name,String kind){
        need(switch(name) {
            case "writeEnum" -> ENUMS.contains(kind);
            case "writeBlockPos" -> kind.equals(POS);
            case "writeVector3f" -> kind.equals(VEC);
            case "writeBoolean" -> kind.equals("boolean");
            default -> false;
        },"unknown wire type "+name+":"+kind);
        return new Part(name,kind);
    }
    void sending(MethodInvocationTree call) {
        var host=directStatement(call);
        var enclosing=method(host);
        var lines=host.getBody().getStatements();
        var args=call.getArguments();
        need(staticCall(call)&&signature(method(call)).equals("("+PLAYER+","+RL+","+BUF+")")
                &&lines.size()>=3&&lines.size()<=18&&invocation(lines.getLast())==call
                &&enclosing.getModifiers().contains(Modifier.STATIC)&&enclosing.getReturnType().getKind()==TypeKind.VOID
                &&lines.getFirst() instanceof VariableTree,"unreviewed send shape");
        var buf=(VariableTree)lines.getFirst();
        var factory=invocation(buf.getInitializer());
        need(exact(factory,NETWORK+"PacketByteBufs","create")&&staticCall(factory)&&factory.getArguments().isEmpty()
                &&kind(buf.getType()).equals(BUF)&&args.get(2) instanceof IdentifierTree&&at(buf).equals(at(args.get(2))),
                "unreviewed sender buffer");
        List<Part> parts=new ArrayList<>();
        List<String> values=new ArrayList<>();
        Set<Element> params=new LinkedHashSet<>();
        need(args.get(0) instanceof IdentifierTree&&kind(args.get(0)).equals(PLAYER)&&params.add(at(args.get(0))),
                "unowned player");
        for(var line:lines.subList(1,lines.size()-1)){
            var write=invocation(line);
            need(write.getArguments().size()==1&&on(write,at(buf))
                    &&owner(method(write).getEnclosingElement()).equals(BUF),"unreviewed buffer write");
            var val=write.getArguments().getFirst();
            var part=shape(method(write).getSimpleName().toString(),kind(val));
            ExpressionTree param=val;
            if(part.type().equals(VEC)){
                var vector=invocation(val);
                need(exact(vector,XYZ,"toVector3f")&&vector.getArguments().isEmpty()
                        &&vector.getMethodSelect() instanceof MemberSelectTree,"unreviewed vector narrowing");
                param=((MemberSelectTree)vector.getMethodSelect()).getExpression();
                need(kind(param).equals(XYZ),"not a game vector");
            }
            need(param instanceof IdentifierTree&&params.add(at(param)),"captured value or duplicated argument");
            parts.add(part);values.add(raw(val));
        }
        need(params.equals(new LinkedHashSet<>(enclosing.getParameters())),"unconsumed sender parameters");
        String id=channel(args.get(1));
        var where=new Place(this,call,start(buf),end(lines.getLast()));
        need(family.senders.put(id,new Sender(where,parts,raw(args.getFirst()),values))==null,
                "duplicate channel sender");
    }
    void receiving(MethodInvocationTree call){
        var host=directStatement(call);
        var caller=method(host);
        var args=call.getArguments();
        need(staticCall(call)&&owner(caller.getEnclosingElement()).equals(graph.client)
                &&caller.getSimpleName().contentEquals("onInitializeClient")
                &&override(caller,OfficialProjection.CLIENT)&&args.size()==2
                &&signature(method(call)).equals("("+RL+","+CLIENT+".PlayChannelHandler)")
                &&args.get(1) instanceof LambdaExpressionTree,"non-client receiver");
        var lambda=(LambdaExpressionTree)args.get(1);
        need(lambda.getParameters().size()==4&&lambda.getBody() instanceof BlockTree,"unknown receiver");
        var lines=((BlockTree)lambda.getBody()).getStatements();
        need(lines.size()>=2&&lines.size()<=17,"unreviewed receiver length");
        var params=lambda.getParameters();
        var client=at(params.getFirst());
        var buf=at(params.get(2));
        List<Part> parts=new ArrayList<>();
        List<String> dst=new ArrayList<>();
        Set<Element> locals=new LinkedHashSet<>();
        for(var statement:lines.subList(0,lines.size()-1)){
            need(statement instanceof VariableTree,"nonlinear receiver");
            var decl=(VariableTree)statement;
            String type=at(decl).asType().toString();
            var value=decl.getInitializer();
            String result=MSG+".v"+parts.size()+"()";
            if(type.equals(XYZ)){
                need(value instanceof NewClassTree && ((NewClassTree)value).getArguments().size()==1
                        &&kind(value).equals(XYZ)&&((NewClassTree)value).getClassBody()==null&&
                        signature(method(value)).equals("("+VEC+")"),"unreviewed vector decoding");
                value=((NewClassTree)value).getArguments().getFirst();
                result="new "+XYZ+"("+result+")";
                type=VEC;
            }
            var read=invocation(value);
            need(on(read,buf)&&owner(method(read).getEnclosingElement()).equals(BUF)
                    &&kind(read).equals(type),"unmatched read receiver or value type");
            var op=method(read).getSimpleName().toString();
            need(op.startsWith("read"),"not a buffer read");
            var part=shape("write"+op.substring(4),type);
            if(op.equals("readEnum")){
                need(read.getArguments().size()==1&&read.getArguments().getFirst() instanceof MemberSelectTree c
                       &&c.getIdentifier().contentEquals("class")&&owner(at(c.getExpression())).equals(type),
                       "enum class and destination differ");
            }else need(read.getArguments().isEmpty(),"extra read arguments");
            need(decl.getModifiers().getAnnotations().isEmpty()&&locals.add(at(decl)),"unsupported local declaration");
            parts.add(part); dst.add(source.substring(start(decl),start(decl.getInitializer()))+result+";");
        }
        var execute=invocation(lines.getLast());
        need(on(execute,client)&&execute.getArguments().size()==1&&kind(((MemberSelectTree)execute.getMethodSelect())
                .getExpression()).equals(MINECRAFT)&&method(execute).getSimpleName().contentEquals("execute")
                &&signature(method(execute)).equals("(java.lang.Runnable)")&&
                execute.getArguments().getFirst() instanceof LambdaExpressionTree,"unsupported scheduling");
        var action=(LambdaExpressionTree)execute.getArguments().getFirst();
        need(action.getParameters().isEmpty()&&action.getBody() instanceof MethodInvocationTree,"ambiguous callback");
        var callback=(MethodInvocationTree)action.getBody();
        var member=method(callback);
        need(staticCall(callback)&&member.getModifiers().contains(Modifier.STATIC)&&
                member.getReturnType().getKind()==TypeKind.VOID,"receiver must call a void static consumer");
        for(Element local:locals)need(!unused(callback,local),"unused payload field");
        for(int index=1;index<4;index++)need(unused(callback,at(params.get(index))),"captured network context");
        need(!unused(callback,client),"receiver must retain client");
        String id=channel(args.getFirst());
        var where=new Place(this,call,start(call),end(call));
        need(family.receivers.put(id,new Receiver(where,parts,client.getSimpleName().toString(),dst,
                raw(callback),name(member)))==null,"duplicate channel receiver");
    }
    @Override public Void visitMemberReference(MemberReferenceTree t,Void p){
        var m=trees.getElement(getCurrentPath());
        if(original&&m instanceof ExecutableElement method)
            need(!Set.of(SERVER,CLIENT,NETWORK+"PacketByteBufs").contains(owner(method.getEnclosingElement())),
                    "escaped networking method");
        return super.visitMemberReference(t,p);
    }
    String generic(Tree value) {
        var mirror=trees.getTypeMirror(TreePath.getPath(unit,value));
        need(mirror instanceof javax.lang.model.type.DeclaredType typed&&typed.getTypeArguments().size()==1
                &&task.getTypes().erasure(typed).toString().equals(TYPE),"missing payload type argument");
        return ((javax.lang.model.type.DeclaredType)mirror).getTypeArguments().getFirst().toString();
    }
    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
        var e=trees.getElement(getCurrentPath());
        if(e instanceof ExecutableElement m) {
            String type=owner(m.getEnclosingElement()),op=m.getSimpleName().toString();
            if(original){
                if(type.equals(SERVER)&&op.equals("send"))sending(t);
                else if(type.equals(CLIENT)&&op.equals("registerGlobalReceiver"))receiving(t);
                else if(type.equals(NETWORK+"PacketByteBufs")&&op.equals("create"))family.factories++;
                else need(!Set.of(SERVER,CLIENT,NETWORK+"PacketByteBufs").contains(type),
                        "unreviewed network operation "+name(m));
            } else {
                var args=t.getArguments();
                if(type.equals(SERVER)&&op.equals("send")) {
                    need(signature(m).equals("("+PLAYER+","+PAYLOAD+")"),"unexpected typed sender");
                    family.seen("send:"+kind(args.get(1)));
                } else if(type.equals(CLIENT)&&op.equals("registerGlobalReceiver")) {
                    need(signature(m).equals("("+TYPE+","+CLIENT+".PlayPayloadHandler)"),"unexpected typed receiver");
                    family.seen("receive:"+generic(args.getFirst()));
                } else if(type.equals(REGISTRY)&&op.equals("register")) {
                    need(signature(m).equals("("+TYPE+","+CODEC+")"),"unexpected typed registration");
                    family.seen("register:"+generic(args.getFirst()));
                } else if(type.equals(BUF)&& (op.startsWith("write")||op.startsWith("read"))) {
                    var enclosing=getCurrentPath();
                    while(enclosing!=null&&!(enclosing.getLeaf() instanceof ClassTree))enclosing=enclosing.getParentPath();
                    String cls=owner(trees.getElement(enclosing));
                    if(cls.startsWith(graph.main+"."+PREFIX))family.seen("wire:"+cls+"#"+op);
                }
                String key="callback:"+name(m);
                if(family.expected.containsKey(key))family.seen(key);
            }
        }
        return super.visitMethodInvocation(t,v);
    }
}
