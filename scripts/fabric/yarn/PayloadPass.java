import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;

/**
 * Join the authored private packet factory, every sender and every matching
 * receiver by javac symbol. Migrate a closed family of one-float play-S2C
 * channels. No runtime channel test, identifier lookup or fallback branch.
 */
public final class PayloadPass {
    private PayloadPass() {}
    static final String PACKET = "net.minecraft.network.packet.";
    static final String OLD = PACKET + "s2c.play.CustomPayloadS2CPacket";
    static final String NEXT = PACKET + "s2c.common.CustomPayloadS2CPacket";
    static final String ID = YarnContract.ID;
    static final String BUFFER = "net.minecraft.network.PacketByteBuf";
    static final String TYPE = PACKET + "CustomPayload";
    static final String CLIENT = "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking";
    static final String ENTRY = "net.fabricmc.api.ClientModInitializer";
    static final String EXECUTE = "net.minecraft.util.thread.ThreadExecutor#execute(java.lang.Runnable)";
    static final String RECV = "#registerGlobalReceiver";
    static final String SERVER = "net.minecraft.server.network.ServerPlayNetworkHandler";
    static final String COMMON = "net.minecraft.server.network.ServerCommonNetworkHandler";
    static final String PLAYER = "net.minecraft.server.network.ServerPlayerEntity";
    static final String FABRIC = "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry";
    static final String PREFIX = "ModPorterPlayS2C";
    static final String CODEC = "net.minecraft.network.codec.PacketCodec";
    static final String ASN = "net.minecraft.client.MinecraftClient";

    static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        Unsupported(String why) { super("unsupported payload family: " + why); }
    }

    static void need(boolean ok, String why) {
        if (!ok) throw new Unsupported(why);
    }
    record Cut(int a, int b, String before, String after) {}
    record Site(String path, int line, String field, String rule) {}
    record Handler(String field, String owner, String call, String getter, String setter) {}
    record Channel(String owner, String field, String id, String type) {}
    record Report(List<Channel> channels, List<Site> sites, String mainClass, String mainPath,
                  List<Handler> handlers, List<YarnPass.Problem> targetErrors) {}
    record Factory(Scan scan, MethodTree tree, ExecutableElement method) {}
    record Send(Scan scan, MethodInvocationTree call, VariableElement id, ExecutableElement method) {}
    record Listener(Scan scan, MethodInvocationTree call, VariableElement id, ExecutableElement callback,
                    String client, String local, String inner, String getter, String setter) {}
    record FileRole(Scan scan, VariableTree variable, String channel) {}

    static final class Flow {
        final List<Factory> factories = new ArrayList<>();
        final List<Send> senders = new ArrayList<>();
        final List<Listener> listeners = new ArrayList<>();
        final Map<VariableElement, FileRole> ids = new HashMap<>();
        final Map<ExecutableElement,Integer> calls = new HashMap<>();
        final Set<ExecutableElement> firstCalls = new HashSet<>();
        final Set<ExecutableElement> straightLine = new HashSet<>();
        final Set<NewClassTree> packetAllocations = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<ExecutableElement> references = new HashSet<>();
        final Set<String> owners = new HashSet<>();
        final Map<String,String> idByChannel = new HashMap<>();
        final List<Site> sites = new ArrayList<>();
        final List<Scan> scans = new ArrayList<>();
        final Map<VariableElement,Channel> family = new LinkedHashMap<>();
        final List<YarnPass.Problem> errors = new ArrayList<>();
        final String client;

        Flow(String client) { this.client=client; }

        void connect() {
            need(factories.size() == 1 && !senders.isEmpty() && !listeners.isEmpty(), "no unique closed factory");
            Factory factory = factories.getFirst();
            Scan parent = factory.scan();
            String owner = parent.name(factory.method().getEnclosingElement());
            need(client != null && owners.contains(client) && owners.contains(owner), "entry or channel owner");
            need(calls.getOrDefault(factory.method(),0) == senders.size()
                    && !references.contains(factory.method()), "unmatched factory call/reference");
            parent.checkCommon(factory);
            need(packetAllocations.size()==1 && !references.stream().anyMatch(m -> parent.name(
                    m.getEnclosingElement()).equals(OLD)), "alternative packet constructor or reference");
            Set<String> urls = new HashSet<>();
            for (Send send : senders) {
                need(factory.method().equals(send.method()) && send.scan() == parent,
                        "external sender or multiple factories");
                var id = send.id();
                FileRole role = ids.get(id);
                need(role != null && role.scan() == parent && id.getEnclosingElement().equals(
                        factory.method().getEnclosingElement()), "dynamic, external or nonliteral identifier");
                if (family.containsKey(id)) continue;
                need(urls.add(role.channel()) && !role.channel().startsWith("minecraft:")
                        && !role.channel().startsWith("fabric:"), "duplicate or reserved channel");
                String key = id.getSimpleName().toString();
                need((owner + "." + key).equals(idByChannel.get(role.channel())), "non-unique identifier declaration");
                family.put(id,new Channel(owner,key,role.channel(),PREFIX + "Message" + family.size()));
            }
            Set<VariableElement> closed = new HashSet<>();
            for (Listener listener : listeners) {
                var callback = listener.callback();
                need(closed.add(listener.id()) && family.containsKey(listener.id()),"unmatched or duplicate listener");
                need(!references.contains(callback) && calls.getOrDefault(callback,0) == 1
                        && firstCalls.contains(callback) && straightLine.contains(callback),
                        "client registration must be invoked directly from client initializer");
                need(!listener.scan().path.equals(parent.path), "cannot load client references in common registration");
                need(listener.scan().packageName().equals(parent.packageName()),"split channel packages");
            }
            need(closed.equals(family.keySet()) && closed.size() <= 256, "incomplete or oversized channel pairing");
            for (Scan scan : scans) {
                need(!scan.text.contains(PREFIX), "generated symbol collides with existing source");
                need(!scan.text.contains("PayloadTypeRegistry") && !scan.text.contains("unregisterGlobalReceiver"),
                        "requires separate registration conflict review");
            }
            need(owners.stream().noneMatch(n -> n.startsWith("net.fabricmc.") || n.startsWith("net.minecraft.")
                    || n.startsWith("io.netty.")), "project masks an API package");
            parent.replaceFactory(factory);
            for (Send sender : senders) sender.scan().replaceSend(sender, family.get(sender.id()));
            for (Listener listener : listeners) listener.scan().replaceListener(listener, family.get(listener.id()));
        }

        List<Handler> callbacks() {
            return listeners.stream().map(l -> new Handler(family.get(l.id()).field(),
                    l.scan().name(l.callback().getEnclosingElement()),l.scan().key(l.callback()),
                    l.getter(),l.setter())).toList();
        }

        String initializer() { return factories.getFirst().scan().packageName() + "." + PREFIX + "Bootstrap"; }
        String mainPath() {
            String host = factories.getFirst().scan().path;
            return host.substring(0,host.lastIndexOf('/')+1) + PREFIX + "Bootstrap.java";
        }
        String source() {
            String owner = factories.getFirst().scan().packageName();
            String init = PREFIX + "Bootstrap";
            var out = new StringBuilder("package " + owner + ";\n\n")
                    .append("import net.fabricmc.api.ModInitializer;\n")
                    .append("import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;\n")
                    .append("import net.minecraft.network.PacketByteBuf;\n")
                    .append("import net.minecraft.network.codec.PacketCodec;\n")
                    .append("import net.minecraft.network.packet.CustomPayload;\n\n")
                    .append("// Registered before client receivers, also present on a dedicated server.\n")
                    .append("public final class " + init + " implements ModInitializer {\n")
                    .append("    @Override public void onInitialize() {\n");
            for (Channel ch : family.values()) {
                out.append("        PayloadTypeRegistry.playS2C().register(" + ch.type() + ".Channel.ID, "
                        + ch.type() + ".CODEC);\n");
            }
            out.append("    }\n");
            for (Channel ch : family.values()) {
                String type = ch.type();
                out.append("""

                    static record %1$s(float value) implements CustomPayload {
                        static final class Channel {
                            static final Id<%1$s> ID = new Id<>(%2$s.%3$s);
                        }

                        static final PacketCodec<PacketByteBuf, %1$s> CODEC =
                                CustomPayload.codecOf(%1$s::write, %1$s::read);

                        private void write(PacketByteBuf buf) {
                            buf.writeFloat(value);
                        }

                        private static %1$s read(PacketByteBuf buf) {
                            // The former S2C codec consumed the entire bounded payload.
                            // A one-field receiver ignored any remaining channel data.
                            if (buf.readableBytes() > 1048576) {
                                throw new IllegalArgumentException("Payload may not be larger than 1048576 bytes");
                            }
                            float value = buf.readFloat();
                            buf.skipBytes(buf.readableBytes());
                            return new %1$s(value);
                        }

                        @Override public Id<%1$s> getId() { return Channel.ID; }
                    }
                """.formatted(type,ch.owner(),ch.field()));
            }
            return out.append("}\n").toString();
        }
    }

    static final class Scan extends YarnPass.Visit {
        final Flow flow;
        final List<Cut> edits = new ArrayList<>();

        Scan(JavacTask task, CompilationUnitTree unit, String path, Flow flow) throws IOException {
            super(task,unit,path);
            this.flow=flow;
            flow.scans.add(this);
        }

        String packageName() { return unit.getPackageName().toString(); }

        void replace(Tree node, String value, String rule, String field) {
            need(start(node) >= 0 && end(node) > start(node),"unlocated edit");
            edits.add(new Cut(start(node),end(node),raw(node),value));
            flow.sites.add(new Site(path,Math.toIntExact(line(start(node))),field,rule));
        }

        void checkCommon(Factory f) {
            // Registration resolves the very same public channel constants before
            // client initialization, including on a dedicated server. Never move
            // initialization with a hook, superclass, volatile read or client code.
            String owner=name(f.method().getEnclosingElement());
            need(unit.getTypeDecls().size()==1 && unit.getTypeDecls().getFirst() instanceof ClassTree,
                    "non-unique common class");
            var cls=(ClassTree)unit.getTypeDecls().getFirst();
            need(cls.getKind()==Tree.Kind.CLASS && name(resolved(cls)).equals(owner)
                    && path.endsWith("/"+owner.replace('.','/')+".java")
                    && cls.getExtendsClause()==null && cls.getImplementsClause().isEmpty()
                    && cls.getModifiers().getAnnotations().isEmpty()
                    && !text.contains("net.minecraft.client.") && !text.contains("net.fabricmc.api.Environment"),
                    "non-common channel class");
            for (var member:cls.getMembers()) {
                if (member instanceof MethodTree) continue;
                if (!(member instanceof VariableTree value)) throw new Unsupported("class initializer or nested class");
                var field=variable(value);
                need(field.getAnnotationMirrors().isEmpty(),"decorated static");
                if (flow.ids.containsKey(field)) continue;
                need(field.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))
                        && value.getInitializer() instanceof NewClassTree init && init.getClassBody()==null
                        && signature(init,"java.util.HashMap#<init>()"), "observable static initialization");
            }
        }

        void replaceFactory(Factory f) {
            // Keep a private packet factory. Its callers still use the same
            // sendPacket instruction and update cached state only after send.
            var old = f.tree();
            List<? extends Tree> imports = unit.getImports().stream()
                    .filter(i -> i.getQualifiedIdentifier().toString().equals(OLD)).toList();
            need(imports.size() == 1 && !raw(imports.getFirst()).contains("/"),"expected exact packet import");
            replace(imports.getFirst(),"import " + NEXT + ";","typed-packet-import","");
            String source = raw(old);
            need(!source.contains("/") && !source.contains("@"),"decorated factory");
            replace(old,"private static CustomPayloadS2CPacket " + f.method().getSimpleName()
                    + "(" + TYPE + " payload) {\n\t\treturn new CustomPayloadS2CPacket(payload);\n\t}",
                    "typed-private-factory","");
        }

        void replaceSend(Send s, Channel channel) {
            var call = s.call();
            need(!raw(call).contains("/"),"annotated sender");
            replace(call,raw(call.getMethodSelect()) + "(new " + PREFIX + "Bootstrap." + channel.type()
                    + "(" + raw(call.getArguments().getLast()) + "))","typed-packet-send",channel.field());
        }

        void replaceListener(Listener l, Channel channel) {
            var call = l.call();
            var literal = raw(call);
            need(!literal.contains("/*") && !literal.contains("//") && !literal.contains("@")
                    && !literal.contains("ModPorterPlayS2C"), "decorated receiver");
            String p = "modPorterPayload";
            String c = "modPorterContext";
            need(!text.contains(p) && !text.contains(c), "client lambda symbol collision");
            // The exact target addon issues the one client.execute itself.
            // Use context.client(), not an early player() or an extra schedule.
            String changed = raw(call.getMethodSelect()) + "(" + PREFIX + "Bootstrap." + channel.type()
                    + ".Channel.ID, (" + p + ", " + c + ") -> {\n"
                    + "\t\t\t" + ASN + " " + l.client() + " = " + c + ".client();\n"
                    + "\t\t\tfloat " + l.local() + " = " + p + ".value();\n"
                    + "\t\t\t" + l.inner() + "\n\t\t})";
            replace(call,changed,"typed-scheduled-receiver",channel.field());
        }

        String apply(String previous) {
            // Stage one can edit the same source file (e.g. channel constants).
            // Re-scope every cut to one unique unmodified fragment in that draft.
            var adjusted = new ArrayList<Cut>();
            for (Cut cut : edits) {
                int pos = previous.indexOf(cut.before());
                need(pos >= 0 && previous.lastIndexOf(cut.before()) == pos
                        && text.indexOf(cut.before()) == cut.a() && text.lastIndexOf(cut.before()) == cut.a(),"stale or repeated fragment");
                adjusted.add(new Cut(pos,pos+cut.before().length(),cut.before(),cut.after()));
            }
            adjusted.sort(Comparator.comparingInt(Cut::a));
            int cursor = 0;
            var result = new StringBuilder();
            for (var cut : adjusted) {
                need(cursor <= cut.a(),"overlapping payload edits");
                result.append(previous,cursor,cut.a()).append(cut.after());
                cursor=cut.b();
            }
            return result.append(previous,cursor,previous.length()).toString();
        }

        ExecutableElement executable(Tree t) {
            Element e = resolved(t);
            if (!(e instanceof ExecutableElement m)) throw new Unsupported("unresolved packet executable");
            return m;
        }
        boolean signature(Tree t, String k) { return t != null && key(executable(t)).equals(k); }
        VariableElement variable(Tree t) {
            Element e = resolved(t);
            if (!(e instanceof VariableElement v)) throw new Unsupported("unresolved channel variable");
            return v;
        }
        boolean ref(Tree t, Element v) { return t instanceof IdentifierTree && v.equals(resolved(t)); }
        ExecutableElement enclosing() {
            for (TreePath p = getCurrentPath(); p != null; p=p.getParentPath()) {
                if (p.getLeaf() instanceof MethodTree) return (ExecutableElement)trees.getElement(p);
            }
            return null;
        }
        @Override public Void visitClass(ClassTree t, Void unused) {
            Element e=trees.getElement(getCurrentPath());
            if (e instanceof TypeElement type && type.getNestingKind()==NestingKind.TOP_LEVEL) {
                String fqn=name(type);
                flow.owners.add(fqn);
                if (fqn.equals(flow.client)) {
                    need(t.getKind()==Tree.Kind.CLASS && type.getModifiers().contains(Modifier.PUBLIC)
                            && !type.getModifiers().contains(Modifier.ABSTRACT)
                            && task.getTypes().isSubtype(type.asType(),task.getElements().getTypeElement(ENTRY).asType()),
                            "client entrypoint does not implement initializer");
                }
            }
            return super.visitClass(t,unused);
        }
        @Override public Void visitVariable(VariableTree t, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof VariableElement v && v.getKind()==ElementKind.FIELD
                    && v.asType().toString().equals(ID) && v.getModifiers().equals(Set.of(
                            Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                    && t.getInitializer() instanceof NewClassTree n
                    && signature(n,ID+"#<init>(java.lang.String,java.lang.String)")
                    && n.getClassBody()==null && n.getArguments().size()==2) {
                String space=literal(n.getArguments().getFirst()),value=literal(n.getArguments().getLast());
                if (space!=null && value!=null && space.matches("[a-z0-9_.-]+") && value.matches("[a-z0-9_./-]+")) {
                    String channel=space+":"+value;
                    flow.ids.put(v,new FileRole(this,t,channel));
                    flow.idByChannel.merge(channel,name(v.getEnclosingElement())+"."+v.getSimpleName(),
                            (left,right) -> "duplicate");
                }
            }
            return super.visitVariable(t,unused);
        }
        @Override public Void visitMemberReference(MemberReferenceTree t, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement e) flow.references.add(e);
            return super.visitMemberReference(t,unused);
        }
        @Override public Void visitNewClass(NewClassTree n, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ctor
                    && name(ctor.getEnclosingElement()).equals(OLD)) flow.packetAllocations.add(n);
            return super.visitNewClass(n,unused);
        }

        @Override public Void visitMethod(MethodTree t, Void unused) {
            ExecutableElement method=(ExecutableElement)trees.getElement(getCurrentPath());
            if (t.getBody()!=null && !t.getBody().getStatements().isEmpty()) {
                var body=t.getBody().getStatements();
                if (key(method).equals(flow.client+"#onInitializeClient()")
                        && method.getModifiers().equals(Set.of(Modifier.PUBLIC))
                        && method.getReturnType().getKind()==TypeKind.VOID
                        && body.getFirst() instanceof ExpressionStatementTree stmt
                        && stmt.getExpression() instanceof MethodInvocationTree call
                        && call.getMethodSelect() instanceof MemberSelectTree entry
                        && resolved(entry.getExpression()) instanceof TypeElement) {
                    flow.firstCalls.add(executable(call));
                }
                boolean exact=true;
                for (var item:body) {
                    if (!(item instanceof ExpressionStatementTree stmt)
                            || !(stmt.getExpression() instanceof MethodInvocationTree call)
                            || !key(executable(call)).startsWith(CLIENT+RECV+"(")) {
                        exact=false;
                        break;
                    }
                }
                if (exact) flow.straightLine.add(method);
            }
            if (method.getReturnType().toString().equals(OLD)) {
                need(args(method).equals("("+ID+",float)") && method.getModifiers().equals(Set.of(
                        Modifier.PRIVATE,Modifier.STATIC)) && t.getBody()!=null
                        && t.getBody().getStatements().size()==3 && t.getTypeParameters().isEmpty()
                        && t.getThrows().isEmpty() && t.getReceiverParameter()==null,"factory contract");
                List<? extends StatementTree> code=t.getBody().getStatements();
                var names=method.getParameters();
                if (!(code.get(0) instanceof VariableTree local)
                        || !(local.getInitializer() instanceof NewClassTree buf)
                        || !signature(buf,BUFFER+"#<init>(io.netty.buffer.ByteBuf)")
                        || buf.getClassBody()!=null || !(buf.getArguments().getFirst() instanceof MethodInvocationTree alloc)
                        || !signature(alloc,"io.netty.buffer.Unpooled#buffer()")
                        || !(alloc.getMethodSelect() instanceof MemberSelectTree select)
                        || !name(resolved(select.getExpression())).equals("io.netty.buffer.Unpooled")
                        || !(code.get(1) instanceof ExpressionStatementTree step)
                        || !(step.getExpression() instanceof MethodInvocationTree write)
                        || !signature(write,BUFFER+"#writeFloat(float)")
                        || !(write.getMethodSelect() instanceof MemberSelectTree field)
                        || !ref(field.getExpression(),variable(local)) || !ref(write.getArguments().getFirst(),names.getLast())
                        || !(code.get(2) instanceof ReturnTree ret)
                        || !(ret.getExpression() instanceof NewClassTree packet) || packet.getClassBody()!=null
                        || !signature(packet,OLD+"#<init>("+ID+","+BUFFER+")")
                        || !ref(packet.getArguments().getFirst(),names.getFirst())
                        || !ref(packet.getArguments().getLast(),variable(local))) {
                    throw new Unsupported("not a one-float packet factory");
                }
                flow.factories.add(new Factory(this,t,method));
            }
            return super.visitMethod(t,unused);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t, Void unused) {
            var invoked=(ExecutableElement)trees.getElement(getCurrentPath());
            if (invoked==null) return super.visitMethodInvocation(t,unused);
            flow.calls.merge(invoked,1,Integer::sum);
            var in=enclosing();

            String k=key(invoked);
            if (k.equals(SERVER+"#sendPacket("+PACKET+"Packet)") && t.getArguments().size()==1
                    && t.getArguments().getFirst() instanceof MethodInvocationTree call
                    && executable(call).getReturnType().toString().equals(OLD)) {
                need(t.getMethodSelect() instanceof MemberSelectTree sm
                        && sm.getExpression() instanceof MemberSelectTree network
                        && network.getIdentifier().contentEquals("networkHandler")
                        && network.getExpression() instanceof IdentifierTree
                        && name(variable(network).getEnclosingElement()).equals(PLAYER)
                        && variable(network.getExpression()).asType().toString().equals(PLAYER)
                        && call.getMethodSelect() instanceof IdentifierTree && call.getArguments().size()==2
                        && call.getArguments().getFirst() instanceof IdentifierTree
                        && call.getArguments().getLast() instanceof IdentifierTree
                        && variable(call.getArguments().getLast()).asType().getKind()==TypeKind.FLOAT
                        && getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree,
                        "non-default sender or effectful argument");
                flow.senders.add(new Send(this,call,variable(call.getArguments().getFirst()),executable(call)));
            }
            if (k.startsWith(CLIENT+RECV+"(")) {
                need(k.equals(CLIENT+RECV+"("+ID+","+CLIENT+".PlayChannelHandler)")
                        && in!=null && in.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                        && in.getParameters().isEmpty() && in.getReturnType().getKind()==TypeKind.VOID
                        && t.getMethodSelect() instanceof MemberSelectTree s
                        && name(resolved(s.getExpression())).equals(CLIENT)
                        && getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree,
                        "unsupported global receiver");
                receiver(t,in);
            }
            return super.visitMethodInvocation(t,unused);
        }

        void receiver(MethodInvocationTree call, ExecutableElement in) {
            var arguments=call.getArguments();
            if (!(arguments.getFirst() instanceof MemberSelectTree id)
                    || !name(resolved(id.getExpression())).equals(name(variable(id).getEnclosingElement()))
                    || !(arguments.getLast() instanceof LambdaExpressionTree recv) || recv.getParameters().size()!=4
                    || !(recv.getBody() instanceof BlockTree outer) || outer.getStatements().size()!=2
                    || !(outer.getStatements().getFirst() instanceof VariableTree f)
                    || variable(f).asType().getKind()!=TypeKind.FLOAT
                    || !(f.getInitializer() instanceof MethodInvocationTree read) || !signature(read,BUFFER+"#readFloat()")
                    || !(read.getMethodSelect() instanceof MemberSelectTree get)
                    || !ref(get.getExpression(),variable(recv.getParameters().get(2)))
                    || !(outer.getStatements().getLast() instanceof ExpressionStatementTree stmt)
                    || !(stmt.getExpression() instanceof MethodInvocationTree schedule) || !signature(schedule,EXECUTE)
                    || !(schedule.getMethodSelect() instanceof MemberSelectTree exec)
                    || !ref(exec.getExpression(),variable(recv.getParameters().getFirst()))
                    || !(schedule.getArguments().getFirst() instanceof LambdaExpressionTree action)
                    || !(action.getBody() instanceof BlockTree body) || body.getStatements().size()!=1
                    || !(body.getStatements().getFirst() instanceof ExpressionStatementTree effect)
                    || !(effect.getExpression() instanceof MethodInvocationTree mutate)
                    || mutate.getArguments().size()!=1 || !ref(mutate.getArguments().getFirst(),variable(f))
                    || mutate.getTypeArguments().size()!=0 || !(mutate.getMethodSelect() instanceof MemberSelectTree setter)
                    || !(setter.getExpression() instanceof MethodInvocationTree access) || !access.getArguments().isEmpty()
                    || !(access.getMethodSelect() instanceof MemberSelectTree getter)
                    || !(getter.getExpression() instanceof MemberSelectTree field)
                    || !field.getIdentifier().contentEquals("player") || !name(variable(field).getEnclosingElement()).equals(ASN)
                    || !ref(field.getExpression(),variable(recv.getParameters().getFirst()))
                    || !args(executable(mutate)).equals("(float)") || executable(mutate).getReturnType().getKind()!=TypeKind.VOID
                    || executable(mutate).getModifiers().contains(Modifier.STATIC)
                    || executable(access).getModifiers().contains(Modifier.STATIC)
                    || !name(executable(access).getEnclosingElement()).startsWith("net.minecraft.")
                    || !name(executable(mutate).getEnclosingElement()).startsWith("net.minecraft.")) {
                throw new Unsupported("not a single scheduled float receiver");
            }
            flow.listeners.add(new Listener(this,call,variable(id),in,
                    recv.getParameters().getFirst().getName().toString(),f.getName().toString(),raw(effect),
                    key(executable(access)),key(executable(mutate))));
        }
    }

    static final class Target extends YarnPass.Visit {
        final Map<String,Integer> methods;
        final Set<String> declarations;

        Target(JavacTask task,CompilationUnitTree unit,String path,Map<String,Integer> methods,Set<String> declarations)
                throws IOException {
            super(task,unit,path);
            this.methods=methods;
            this.declarations=declarations;
        }
        @Override public Void visitClass(ClassTree t,Void v) {
            String owner=name(trees.getElement(getCurrentPath()));
            if (!owner.isEmpty()) declarations.add(owner);
            return super.visitClass(t,v);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                methods.merge(key(m),1,Integer::sum);
                for (var p=getCurrentPath().getParentPath();p!=null;p=p.getParentPath()) {
                    if (p.getLeaf() instanceof LambdaExpressionTree
                            && p.getParentPath().getLeaf() instanceof MethodInvocationTree
                            && trees.getElement(p.getParentPath()) instanceof ExecutableElement owner
                            && key(owner).startsWith(CLIENT+RECV+"(")) {
                        methods.merge("receiver:"+key(m),1,Integer::sum);
                        break;
                    }
                }
            }
            return super.visitMethodInvocation(t,v);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof VariableElement var
                    && var.getKind()==ElementKind.FIELD && var.getModifiers().contains(Modifier.STATIC)) {
                methods.merge("field:"+name(var.getEnclosingElement())+"."+var.getSimpleName(),1,Integer::sum);
            }
            return super.visitMemberSelect(t,v);
        }
        @Override public Void visitNewClass(NewClassTree t,Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m)
                methods.merge(key(m),1,Integer::sum);
            return super.visitNewClass(t,v);
        }
    }

    static void verifyClass(JarFile z, String name, String expected) throws IOException {
        var file=z.getJarEntry(name.replace('.','/')+".class");
        need(file!=null && file.getSize()<4_000_000,"missing reviewed network owner: "+name);
        try (var stream=z.getInputStream(file)) {
            need(YarnContract.sha(stream.readAllBytes()).equals(expected),"unreviewed network owner: "+name);
        }
    }

    static void sdk(Path old,Path fresh) throws IOException {
        String impl="net.fabricmc.fabric.impl.networking.";
        String mixin="net.fabricmc.fabric.mixin.networking.";
        String client=impl+"client.ClientPlayNetworkAddon";
        try (var a=new JarFile(old.toFile(),false);var b=new JarFile(fresh.toFile(),false)) {
            // Hash the declaration bodies, not a whole project or mod. Source packet
            // writes/reads the field and has a 1 MiB bound. Target codec provider
            // uses the same identifier; the target client addon is responsible for
            // exactly the one client.execute before the typed callback.
            verifyClass(a,"net.fabricmc.fabric.impl.networking.AbstractChanneledNetworkAddon",
                    "24b8b4cd5f46db4f090e1d0e37ce39b7e2f1c0fa055fb72a7413ada08bf1cc47");
            verifyClass(a,"net.fabricmc.fabric.mixin.networking.client.ClientPlayNetworkHandlerMixin",
                    "5b0d7b692d39b381f3bc1e872a1c952af18d4fc4c4975786567bb36d90ba690d");
            verifyClass(a,"net.minecraft.util.thread.ThreadExecutor",
                    "14aec48ca7982875eb1ddcb6bd120bb79a35ba339e20098f93f7b489656b37f7");
            verifyClass(a,"net.minecraft.server.network.ServerPlayNetworkHandler",
                    "b925f26a30b090001aa4f71f408bb5f186b6a18fa10cee09a2ddf2f9609be1a0");
            verifyClass(a,"net.minecraft.entity.player.HungerManager",
                    "62f2abe8a018af71ceda5b2cc27165a96fef18fb0788a040acc16440c4760a90");
            verifyClass(a,"net.minecraft.entity.player.PlayerEntity",
                    "3cf985949be82c5a3a252ac111356693ffc84682dd8ba4c967efd1df55620a9e");
            verifyClass(a,"net.minecraft.client.MinecraftClient",
                    "b169dfa22b13534a27b0f5bbc19a966ccbdb59c89cf84f7e02cbbb6e6547e71f");
            verifyClass(b,"net.fabricmc.fabric.impl.networking.AbstractChanneledNetworkAddon",
                    "375b154773124826136d3a750ac2ac2b5c176057c4b8d48d259b2fba8eb1edfa");
            verifyClass(b,"net.fabricmc.fabric.mixin.networking.client.ClientPlayNetworkHandlerMixin",
                    "fea055f8a2a523de23c5885c4bcdfea7386fa92d050ccb9a7649d52ca30d9ff3");
            verifyClass(b,"net.fabricmc.fabric.mixin.networking.client.ClientCommonNetworkHandlerMixin",
                    "837b74ec6c2c19eac786453a3922017ebbd73d6e2e0c59652396d8967943c709");
            verifyClass(b,"net.fabricmc.fabric.impl.networking.client.ClientCommonNetworkAddon",
                    "12dbb9d6d53d04bb251e8139e4803b1a9933ad6b36d45d1ec9d1721ad1a3821d");
            verifyClass(b,"net.minecraft.network.packet.CustomPayload$Id",
                    "8ce8df6cf517749ec987470184a4defdd31be36975a4ce4aa43142fff297145c");
            verifyClass(b,"net.minecraft.util.thread.ThreadExecutor",
                    "8ed450a5ea53b57dc2eb01762121293ba8bbe38b373baf70cc16f343aced42b3");
            verifyClass(b,"net.minecraft.server.network.ServerPlayNetworkHandler",
                    "a788f87f522e3252d2514cfe8034896dc9c8d4a2a71356ae8527630a54e97e9f");
            verifyClass(b,"net.minecraft.server.network.ServerCommonNetworkHandler",
                    "7401144f4bd6365b3a86a1c4c564f3793ee1387b4af7cdbb131e4c81d00b0828");
            verifyClass(b,"net.minecraft.entity.player.HungerManager",
                    "70b66b7b11e4bbe5581d433dd64a44a51490a893311c916e5721cc96e9af792c");
            verifyClass(b,"net.minecraft.entity.player.PlayerEntity",
                    "fd05962c21c552b17ceb8eeef354c8a60db9636ad5023b85e3ae3ab91d10ffd9");
            verifyClass(b,"net.minecraft.client.MinecraftClient",
                    "0f949c4de827224311c918d83a912e21a7ad079663ba5bee8c77dba13522afdc");
            verifyClass(a,OLD,"237673c295ef102af7f88cf7299bbefbcd222fbc504237ea4ad7bafd530def59");
            verifyClass(a,CLIENT,"004902857798ddd6ee80f734ca3477fa68fa58cc0e485fe0301e244e74897f3a");
            verifyClass(a,BUFFER,"3dc18d42fdaea7fe83d4821d42a52e92becb75c72ca85fc7c3f76cd721095d95");
            verifyClass(a,client,"1d377fd2f5f3e485dce76196ceccfff0addc010d74bdf4c8cf1514ce1ff2a1a3");
            verifyClass(b,NEXT,"514f9536037ad0dcb5a77b9ea7b1446c5a1304bc6622310c62a28696ef56aea5");
            verifyClass(b,CLIENT,"1d6c36e2ae9dce71b9df57a86939d3880be4de98273e6cc1288b51a201a03289");
            verifyClass(b,BUFFER,"db7673079bb15b297a15ab9bd6a31be448216da24e453e13ad1ebb1bf1aa6bff");
            verifyClass(b,client,"67b2ff86401e0d894d63d56f9315e5789ab75a0524f1a5c10b218a0a74abecfa");
            verifyClass(b,client+"$ContextImpl","9382db3189dad5885dc3341b3b5a8335234c78bc6257be26135bc57ca631b852");
            verifyClass(b,TYPE+"$1","eb7275907cde283300b1087790a3abba66022b053a8680f01b3a905b69399195");
            verifyClass(b,TYPE,"45f37ea60dc38321e437396f94f8e55255357a536c95948650b3a6c097c7c24a");
            verifyClass(b,CODEC,"fc4f1953b945d484c4b096090f74445d11d3162457f9af7c8e556fbf9dff0d35");
            verifyClass(b,"net.minecraft.class_9139$6","6580c5aa3fdbb2912dc5be086437d7745d5e3f6c10fe361a33c1a899172e417c");
            verifyClass(b,FABRIC,"7c6ab96d6ce4c0936ced7860239e90e096f9a3ab6ed028f236254a86c46216cb");
            verifyClass(b,impl+"PayloadTypeRegistryImpl","435765bf540563aca3ac8d05ac71104ab15c4985f0c2712a7a9998f27e7cb6f3");
            verifyClass(b,mixin+"CustomPayloadPacketCodecMixin","0c797e1256d1ddd346dd13fa4c79afd86685f1fcf74a132c2a9d96fb53d370c5");
            verifyClass(b,mixin+"CustomPayloadS2CPacketMixin","92107644d4c49017793064abf940e01a5f3814f0385fc4dd890722b48d84350c");
            verifyClass(b,"net.minecraft.client.network.ClientCommonNetworkHandler",
                    "728f0abd4ea97f54b43a39e4800cd409dbcd9ce2ce36f98d19657424a0c1c8fb");
        }
    }

    static void requireCount(Map<String,Integer> tally,String method,int n) {
        need(tally.getOrDefault(method,0)==n,"target count "+method+" expected "+n+" got "+tally.getOrDefault(method,0));
    }

    static void check(Flow flow,Map<String,Integer> tally,Set<String> declarations) {
        int n=flow.family.size();
        need(declarations.contains(flow.initializer()),"missing common entrypoint");
        for (Channel ch:flow.family.values()) {
            String owner=flow.initializer()+"."+ch.type();
            need(declarations.contains(owner),"missing owner "+owner);
            int count=(int)flow.senders.stream().filter(s -> flow.family.get(s.id())==ch).count();
            requireCount(tally,owner+"#<init>(float)",count+1);
            requireCount(tally,owner+"#value()",1);
            requireCount(tally,"field:"+owner+".Channel.ID",3);
            requireCount(tally,"field:"+ch.owner()+"."+ch.field(),1);
        }
        requireCount(tally,FABRIC+"#playS2C()",n);
        requireCount(tally,FABRIC+"#register("+TYPE+".Id,"+CODEC+")",n);
        requireCount(tally,CLIENT+RECV+"("+TYPE+".Id,"+CLIENT+".PlayPayloadHandler)",n);
        requireCount(tally,CLIENT+".Context#client()",n);
        requireCount(tally,BUFFER+"#readFloat()",n);
        requireCount(tally,BUFFER+"#writeFloat(float)",n);
        requireCount(tally,NEXT+"#<init>("+TYPE+")",1);
        requireCount(tally,COMMON+"#sendPacket("+PACKET+"Packet)",flow.senders.size());
        requireCount(tally,TYPE+"#codecOf(net.minecraft.network.codec.ValueFirstEncoder,"
                +"net.minecraft.network.codec.PacketDecoder)",n);
        // Each captured getter/setter pair must resolve to the same owners
        // and descriptors in the client, not merely a method with the same name.
        var effects=new HashMap<String,Integer>();
        for (var l : flow.listeners) {
            effects.merge(l.getter(),1,Integer::sum);
            effects.merge(l.setter(),1,Integer::sum);
        }
        effects.forEach((method,count) -> requireCount(tally,"receiver:"+method,count));
    }

    static void run(Flow flow,Path base,List<String> paths,String cp,Path previous,Path next) throws IOException {
        boolean old=next!=null;
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        try (var fm=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var inputs=paths.stream().map(base::resolve).toList();
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("--release",old?"17":"21","-proc:none",
                    "-implicit:none","-Xmaxerrs","512","-sourcepath","empty","-processorpath","empty","-classpath",cp),
                    null,fm.getJavaFileObjectsFromPaths(inputs));
            List<CompilationUnitTree> units=new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            var errors=diag.getDiagnostics().stream().filter(d -> d.getKind()==Diagnostic.Kind.ERROR).toList();
            need(units.size()==paths.size() && errors.size()<512,"incomplete analysis");
            Set<String> edited=flow.sites.stream().map(Site::path).collect(Collectors.toSet());
            if (!old) edited.add(flow.mainPath());
            for (var d:errors) {
                String path=d.getSource()==null ? "" : YarnPass.name(base,d.getSource());
                need(!old && paths.contains(path) && !edited.contains(path),"error in packet graph: "
                        +path+":"+d.getLineNumber()+" "+d.getMessage(Locale.ROOT));
                flow.errors.add(new YarnPass.Problem(path,d.getLineNumber(),d.getCode()));
            }
            var counts=new HashMap<String,Integer>();
            var declared=new HashSet<String>();
            for (var unit:units) {
                String path=YarnPass.name(base,unit.getSourceFile());
                need(paths.contains(path),"unknown compilation unit");
                if (old) new Scan(task,unit,path,flow).scan(unit,null);
                else if (edited.contains(path)) new Target(task,unit,path,counts,declared).scan(unit,null);
            }
            if (old) {
                flow.connect();
                for (Scan scan:flow.scans) {
                    Path target=next.resolve(scan.path);
                    Files.createDirectories(target.getParent());
                    String prior=Files.readString(previous.resolve(scan.path));
                    Files.writeString(target,scan.apply(prior),StandardOpenOption.CREATE_NEW);
                }
                Files.writeString(next.resolve(flow.mainPath()),flow.source(),StandardOpenOption.CREATE_NEW);
            } else check(flow,counts,declared);
        }
    }

    public static void main(String[] argv) throws IOException {
        need(argv.length==9,"source, previous, output, files, old/new APIs, old/new classpaths, initializer");
        Path base=Path.of(argv[0]).toRealPath();
        Path previous=Path.of(argv[1]).toRealPath();
        Path out=Path.of(argv[2]).toAbsolutePath().normalize();
        need(!out.startsWith(base) && !out.startsWith(previous) && !Files.exists(out,LinkOption.NOFOLLOW_LINKS),
                "output must be independent");
        List<String> paths=Files.readAllLines(Path.of(argv[3]));
        need(!paths.isEmpty() && paths.size()<=2048 && new HashSet<>(paths).size()==paths.size(),"file list");
        for (String name:paths) {
            need(name.matches("[a-zA-Z0-9_$-]+(?:/[a-zA-Z0-9_$-]+)*/[a-zA-Z_$][a-zA-Z0-9_$]*\\.java")
                    && base.resolve(name).toRealPath().equals(base.resolve(name))
                    && previous.resolve(name).toRealPath().equals(previous.resolve(name)), "unowned source");
        }
        sdk(Path.of(argv[4]),Path.of(argv[5]));
        Flow flow=new Flow(argv[8]);
        Files.createDirectory(out);
        try {
            run(flow,base,paths,argv[6],previous,out);
        } catch (Unsupported e) {
            System.out.println(new Gson().toJson(Map.of("held",e.getMessage())));
            return;
        }
        paths.add(flow.mainPath());
        run(flow,out,paths,argv[7],null,null);
        System.out.println(new Gson().toJson(new Report(new ArrayList<>(flow.family.values()),flow.sites,
                flow.initializer(),flow.mainPath(),flow.callbacks(),flow.errors)));
    }
}
