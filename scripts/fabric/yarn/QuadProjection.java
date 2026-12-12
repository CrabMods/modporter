import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import java.io.IOException;
import java.util.*;
import java.util.jar.JarFile;

/** Attribute complete local QUADS transactions. Never replace an isolated next(), begin() or draw(). */
final class QuadProjection {
    static final String R="net.minecraft.client.render.";
    static final String BUILDER=R+"BufferBuilder", TESS=R+"Tessellator", CONSUMER=R+"VertexConsumer";
    static final String STACK="net.minecraft.client.util.math.MatrixStack";
    static final String DRAW_CONTEXT=ListProjection.GUI+"DrawContext";
    static final String HOOK="renderList("+DRAW_CONTEXT+",int,int,float)";
    static final String FORMAT=R+"VertexFormat", FORMATS=R+"VertexFormats";
    static final String BEGIN="#begin("+FORMAT+".DrawMode,"+FORMAT+")";
    static final String END=BUILDER+"#end()";
    static final String DRAW=R+"BufferRenderer#drawWithGlobalProgram("+R+"BuiltBuffer)";
    static final String NEXT=CONSUMER+"#next()";
    static final String COLOR=CONSUMER+"#color(int,int,int,int)";
    static final String UV=CONSUMER+"#texture(float,float)";
    static final String MATRIX=CONSUMER+"#vertex(org.joml.Matrix4f,float,float,float)";
    static final String XYZ=R+"BufferVertexConsumer#vertex(double,double,double)";
    static final String FLOATS=BUILDER+"#vertex(float,float,float)";
    static final Set<String> LAYOUT=Set.of("POSITION","POSITION_COLOR","POSITION_TEXTURE_COLOR");

    static void verify(JarFile jar,boolean next) throws IOException {
        ListProjection.pin(jar,"gui/DrawContext",next
                ? "56d96af5f4a9e00799169ff0826799727440f367b692b8a824d8a46238d9dfcc"
                : "b91560e6f63b97902d3227bf4d09b83409800e2f2cc0ff87dd712af3cb2eb8e6");
        ListProjection.pin(jar,"util/math/MatrixStack",next
                ? "769984f7e75294597cf6d7cb10df8f2e1367130dbbd3ae927e59b14857c923ea"
                : "45fb9564a77113a7cec24ce6fc1c4fc3af42f46dedd5f3c968fb648abdc359ed");
        ListProjection.pin(jar,"util/math/MatrixStack$Entry",next
                ? "9700cff616e1184484998220aefde51a2443f75178c05c2072543c388809dcc7"
                : "72f31ce472ecb68455c1b1a0bc512c1032730304ebac51256a9b0646bb34c69d");
        ListProjection.pin(jar,"render/VertexFormat$DrawMode",next
                ? "3eb3563cf89711bd47b0706aeabfd7a9fd409ce979df7946e2ce9f1846154bcb"
                : "15d7ebe139758979e06b6fdd9dc2f29fc9b2e8eb172f2b3b3e1e156514ccd0a1");
        ListProjection.pin(jar,"render/Tessellator",next
                ? "ba3ab4608dd1bc19cd5dedce673fe471fa34689f4946b66907473b961039db07"
                : "abb03a07632abd6db409242600a2949ba6adab917829e3304a1d7288bc59d315");
        ListProjection.pin(jar,"render/BufferBuilder",next
                ? "f3572438abdbbb7c1fe86879006d87e0436fe18a2762d36aa153a1d6e75a50aa"
                : "c2bd4c104022a2f8a0533d384c9f50637428a9d2f5451661decc98628c3e6d11");
        ListProjection.pin(jar,"render/VertexConsumer",next
                ? "ff07895de1136b66fdc6f6e4abec8a6848e537d3f24c2ba5212da733f3477778"
                : "37c83e7e5e62975272646e8fddd32b75dc36534e1f6a5e960397e04960def080");
        ListProjection.pin(jar,"render/BufferRenderer",next
                ? "7dd3f777d724a77473789e5f5670e6c1294967683385d6744e19ee967ef58e29"
                : "5b310e34fc07cff6ac9eccb0095784585e9ebbaf92b7af4ec42825f5049e1f8a");
        ListProjection.pin(jar,"render/VertexFormat",next
                ? "d73311f16ea31a26997574c511ec9256873823dc3722ecfda18a14a92e84c918"
                : "9c8cab365441839ce62f6e90146cbe9480e830af3b708b4a69b5ce141c5530a7");
        ListProjection.pin(jar,"render/VertexFormats",next
                ? "33ee3125d5c80c9e45628dbc5fa2f9287db92d2a4f27d4bd61babbf92db3a709"
                : "c077ae57510c3ec728432dff3092e494b6995f4913f26edf0132f8806164b2d6");
        ListProjection.pin(jar,"render/VertexFormatElement",next
                ? "77e979665a03d38c5bcaea3f98e009e43ba34f3243769ce43b960643897a1ef7"
                : "d7a905f5717817c6b33c7286f5c97c49b72e634bd60265ae514252aa0696eb7f");
        if (next) {
            ListProjection.pin(jar,"render/BuiltBuffer",
                    "f13ae3b73c21558970350990d767f9d241adb4d632b0b4819882a7a3430762d2");
            ListProjection.pin(jar,"util/BufferAllocator",
                    "f453fc2930da486f37f1dae6fd031b77cae2b6adaac985cd9d95ad1371b8e931");
        } else {
            ListProjection.pin(jar,"render/BufferVertexConsumer",
                    "bbaa1209a36addd852e94500d423bfc21a675ea89c5656463a275b65c7833e4a");
            ListProjection.pin(jar,"render/BufferBuilder$BuiltBuffer",
                    "8f471e9d17dfa619cb1942d340119b555c37abd0824591d924d8b23b3d92436a");
            ListProjection.pin(jar,"render/FixedColorVertexConsumer",
                    "e241f75b1a04c9f438fb7611462f7877305614af72a3ba79405e759f4ad67d1f");
        }
    }

    static void require(boolean ok,String message) { YarnContract.require(ok,"quadrilateral: "+message); }
    final ListProjection.Source pass;
    final MethodTree method;
    final Set<VariableElement> matrices=new HashSet<>();
    final Set<Tree> reads=Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Tree> uses=Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Tree> fetches=Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Tree> selectors=Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Tree> transactions=Collections.newSetFromMap(new IdentityHashMap<>());
    final List<ListProjection.Change> edits=new ArrayList<>();
    final List<BlockTree> blocks=new ArrayList<>();
    VariableTree local, context;
    VariableElement buffer,tess;
    final ExecutableElement owner;
    Tree handoff;
    String buf,tx;

    QuadProjection(ListProjection.Source pass,MethodTree method) {
        this.pass=pass;
        this.method=method;
        owner=(ExecutableElement)pass.resolved(method);
    }

    String key(MethodInvocationTree call) {
        return pass.resolved(call) instanceof ExecutableElement m ? pass.key(m) : "";
    }
    String type(ExpressionTree expr) {
        var path=TreePath.getPath(pass.unit,expr);
        var mirror=pass.trees.getTypeMirror(path);
        return mirror==null ? "" : pass.task.getTypes().erasure(mirror).toString();
    }
    boolean ordinary(Tree node) {
        return !pass.raw(node).contains("//") && !pass.raw(node).contains("/*");
    }
    ExpressionTree receiver(MethodInvocationTree call) {
        require(call.getMethodSelect() instanceof MemberSelectTree && call.getTypeArguments().isEmpty(),
                "qualified method required");
        return ((MemberSelectTree)call.getMethodSelect()).getExpression();
    }
    boolean exact(ExpressionTree expr,Element variable) {
        return expr instanceof IdentifierTree && variable!=null && variable.equals(pass.resolved(expr))
                && variable.getSimpleName().contentEquals(pass.raw(expr));
    }
    void use(ExpressionTree expr,VariableElement variable) {
        require(exact(expr,variable),"batch owner or alias changed");
        uses.add(expr);
    }
    boolean symbol(ExpressionTree expr,String ownerName,String value) {
        return expr instanceof MemberSelectTree field && pass.resolved(field.getExpression()) instanceof TypeElement
                && pass.resolved(expr) instanceof VariableElement f
                && pass.name(f.getEnclosingElement()).equals(ownerName)
                && f.getSimpleName().contentEquals(value)
                && f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL));
    }
    boolean simpleNumber(ExpressionTree expression) {
        if (expression instanceof ParenthesizedTree p) return simpleNumber(p.getExpression());
        if (expression instanceof TypeCastTree c)
            return c.getType() instanceof PrimitiveTypeTree p && p.getPrimitiveTypeKind()==TypeKind.INT
                    && simpleNumber(c.getExpression());
        if (expression instanceof BinaryTree b)
            return Set.of(Tree.Kind.PLUS,Tree.Kind.MINUS,Tree.Kind.DIVIDE).contains(b.getKind())
                    && (b.getKind()!=Tree.Kind.DIVIDE || b.getRightOperand() instanceof LiteralTree lit
                        && lit.getValue() instanceof Float f && f!=0f)
                    && simpleNumber(b.getLeftOperand()) && simpleNumber(b.getRightOperand());
        if (expression instanceof LiteralTree literal)
            return literal.getValue() instanceof Integer || literal.getValue() instanceof Float
                    || literal.getValue() instanceof Double d && d==0;
        if (expression instanceof MethodInvocationTree m) {
            return key(m).equals(ListProjection.LIST+"#getScrollAmount()") && pass.raw(m).equals("this.getScrollAmount()");
        }
        if (!(pass.resolved(expression) instanceof VariableElement var) || var.asType().getKind()!=TypeKind.INT)
            return false;
        return switch (var.getKind()) {
            case PARAMETER,LOCAL_VARIABLE -> expression instanceof IdentifierTree;
            case FIELD -> pass.name(var.getEnclosingElement()).equals(ListProjection.LIST)
                    && ListProjection.BOUNDS.containsKey(var.getSimpleName().toString())
                    && pass.raw(expression).equals("this."+var.getSimpleName());
            default -> false;
        };
    }

    // A Matrix4f subclass supplied by third parties could override transform
    // and transformPosition differently. Accept only a read-only local value
    // obtained through the native DrawContext chain, not arbitrary helpers.
    void verifyMatrix(VariableElement matrix) {
        if (!matrices.add(matrix)) return;
        var decl=(VariableTree)pass.trees.getTree(matrix);
        require(!method.getParameters().isEmpty() && decl!=null && decl.getInitializer() instanceof MethodInvocationTree take
                && key(take).equals(STACK+".Entry#getPositionMatrix()")
                && receiver(take) instanceof MethodInvocationTree peek && key(peek).equals(STACK+"#peek()")
                && receiver(peek) instanceof MethodInvocationTree stack && key(stack).equals(DRAW_CONTEXT+"#getMatrices()")
                && exact(receiver(stack),(VariableElement)pass.resolved(method.getParameters().getFirst())),
                "non-native matrix source");
        var get=(MethodInvocationTree)decl.getInitializer();
        var peek=(MethodInvocationTree)receiver(get);
        var stack=(MethodInvocationTree)receiver(peek);
        track(get,"matrix",key(get));
        track(peek,"peek",key(peek));
        track(stack,"matrices",key(stack));
        var parameter=pass.resolved(method.getParameters().getFirst());
        new TreeScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree id,Void unused) {
                var element=pass.resolved(id);
                if (matrix.equals(element)) {
                    var parent=TreePath.getPath(pass.unit,id).getParentPath().getLeaf();
                    require(parent instanceof MethodInvocationTree m && key(m).equals(MATRIX)
                            && m.getArguments().getFirst()==id && exact(receiver(m),buffer),"matrix escapes");
                } else if (parameter.equals(element)) {
                    TreePath parent=TreePath.getPath(pass.unit,id).getParentPath();
                    while (parent.getLeaf() instanceof ParenthesizedTree) parent=parent.getParentPath();
                    var tree=parent.getLeaf();
                    require(!(tree instanceof AssignmentTree a && parameter.equals(pass.resolved(a.getVariable()))),
                            "reassigned drawing context");
                }
                return super.visitIdentifier(id,unused);
            }
        }.scan(method,null);
    }

    void track(Tree at,String rule,String expected) {
        int pos=pass.start(at);
        edits.add(new ListProjection.Change(pos,pos,"","quad."+rule,pos,0,expected,"",-1));
    }
    void fragment(int first,int last,String text,String rule,Tree node,String target,int at,String nested,int inner) {
        edits.add(new ListProjection.Change(first,last,text,"quad."+rule,pass.start(node),at,target,nested,inner));
    }

    // The original VertexConsumer shape is exact. Integer GUI coordinates
    // formerly widened to double, then the reviewed SDK wrote float to POSITION.
    // Int->double->float equals int->float. No arbitrary double is narrowed.
    void vertex(MethodInvocationTree next,String layout) {
        require(key(next).equals(NEXT) && ordinary(next),"not an ordinary vertex");
        ExpressionTree last=receiver(next), expr=last;
        String selector;
        if (!layout.equals("POSITION")) {
            require(expr instanceof MethodInvocationTree color && key(color).equals(COLOR)
                    && color.getArguments().stream().allMatch(a -> a instanceof LiteralTree lit
                        && lit.getValue() instanceof Integer value && value>=0 && value<=255), "RGBA expected");
            expr=receiver((MethodInvocationTree)expr);
        }
        if (layout.equals("POSITION_TEXTURE_COLOR")) {
            require(expr instanceof MethodInvocationTree uv && key(uv).equals(UV)
                    && uv.getArguments().stream().allMatch(a->simpleNumber(a) && type(a).equals("float")),
                    "UV expected");
            track((MethodInvocationTree)expr,"uv",UV);
            expr=receiver((MethodInvocationTree)expr);
        }
        require(expr instanceof MethodInvocationTree,"vertex call");
        var call=(MethodInvocationTree)expr;
        var args=call.getArguments();
        use(receiver(call),buffer);
        if (layout.equals("POSITION")) {
            require(key(call).equals(MATRIX) && args.size()==4 && args.getFirst() instanceof IdentifierTree
                    && pass.resolved(args.getFirst()) instanceof VariableElement variable
                    && variable.getKind()==ElementKind.LOCAL_VARIABLE
                    && type(args.getFirst()).equals("org.joml.Matrix4f")
                    && args.subList(1,4).stream().allMatch(a->simpleNumber(a)
                            && Set.of("int","float").contains(type(a))),"matrix vertex");
            verifyMatrix((VariableElement)pass.resolved(args.getFirst()));
            selector=MATRIX;
        } else {
            require(key(call).equals(XYZ) && args.size()==3 && args.subList(0,2).stream().allMatch(a->
                    type(a).equals("int") && simpleNumber(a)) && pass.raw(args.getLast()).equals("0.0D"),
                    "integer XY and zero depth expected");
            selector=FLOATS;
            track(call,"position",selector);
        }
        String suffix=pass.text.substring(pass.end(last),pass.end(next));
        require(suffix.matches("\\s*\\.\\s*next\\s*\\(\\s*\\)"),"decorated next");
        String witness=layout.equals("POSITION")?selector:COLOR;
        // Both the legacy and new calls start at the original receiver. Emit
        // binding observations first, before any edits to coordinates inside it.
        track(next,"finish."+layout,witness);
        int tail=pass.end(last);
        if (!layout.equals("POSITION")) {
            Tree depth=args.getLast();
            int a=pass.start(depth),b=pass.end(depth);
            edits.add(new ListProjection.Change(a,b,"0.0F","quad.depth",pass.start(call),-2,FLOATS,"",-1));
        }
        edits.add(new ListProjection.Change(tail,pass.end(next),"","quad.suffix",pass.start(next),-2,witness,"",-1));
    }

    MethodInvocationTree statement(StatementTree s) {
        return s instanceof ExpressionStatementTree expr && expr.getExpression() instanceof MethodInvocationTree call
                ? call : null;
    }

    void batch(List<? extends StatementTree> statements,int index,MethodInvocationTree start) {
        require(ordinary(start) && start.getArguments().size()==2,"direct begin required");
        ExpressionTree mode=start.getArguments().getFirst(), format=start.getArguments().getLast();
        String layout=LAYOUT.stream().filter(id -> symbol(format,FORMATS,id)).findFirst().orElseThrow(
                ()->new IllegalArgumentException("unreviewed vertex layout"));
        require(symbol(mode,FORMAT+".DrawMode","QUADS"),"quad mode only");
        for (var p=TreePath.getPath(pass.unit,start);p!=null && p.getLeaf()!=method;p=p.getParentPath()) {
            var tree=p.getLeaf();
            require(tree==start || tree instanceof ExpressionStatementTree || tree instanceof BlockTree
                    || tree instanceof IfTree || tree instanceof ForLoopTree || tree instanceof EnhancedForLoopTree,
                    "deferred or nonlocal batch");
        }
        track(mode,"mode",FORMAT+".DrawMode#QUADS");
        track(format,"format",FORMATS+"#"+layout);
        use(receiver(start),buffer);
        String prefix=pass.text.substring(pass.start(start),pass.end(start.getMethodSelect()));
        require(prefix.equals(buf+".begin"),"decorated begin");
        String replacement=buf+" = "+tx+".begin";
        fragment(pass.start(start),pass.end(start.getMethodSelect()),replacement,"begin."+layout,start,
                TESS+BEGIN,replacement.indexOf(" = ")+3,"",-1);
        transactions.add(start);

        int count=0;
        for (int i=index+1;i<statements.size();i++) {
            MethodInvocationTree next=statement(statements.get(i));
            require(next!=null,"statement splits a batch");
            if (key(next).equals(TESS+"#draw()")) {
                require(ordinary(next) && count>0 && count%4==0 && count<=1024, "not a complete set of quads");
                use(receiver(next),tess);
                String draw=R+"BufferRenderer.drawWithGlobalProgram("+buf+".end())";
                fragment(pass.start(next),pass.end(next),draw,"draw."+layout,next,DRAW,0,END,
                        draw.indexOf('(')+1);
                transactions.add(next);
                return;
            }
            vertex(next,layout);
            count++;
        }
        throw new IllegalArgumentException("unterminated quad batch");
    }

    void discover() {
        new TreeScanner<Void,Void>() {
            @Override public Void visitClass(ClassTree t,Void unused) { return null; }
            @Override public Void visitBlock(BlockTree block,Void unused) {
                blocks.add(block);
                return super.visitBlock(block,unused);
            }
            @Override public Void visitVariable(VariableTree v,Void unused) {
                if (pass.resolved(v) instanceof VariableElement variable) {
                    String type=variable.asType().toString();
                    if (type.equals(BUILDER)) {
                        require(buffer==null, "multiple buffer owners");
                        buffer=variable;
                        local=v;
                    }
                    if (type.equals(TESS)) {
                        require(tess==null, "multiple tessellators");
                        tess=variable;
                        context=v;
                    }
                }
                return super.visitVariable(v,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree m,Void unused) {
                var sig=key(m);
                if (Set.of(BUILDER+BEGIN,TESS+"#draw()").contains(sig)) selectors.add(m);
                if (sig.equals(TESS+"#getBuffer()") || sig.equals(TESS+"#getInstance()")) fetches.add(m);
                return super.visitMethodInvocation(m,unused);
            }
        }.scan(method,null);
    }

    void bindings() {
        new TreeScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree id,Void unused) {
                var element=pass.resolved(id);
                if (buffer.equals(element) || tess.equals(element)) reads.add(id);
                return super.visitIdentifier(id,unused);
            }
        }.scan(method,null);
        for (var block:blocks) {
            var body=block.getStatements();
            for (int n=0;n<body.size();n++) {
                var call=statement(body.get(n));
                if (call!=null && key(call).equals(BUILDER+BEGIN)) batch(body,n,call);
                if (call!=null && call.getArguments().size()==2
                        && exact(call.getArguments().getFirst(),buffer) && exact(call.getArguments().getLast(),tess)) {
                    require(handoff==null,"ambiguous escaped buffer");
                    handoff=call;
                }
            }
        }
        require(transactions.equals(selectors),"incomplete transaction ownership");
    }

    void projectHandoff() {
        String selector="render("+DRAW_CONTEXT+",int,int,float)";
        require(pass.onlyOverride(method) && pass.overrides(owner,ListProjection.LIST,selector)
                && (owner.getSimpleName()+pass.args(owner)).equals(selector)
                && owner.getModifiers().equals(Set.of(Modifier.PUBLIC)), "unreviewed render caller");
        var invoke=(MethodInvocationTree)handoff;
        var entry=(ExecutableElement)pass.resolved(invoke);
        require(pass.raw(receiver(invoke)).equals("this") && entry.getModifiers().equals(Set.of(Modifier.PUBLIC))
                && entry.getEnclosingElement().equals(owner.getEnclosingElement())
                && pass.args(entry).equals("("+BUILDER+","+TESS+")") && pass.trees.getTree(entry)!=null
                && entry.getReturnType().getKind()==TypeKind.VOID,"unreviewed callback");
        use(invoke.getArguments().getFirst(),buffer);
        use(invoke.getArguments().getLast(),tess);
        var body=method.getBody().getStatements();
        int index=-1;
        for (int i=0;i<body.size();i++) if (statement(body.get(i))==invoke) index=i;
        require(index>0 && transactions.contains(statement(body.get(index-1)))
                && key(statement(body.get(index-1))).equals(TESS+"#draw()")
                && transactions.stream().allMatch(t->pass.end(t)<pass.start(invoke)),"missing terminal draw");
        var callee=pass.trees.getTree(entry);
        require(callee.getBody()!=null && callee.getBody().getStatements().stream().anyMatch(statement->
                statement instanceof IfTree check && check.getThenStatement() instanceof BlockTree block
                        && block.getStatements().stream().map(this::statement).filter(Objects::nonNull)
                            .anyMatch(call->key(call).equals(BUILDER+BEGIN))),"missing paired begin");
        pass.forward(entry,true);
        track(invoke,"ended-callback",pass.key(entry));
    }

    void projectCallback(String helper) {
        require(owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) && method.getTypeParameters().isEmpty()
                && method.getParameters().size()==2 && method.getParameters().getFirst()==local
                && method.getParameters().getLast()==context && local.getModifiers().getFlags().isEmpty()
                && method.getModifiers().getAnnotations().isEmpty() && fetches.isEmpty(), "builder parameters");
        bindings();
        require(handoff==null && transactions.size()==2 && reads.equals(uses)
                && edits.stream().filter(e->e.rule().equals("quad.finish.POSITION_COLOR")).count()==12,
                "escaped or split scrollbar");
        var statements=method.getBody().getStatements();
        require(statements.size()==4 && statements.get(2) instanceof VariableTree max
                && max.getInitializer() instanceof MethodInvocationTree get
                && key(get).equals(ListProjection.LIST+"#getMaxScroll()")
                && statements.getLast() instanceof IfTree visible && visible.getElseStatement()==null
                && visible.getThenStatement() instanceof BlockTree
                && visible.getCondition() instanceof ParenthesizedTree c
                && c.getExpression() instanceof BinaryTree gt && gt.getKind()==Tree.Kind.GREATER_THAN
                && exact(gt.getLeftOperand(),pass.resolved(max)) && pass.raw(gt.getRightOperand()).equals("0"),
                "missing positive-scroll guard");
        var block=(BlockTree)((IfTree)statements.getLast()).getThenStatement();
        var branch=block.getStatements();
        int start=branch.size()-14;
        require(start>=1 && transactions.contains(statement(branch.get(start)))
                && transactions.contains(statement(branch.getLast())),"batch is not terminal");
        var begin=statement(branch.get(start));
        require(key(begin).equals(BUILDER+BEGIN),"entry is not a batch begin");
        pass.forward(owner,false);
        int index=pass.start(branch.getFirst());
        String name=helper+".PorterGuard";
        String guard=name+".requireEnded("+buf+", "+tx+");"
                +(pass.text.contains("\r\n")?"\r\n":"\n")+pass.indent(index);
        fragment(index,index,guard,"positive-scroll-owner",begin,name+"#requireEnded("+BUILDER+","+TESS+")",0,"",-1);
        track(local.getType(),"parameter",BUILDER);
        track(method,"preserve-callback",pass.key(owner));
        pass.edits.addAll(edits);
    }

    void project(String helper) {
        discover();
        if (selectors.isEmpty()) return;
        require(buffer!=null && tess!=null && method.getBody()!=null
                && method.getReturnType() instanceof PrimitiveTypeTree t && t.getPrimitiveTypeKind()==TypeKind.VOID,
                "local buffer and tessellator required");
        buf=buffer.getSimpleName().toString();
        tx=tess.getSimpleName().toString();
        if (buffer.getKind()==ElementKind.PARAMETER) {
            if (helper==null) {
                pass.review(method,"Externally supplied builder: no equivalent implicit owner or reopen operation.");
                return;
            }
            projectCallback(helper);
            return;
        }
        require(buffer.getKind()==ElementKind.LOCAL_VARIABLE && tess.getKind()==ElementKind.LOCAL_VARIABLE
                && local.getModifiers().getFlags().isEmpty() && local.getModifiers().getAnnotations().isEmpty()
                && method.getBody().getStatements().contains(local) && method.getBody().getStatements().contains(context)
                && context.getInitializer() instanceof MethodInvocationTree single
                && key(single).equals(TESS+"#getInstance()") && pass.resolved(receiver(single)) instanceof TypeElement
                && local.getInitializer() instanceof MethodInvocationTree fetch && key(fetch).equals(TESS+"#getBuffer()")
                && pass.start(local)>pass.end(context) && ordinary(local)
                && pass.raw(local.getType()).equals("BufferBuilder") && pass.raw(local).matches(
                    "BufferBuilder\\s+"+java.util.regex.Pattern.quote(buf)+"\\s*=\\s*"
                    +java.util.regex.Pattern.quote(tx)+"\\s*\\.\\s*getBuffer\\s*\\(\\s*\\)\\s*;"),"nonlocal or uncertain builder creation");
        var fetch=(MethodInvocationTree)local.getInitializer();
        require(fetches.equals(Set.of(context.getInitializer(),fetch)),"unaccounted singleton access");
        use(receiver(fetch),tess);
        bindings();
        if (handoff!=null) {
            if (helper==null) {
                pass.review(handoff,"A builder escapes through a callback; review the entire caller/callee pair.");
                return;
            }
            projectHandoff();
        } else {
            require(pass.onlyOverride(method) && pass.overrides(owner,ListProjection.LIST,HOOK)
                    && (owner.getSimpleName()+pass.args(owner)).equals(HOOK)
                    && owner.getModifiers().equals(Set.of(Modifier.PROTECTED)),"not a native list render callback");
        }
        require(reads.equals(uses),"builder or tessellator escapes");
        track((MethodInvocationTree)context.getInitializer(),"singleton",TESS+"#getInstance()");
        track(method,"entry",pass.key(owner));
        int first=pass.end(local.getType());
        String declaration=pass.text.substring(first,pass.end(local));
        require(declaration.strip().startsWith(buf) && declaration.endsWith(";"),"nonordinary local");
        int nameEnd=first+declaration.indexOf(buf)+buf.length();
        // Witness the declaration's target type separately; neither a guessed
        // getBuffer() replacement nor assignment outside a drawing branch.
        int pos=pass.start(local.getType());
        edits.add(new ListProjection.Change(pos,pos,"","quad.builder",pos,0,BUILDER,"",-1));
        edits.add(new ListProjection.Change(nameEnd,pass.end(local),";","quad.local",pos,-2,BUILDER,"",-1));
        pass.review(method,"Verify active render-thread ownership, native shader state and third-party rendering hooks.");
        pass.edits.addAll(edits);
    }
}
