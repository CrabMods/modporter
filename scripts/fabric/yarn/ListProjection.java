import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;

/** Bounded, attributed edits on a private draft. Not a build or a UI equivalence claim. */
public final class ListProjection {
    private ListProjection() {}

    static final String GUI = "net.minecraft.client.gui.";
    static final String CLIENT = "net.minecraft.client.MinecraftClient";
    static final String LIST = GUI + "widget.EntryListWidget";
    static final String ALWAYS = GUI + "widget.AlwaysSelectedEntryListWidget";
    static final String WIDGET = GUI + "widget.ClickableWidget";
    static final String SCREEN = GUI + "screen.Screen";
    static final String BEFORE = "#<init>(" + CLIENT + ",int,int,int,int,int)";
    static final String AFTER = "#<init>(" + CLIENT + ",int,int,int,int)";
    static final String WHEEL3 = "mouseScrolled(double,double,double)";
    static final String WHEEL4 = "mouseScrolled(double,double,double,double)";
    static final Map<String,String> BOUNDS = Map.of(
            "top", "getY", "bottom", "getBottom", "left", "getX", "right", "getRight");

    static void require(boolean value, String message) { YarnContract.require(value, message); }
    static void pin(JarFile jar, String path, String hash) throws IOException {
        YarnContract.owner(jar,"net.minecraft.client." + path.replace('/','.'),hash);
    }

    // Reviewed game bodies, not descriptor similarity. In particular, vanilla
    // stopped filtering the scrollbar in getEntryAtPosition: do not admit a
    // click path merely because these coordinate edits have verified bindings.
    static void verify(Path file, boolean next) throws IOException {
        YarnContract.verify(file,next);
        try (var jar = new JarFile(file.toFile(),false)) {
            QuadProjection.verify(jar,next);
            pin(jar, "gui/Element", next
                    ? "62582ca27188340f969f2ab836ce442990ab27f15fc72cae60076ee8edc0f558"
                    : "6a8e25566e7238cdf70433e641465c0fa0ff4a67c78c456af348d83545f8c90a");
            pin(jar, "gui/ParentElement", next
                    ? "1c49390ba1e5ad995a4cb95378d75f3b7f9b7e21731baf4ed73bba0250326bd0"
                    : "74b61b0d40d5531f5ebf0a0e6fb94189c83f72d505c841d8b05f30ef9c3f1b46");
            pin(jar, "gui/Selectable", next
                    ? "b19fa250e90881ccaa5b507aca4bada75dd56a7bad210cea2b2aea2a3319dfac"
                    : "f0e8251fc5ef3029b4b7ebe08115bd72f95c90d5c285e6ad9b0a97b2879df000");
            pin(jar, "gui/Drawable", next
                    ? "fbbc6d553b4657770cd7a902cd435776791146a1b6d93b0a6f35adc642b1ae7c"
                    : "5430017da8fac2919837f294b6e7b83aa269207a6bc9c131a9085baf90852ff1");
            pin(jar, "gui/screen/Screen", next
                    ? "8b4a42c7cfdad017701a3cbe99add462363a6dafe63e4370cdbc819a335641fc"
                    : "414e0c280458c6b32bfd8f9f204a1e35474e7c25d46b331018ff7cfbf3f0a993");
            pin(jar, "gui/widget/EntryListWidget", next
                    ? "0cfff0ae7be13ffc9a1902e10f3178b9f73739bd88eeabca370c7bc4c6603351"
                    : "ef62dd87f50ee8aef1cd80316f2794f8929003d87784febb8541dcdbe163672f");
            pin(jar, "gui/widget/EntryListWidget$Entry", next
                    ? "92675279ea719f841ad966d4b6554bdf1c870bf56ab0751be1c9cb060ca173c0"
                    : "3c4c87a69e9c233b431a54f51fc0fba439fa92c11c7dbe539f396fc40064f13f");
            pin(jar, "gui/widget/AlwaysSelectedEntryListWidget", next
                    ? "ed534a2ab2c17f6bb564b4535819736161b3bc803e7f8741779971f3379bcce8"
                    : "b1c368c4d3309893ef123af5d9421c810f7ac60e56279a6d776a78fef3ac49db");
            pin(jar, "Mouse", next
                    ? "493a02177e8ba02f9bb88e4a8c257c5b173b183a25c98ec039e3c2ae3529ce28"
                    : "05c9d439d0d371301104fefe06d40064ff9af4132b8b8ccca69822b28338372c");
            if (next) {
                pin(jar, "gui/widget/ContainerWidget",
                        "0aa8b47df313715afef0fab3addf14febae67ea5be36da826addbc2b016023ce");
                pin(jar, "gui/widget/ClickableWidget",
                        "915848cb59e3a70705b7d997a1f04ed306eda361a58595a056b1d47bd9930d51");
                pin(jar, "gui/widget/Widget",
                        "fb80cc3aeeb71f1a7bbe9dd13b3250eef04d33f3a6695b0e9550d4ab1edde250");
            } else pin(jar, "gui/AbstractParentElement",
                    "598064cb8f0acf941c0012a1e3ca86280cab29c583523d7df176a0b1d2a234f9");
        }
    }

    record Change(int from, int to, String replacement, String rule, int anchor, int relative,
                  String target, String call, int callAt) {}
    record Site(String path, long line, String rule, int before, int after, String target,
                String nestedCall, int nestedOffset) {}
    record Evidence(List<Site> sites, List<YarnPass.Hold> review, List<YarnPass.Problem> targetErrors) {}

    static abstract class Pass extends YarnPass.Visit {
        Pass(JavacTask task, CompilationUnitTree unit, String path) throws IOException {
            super(task,unit,path);
        }
        @Override String key(ExecutableElement m) {
            // Anonymous widget overrides share an empty qualified name; keep
            // the actual binary owner in both halves of each binding witness.
            if (m.getEnclosingElement() instanceof TypeElement t && t.getQualifiedName().isEmpty())
                return task.getElements().getBinaryName(t)+"#"+m.getSimpleName()+args(m);
            return super.key(m);
        }
        String directParent(TypeElement owner) {
            return owner.getSuperclass() instanceof DeclaredType d ? name(d.asElement()) : "";
        }
        boolean overrides(ExecutableElement method, String owner, String signature) {
            TypeElement parent = task.getElements().getTypeElement(owner);
            if (parent == null || !(method.getEnclosingElement() instanceof TypeElement sub)) return false;
            for (Element e : parent.getEnclosedElements()) {
                if (e instanceof ExecutableElement base && base.getKind()==ElementKind.METHOD
                        && (base.getSimpleName()+args(base)).equals(signature)
                        && task.getElements().overrides(method,base,sub)) return true;
            }
            return false;
        }
        boolean subtype(TypeElement sub,String owner) {
            var types = task.getTypes();
            return types.isSubtype(types.erasure(sub.asType()),
                    types.erasure(task.getElements().getTypeElement(owner).asType()));
        }
        TypeElement enclosing() {
            for (var current=getCurrentPath(); current!=null; current=current.getParentPath())
                if (current.getLeaf() instanceof ClassTree && trees.getElement(current) instanceof TypeElement type)
                    return type;
            throw new IllegalArgumentException("missing enclosing type");
        }
        boolean directList(TypeElement type) {
            return Set.of(LIST,ALWAYS).contains(directParent(type));
        }
        boolean onlyOverride(MethodTree method) {
            var annotations = method.getModifiers().getAnnotations();
            return annotations.size()==1 && annotation(annotations.getFirst()).equals("java.lang.Override")
                    && raw(annotations.getFirst()).matches("@(?:java\\.lang\\.)?Override");
        }
    }

    interface Extension {
        String helper();
        void project(Source pass);
    }
    static final class Source extends Pass {
        Extension extension;
        final List<Change> edits = new ArrayList<>();
        final Evidence evidence;
        final Set<ExecutableElement> forwarded=new HashSet<>(),received=new HashSet<>();

        void forward(ExecutableElement entry,boolean caller) {
            require((caller ? forwarded : received).add(entry),"ambiguous cross-method builder");
        }

        Source(JavacTask task, CompilationUnitTree unit, String path, Evidence report) throws IOException {
            super(task,unit,path);
            evidence=report;
        }

        void review(Tree node, String reason) {
            evidence.review().add(new YarnPass.Hold(path,line(start(node)),reason));
        }
        void replace(int first, int stop, String replacement, String rule, Tree anchor, String target) {
            edits.add(new Change(first,stop,replacement,rule,start(anchor),-1,target,"",-1));
        }
        String indent(int pos) {
            String indentation=text.substring(text.lastIndexOf('\n',pos-1)+1,pos);
            require(indentation.isBlank(),"unsupported inline member");
            return indentation;
        }
        void member(int pos, String declaration, String rule, Tree anchor, String target,
                    String call, String spelling) {
            int callAt=declaration.lastIndexOf(spelling);
            require(callAt>=0,"member did not declare a bridge");
            edits.add(new Change(pos,pos,declaration,rule,start(anchor),0,target,call,callAt));
        }
        void legacyBridge(MethodTree node, String method, String rule, String target,
                          String call, String spelling) {
            require(trees.getDocComment(TreePath.getPath(unit,node))==null && onlyOverride(node)
                    && node.getBody()!=null && node.getTypeParameters().isEmpty()
                    && node.getThrows().isEmpty() && node.getReceiverParameter()==null,
                    "unsupported override metadata");
            var ann=node.getModifiers().getAnnotations().getFirst();
            require(start(ann)==start(node),"annotation order");
            String newline=text.contains("\r\n") ? "\r\n" : "\n";
            String replacement=raw(ann)+" "+method+newline+newline+indent(start(node));
            require(text.substring(start(node),end(ann)).equals(raw(ann)), "override extent");
            int callAt=replacement.lastIndexOf(spelling);
            require(callAt>=0,"lost delegated call");
            edits.add(new Change(start(node),end(ann),replacement,rule,start(node),0,target,call,callAt));
        }
        void verifyPlainGetter(MethodTree owner, String field) {
            require(owner.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC))
                    && owner.getModifiers().getAnnotations().isEmpty(), "altered getter semantics");
            var body=owner.getBody();
            require(body!=null && body.getStatements().size()==1
                    && body.getStatements().getFirst() instanceof ReturnTree r
                    && r.getExpression()!=null
                    && Set.of(field,"this."+field).contains(raw(r.getExpression()))
                    && resolved(r.getExpression()) instanceof VariableElement f
                    && name(f.getEnclosingElement()).equals(LIST)
                    && f.getSimpleName().contentEquals(field), "nontrivial widget getter");
        }

        @Override public Void visitClass(ClassTree node, Void unused) {
            var type=(TypeElement)trees.getElement(getCurrentPath());
            if (!subtype(type,LIST)) return super.visitClass(node,unused);
            require(directList(type) && type.getNestingKind()==NestingKind.TOP_LEVEL
                    && node.getModifiers().getAnnotations().isEmpty(), "unreviewed list inheritance");
            String owner=name(type);
            int constructors=0,scrollbars=0;
            MethodTree primary=null;
            for (Tree child : node.getMembers()) {
                if (!(child instanceof MethodTree m)) continue;
                var exec=(ExecutableElement)resolved(m);
                String sig=exec.getSimpleName()+args(exec);
                if (exec.getKind()==ElementKind.CONSTRUCTOR) {
                    constructors++;
                    primary=m;
                    require(m.getBody()!=null && !m.getBody().getStatements().isEmpty()
                            && m.getBody().getStatements().getFirst() instanceof ExpressionStatementTree exp
                            && exp.getExpression() instanceof MethodInvocationTree s
                            && resolved(s) instanceof ExecutableElement invoked
                            && key(invoked).equals(directParent(type)+BEFORE), "unproven super constructor");
                } else if (sig.equals("getWidth()")) verifyPlainGetter(m,"width");
                else if (sig.equals("getScrollbarPositionX()")) {
                    require(overrides(exec,LIST,sig), "not the SDK scrollbar");
                    scrollbars++;
                    legacyBridge(m,"protected int getScrollbarX() { return this.getScrollbarPositionX(); }",
                            "list.scrollbar",owner+"#getScrollbarX()",owner+"#"+sig,
                            "this.getScrollbarPositionX()");
                } else require(!Set.of("getX","getY","getBottom","getRight","setX","setY","getHeight",
                        "setWidth","setHeight","setDimensions","getScrollbarX","getDefaultScrollbarX",
                        "setLeftPos","mouseScrolled","updateSize","position","method_35721")
                        .contains(exec.getSimpleName().toString()), "widget method collision");
            }
            require(constructors==1 && scrollbars==1 && primary!=null,"unsupported geometry owner");
            require(trees.getDocComment(TreePath.getPath(unit,primary))==null,"constructor documentation");
            int pos=start(primary);
            String sep=(text.contains("\r\n") ? "\r\n" : "\n")+indent(pos);
            // Keep existing source calls and old project-facing signatures. setLeftPos
            // assigned left and left+width; the new right is derived from X+width.
            member(pos,"public void setLeftPos(int left) { super.setX(left); }"+sep+sep,
                    "list.left",primary,owner+"#setLeftPos(int)",WIDGET+"#setX(int)","super.setX(left)");
            int first=end(primary);
            String forward="public boolean mouseScrolled(double x, double y, double vertical) { "
                    +"return super.mouseScrolled(x, y, 0.0D, vertical); }";
            String extra=sep+sep+forward;
            edits.add(new Change(first,first,extra,"list.vertical",pos,sep.length()*2,owner+"#"+WHEEL3,
                    LIST+"#"+WHEEL4,extra.indexOf("super.mouseScrolled")));
            review(node,"Validate inherited row hit targets, scrollbar exclusion, button dispatch, focus and rendering.");
            return super.visitClass(node,unused);
        }

        boolean pane(ExpressionTree expression) {
            if (!(resolved(expression) instanceof VariableElement v) || v.getKind()!=ElementKind.FIELD
                    || !v.getModifiers().contains(Modifier.PRIVATE) || v.getModifiers().contains(Modifier.STATIC)
                    || !v.getEnclosingElement().equals(enclosing()) || !(v.asType() instanceof DeclaredType dt)
                    || !(dt.asElement() instanceof TypeElement type) || !directList(type)
                    || trees.getPath(type)==null) return false;
            var id=v.getSimpleName().toString();
            return Set.of(id,"this."+id).contains(raw(expression));
        }

        boolean argsBound(MethodInvocationTree call,ExecutableElement method) {
            var values=call.getArguments();
            if (!call.getTypeArguments().isEmpty() || values.size()>method.getParameters().size()) return false;
            for (int i=0;i<values.size();i++)
                if (!(values.get(i) instanceof IdentifierTree)
                        || !method.getParameters().get(i).equals(resolved(values.get(i)))) return false;
            return true;
        }

        boolean paneDispatch(MethodTree node,ExecutableElement method) {
            if (node.getBody()==null) return false;
            var statements=node.getBody().getStatements();
            if (statements.size()<2 || !(statements.getLast() instanceof ReturnTree end)
                    || !(end.getExpression() instanceof LiteralTree literal)
                    || !Boolean.FALSE.equals(literal.getValue())) return false;
            for (int i=0;i<statements.size()-1;i++) {
                if (!(statements.get(i) instanceof IfTree branch) || branch.getElseStatement()!=null
                        || !(branch.getCondition() instanceof ParenthesizedTree wrap)
                        || !(wrap.getExpression() instanceof MethodInvocationTree test)
                        || !(test.getMethodSelect() instanceof MemberSelectTree hit)
                        || !pane(hit.getExpression()) || !argsBound(test,method)
                        || !(resolved(test) instanceof ExecutableElement predicate)
                        || !key(predicate).equals(LIST+"#isMouseOver(double,double)")
                        || !(branch.getThenStatement() instanceof BlockTree block) || block.getStatements().size()!=1
                        || !(block.getStatements().getFirst() instanceof ReturnTree ret)
                        || !(ret.getExpression() instanceof MethodInvocationTree call)
                        || !(call.getMethodSelect() instanceof MemberSelectTree action)
                        || !pane(action.getExpression()) || !argsBound(call,method)
                        || !resolved(action.getExpression()).equals(resolved(hit.getExpression()))
                        || !(resolved(call) instanceof ExecutableElement wheel)
                        || !key(wheel).equals(LIST+"#"+WHEEL3)) return false;
            }
            return true;
        }

        @Override public Void visitMethod(MethodTree node, Void unused) {
            var method=(ExecutableElement)trees.getElement(getCurrentPath());
            if (directList(enclosing())) new QuadProjection(this,node).project(extension==null ? null : extension.helper());
            if (method.getSimpleName().contentEquals("mouseScrolled") && subtype(enclosing(),SCREEN)
                    && paneDispatch(node,method)) {
                var screen=enclosing();
                require(directParent(screen).equals(SCREEN)
                        && screen.getNestingKind()==NestingKind.TOP_LEVEL
                        && task.getElements().getAllMembers(screen).stream().noneMatch(e ->
                                e instanceof ExecutableElement ex && (ex.getSimpleName()+args(ex)).equals(WHEEL4))
                        && overrides(method,GUI+"Element",WHEEL3)
                        && method.getModifiers().equals(Set.of(Modifier.PUBLIC)), "unsupported screen scroll owner");
                // Both Mouse bodies supply the same scaled coordinates and the same
                // vertical (optionally discrete) delta even for zero vertical motion.
                // Keep the old public callback and have the new entry dispatch once.
                legacyBridge(node,"public boolean mouseScrolled(double x, double y, double horizontal, double vertical)"
                        +" { return this.mouseScrolled(x, y, vertical); }",
                        "screen.vertical",name(screen)+"#"+WHEEL4,name(screen)+"#"+WHEEL3,
                        "this.mouseScrolled(x, y, vertical)");
            }
            return super.visitMethod(node,unused);
        }

        void field(Tree node) {
            Element resolved=trees.getElement(getCurrentPath());
            if (!(resolved instanceof VariableElement f) || !name(f.getEnclosingElement()).equals(LIST)) return;
            String id=f.getSimpleName().toString();
            require(!id.equals("height"), "legacy full height read");
            if (!id.equals("width") && !BOUNDS.containsKey(id)) return;
            TreePath parent=getCurrentPath().getParentPath();
            Tree lhs=node;
            while (parent.getLeaf() instanceof ParenthesizedTree) {
                lhs=parent.getLeaf();
                parent=parent.getParentPath();
            }
            Tree usage=parent.getLeaf();
            require(!(usage instanceof AssignmentTree a && a.getVariable()==lhs)
                    && !(usage instanceof CompoundAssignmentTree c && c.getVariable()==lhs)
                    && !Set.of(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT,
                            Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.POSTFIX_DECREMENT).contains(usage.getKind()),
                    "geometry write invalidates derived list bounds");
            if (id.equals("width")) return;
            require(directList(enclosing()) && Set.of(id,"this."+id).contains(raw(node)),
                    "unreviewed list field access");
            String getter=BOUNDS.get(id)+"()";
            replace(start(node),end(node),"super."+getter,"list.bounds."+id,node,WIDGET+"#"+getter);
        }

        @Override public Void visitIdentifier(IdentifierTree node,Void unused) {
            field(node);
            return super.visitIdentifier(node,unused);
        }
        @Override public Void visitMemberSelect(MemberSelectTree node,Void unused) {
            field(node);
            return super.visitMemberSelect(node,unused);
        }
        @Override public Void visitMemberReference(MemberReferenceTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m
                    && name(m.getEnclosingElement()).equals(LIST))
                require(!Set.of("updateSize","setLeftPos","method_35721","mouseScrolled")
                        .contains(m.getSimpleName().toString()), "method reference to migrated API");
            return super.visitMemberReference(node,unused);
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
            if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement m))
                return super.visitMethodInvocation(call,unused);
            String selector=key(m);
            if (Set.of(LIST+BEFORE,ALWAYS+BEFORE).contains(selector)) {
                require(directList(enclosing()) && raw(call.getMethodSelect()).equals("super")
                        && call.getTypeArguments().isEmpty() && call.getArguments().size()==6,
                        "unsupported list construction");
                var a=call.getArguments();
                for (int i=0;i<a.size();i++) {
                    var arg=a.get(i);
                    require(arg instanceof IdentifierTree && resolved(arg) instanceof VariableElement p
                            && p.getKind()==ElementKind.PARAMETER && p.getSimpleName().contentEquals(raw(arg))
                            && p.asType().toString().equals(i==0?CLIENT:"int"),"nontrivial list argument");
                }
                // Keep the authored public constructor intact. Only reads of already
                // evaluated primitive parameters can be rearranged in super(...).
                int first=start(a.get(2)), stop=end(a.get(4));
                require(text.substring(first,stop).matches("[A-Za-z0-9_$,\\s]+"),"decorated constructor");
                String top=raw(a.get(3)), bottom=raw(a.get(4));
                replace(first,stop,bottom+" - "+top+", "+top,"list.viewport",call,
                        name(m.getEnclosingElement())+AFTER);
            }
            if (name(m.getEnclosingElement()).equals(LIST)) {
                require(!Set.of("updateSize","method_35721").contains(m.getSimpleName().toString()),
                        "unprojected legacy screen extent");
                if (Set.of(LIST+"#setLeftPos(int)",LIST+"#"+WHEEL3).contains(selector)) {
                    require(call.getMethodSelect() instanceof MemberSelectTree sel
                            && trees.getTypeMirror(TreePath.getPath(unit,sel.getExpression())) instanceof DeclaredType dt
                            && dt.asElement() instanceof TypeElement receiver && directList(receiver)
                            && trees.getPath(receiver)!=null, "unbound bridge recipient");
                    var target=(MemberSelectTree)call.getMethodSelect();
                    var receiver=(DeclaredType)trees.getTypeMirror(TreePath.getPath(unit,target.getExpression()));
                    replace(start(call),start(call),"","list.retain-call",call,
                            name(receiver.asElement())+"#"+m.getSimpleName()+args(m));
                }
            }
            return super.visitMethodInvocation(call,unused);
        }

        // Constants must remain compile-time constants. The dynamic form is
        // allowed only in an initialized instance with a prior static Identifier,
        // so argument evaluation cannot be moved before first Identifier init.
        boolean constant(ExpressionTree expr,String pattern) {
            String literal=literal(expr);
            if (literal!=null) return raw(expr).equals("\""+literal+"\"") && literal.matches(pattern);
            return expr instanceof MemberSelectTree member && resolved(member.getExpression()) instanceof TypeElement
                    && resolved(expr) instanceof VariableElement field
                    && field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
                    && field.getConstantValue() instanceof String value && value.matches(pattern);
        }
        boolean initialized() {
            var p=getCurrentPath();
            while (p!=null && !(p.getLeaf() instanceof MethodTree)) p=p.getParentPath();
            if (p==null || !(trees.getElement(p) instanceof ExecutableElement here)
                    || here.getModifiers().contains(Modifier.STATIC) || here.getKind()!=ElementKind.METHOD
                    || !here.getEnclosingElement().equals(enclosing())) return false;
            var body=trees.getTree(enclosing()).getMembers();
            for (Tree member:body) {
                if (member instanceof BlockTree init && init.isStatic()) return false;
                if (!(member instanceof VariableTree v) || !(resolved(v) instanceof VariableElement field)) continue;
                if (!field.getModifiers().contains(Modifier.STATIC) || field.getConstantValue()!=null) continue;
                // First nonconstant static field in this class.
                return field.asType().toString().equals(YarnContract.ID)
                        && v.getInitializer() instanceof NewClassTree n
                        && resolved(n) instanceof ExecutableElement ctor
                        && name(ctor.getEnclosingElement()).equals(YarnContract.ID)
                        && n.getArguments().size()==1 && literal(n.getArguments().getFirst())!=null;
            }
            return false;
        }
        @Override public Void visitNewClass(NewClassTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ctor
                    && name(ctor.getEnclosingElement()).equals(YarnContract.ID)) {
                String owner=raw(node.getIdentifier());
                var a=node.getArguments();
                boolean dynamic=false;
                if (a.size()==2 && a.get(1) instanceof BinaryTree expr && expr.getKind()==Tree.Kind.PLUS
                        && expr.getLeftOperand() instanceof MethodInvocationTree getter
                        && getter.getArguments().isEmpty() && resolved(getter) instanceof ExecutableElement method
                        && task.getTypes().isSameType(method.getReturnType(),task.getElements().getTypeElement("java.lang.String").asType())
                        && literal(expr.getRightOperand())!=null && literal(expr.getRightOperand()).matches("[a-z0-9_./-]+"))
                    dynamic=initialized();
                boolean pair=a.size()==2 && constant(a.getFirst(),"[a-z0-9_.-]+")
                        && (constant(a.get(1),"[a-z0-9_./-]+") || dynamic);
                boolean plain=a.size()==1 && constant(a.getFirst(),"(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+");
                if ((pair || plain) && ctor.getParameters().stream().allMatch(
                        arg->arg.asType().toString().equals("java.lang.String"))
                        && node.getClassBody()==null && node.getEnclosingExpression()==null
                        && node.getTypeArguments().isEmpty()
                        && Set.of("Identifier",YarnContract.ID).contains(owner)
                        && text.substring(start(node),end(node.getIdentifier()))
                        .matches("new[ \\t\\r\\n]+"+java.util.regex.Pattern.quote(owner))) {
                    replace(start(node),end(node.getIdentifier()),owner+".of",
                            dynamic?"identifier.checked-suffix":"identifier.constant",node,
                            YarnContract.ID+"#of"+args(ctor));
                }
            }
            return super.visitNewClass(node,unused);
        }

        String apply() {
            require(forwarded.equals(received),"unpaired cross-method builder");
            edits.sort(Comparator.comparingInt(Change::from).thenComparingInt(Change::to));
            int cursor=0;
            var result=new StringBuilder();
            Set<YarnPass.Place> anchors=new HashSet<>();
            for (Change c:edits) {
                require(cursor<=c.from() && c.from()<=c.to() && c.to()<=text.length(),"overlapping list edit");
                result.append(text,cursor,c.from());
                int offset=result.length();
                var witness=new YarnPass.Place(path,c.anchor(),c.target());
                if (c.relative()==-2) {
                    require(anchors.contains(witness),"unwitnessed nested edit");
                    result.append(c.replacement());
                    cursor=c.to();
                    continue;
                }
                anchors.add(witness);
                int after=c.relative()>=0 ? offset+c.relative() : c.anchor()+(offset-c.from());
                require(after>=0 && (c.relative()>=0 || c.anchor()>=cursor),"overlapping witness");
                evidence.sites().add(new Site(path,line(c.anchor()),c.rule(),c.anchor(),after,c.target(),
                        c.call(),c.callAt()<0 ? -1 : offset+c.callAt()));
                result.append(c.replacement());
                cursor=c.to();
            }
            return result.append(text,cursor,text.length()).toString();
        }
    }

    static final class Target extends Pass {
        final Set<YarnPass.Place> symbols;
        Target(JavacTask task, CompilationUnitTree unit,String path,Set<YarnPass.Place> seen) throws IOException {
            super(task,unit,path);
            symbols=seen;
        }
        @Override public Void visitClass(ClassTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof TypeElement t && t.getNestingKind()==NestingKind.TOP_LEVEL)
                symbols.add(new YarnPass.Place(path,start(node),name(t)));
            return super.visitClass(node,unused);
        }
        @Override public Void visitMemberSelect(MemberSelectTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof TypeElement type)
                symbols.add(new YarnPass.Place(path,start(node),name(type)));
            if (trees.getElement(getCurrentPath()) instanceof VariableElement f && f.getKind().isField())
                symbols.add(new YarnPass.Place(path,start(node),name(f.getEnclosingElement())+"#"+f.getSimpleName()));
            // Both authored static constants and generated instance assignments bind to their owner.
            return super.visitMemberSelect(node,unused);
        }
        @Override public Void visitIdentifier(IdentifierTree node,Void unused) {
            if (name(trees.getElement(getCurrentPath())).equals(QuadProjection.BUILDER))
                symbols.add(new YarnPass.Place(path,start(node),QuadProjection.BUILDER));
            return super.visitIdentifier(node,unused);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method)
                symbols.add(new YarnPass.Place(path,start(node),key(method)));
            return super.visitMethodInvocation(node,unused);
        }
        @Override public Void visitMethod(MethodTree node,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method) {
                String selector=method.getSimpleName()+args(method);
                boolean proven=switch (selector) {
                    case QuadProjection.HOOK -> overrides(method,LIST,selector) && onlyOverride(node);
                    case WHEEL4 -> overrides(method,GUI+"Element",WHEEL4) && onlyOverride(node);
                    case "getScrollbarX()" -> overrides(method,LIST,selector) && onlyOverride(node);
                    case "getEntryAtPosition(double,double)" -> overrides(method,LIST,selector) && onlyOverride(node);
                    case "render(net.minecraft.client.gui.DrawContext,int,int,float)" ->
                            overrides(method,WIDGET,selector) && onlyOverride(node);
                    default -> true;
                };
                if (proven) symbols.add(new YarnPass.Place(path,start(node),key(method)));
            }
            return super.visitMethod(node,unused);
        }
    }

    static Map<String,String> run(Path input,List<String> paths,String cp,Evidence evidence,
                                  Map<String,String> draft,Extension extension) throws IOException {
        boolean source=draft==null;
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        try (var fm=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var files=paths.stream().map(input::resolve).toList();
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("--release",source?"17":"21",
                    "-proc:none","-implicit:none","-Xmaxerrs","512","-sourcepath","empty",
                    "-processorpath","empty","-classpath",cp),null,fm.getJavaFileObjectsFromPaths(files));
            List<CompilationUnitTree> units=new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            var errors=diag.getDiagnostics().stream().filter(d->d.getKind()==Diagnostic.Kind.ERROR).toList();
            require(errors.size()<512 && units.size()==paths.size(),"incomplete Java attribution");
            for (var error:errors) {
                String path=error.getSource()==null ? "" : YarnPass.name(input,error.getSource());
                require(!source && paths.contains(path),"unattributed input "+path+":"+error.getLineNumber()+" "+error.getCode());
                evidence.targetErrors().add(new YarnPass.Problem(path,error.getLineNumber(),error.getCode()));
            }
            Map<String,String> after=new TreeMap<>();
            Set<YarnPass.Place> seen=new HashSet<>();
            for (var unit:units) {
                String path=YarnPass.name(input,unit.getSourceFile());
                String pkg=String.valueOf(unit.getPackageName());
                require(paths.contains(path) && !pkg.matches("(?:java|javax|jdk|net\\.minecraft|net\\.fabricmc"
                        +"|com\\.llamalad7\\.mixinextras|org\\.joml|org\\.quiltmc|org\\.spongepowered)(?:\\..*)?"), "platform shadow");
                if (source) {
                    var pass=new Source(task,unit,path,evidence);
                    require(!pass.text.matches("(?s).*\\\\u+[a-fA-F0-9]{4}.*"),"unicode escapes unsupported");
                    pass.extension=extension;
                    pass.scan(unit,null);
                    if (extension!=null) extension.project(pass);
                    after.put(path,pass.apply());
                } else {
                    var pass=new Target(task,unit,path,seen);
                    require(pass.text.equals(draft.get(path)), "changed draft");
                    pass.scan(unit,null);
                }
            }
            if (!source) for (Site site:evidence.sites()) {
                require(seen.contains(new YarnPass.Place(site.path(),site.after(),site.target())),
                        "unverified "+site.path()+":"+site.line()+" "+site.target());
                if (!site.nestedCall().isEmpty())
                    require(seen.contains(new YarnPass.Place(site.path(),site.nestedOffset(),site.nestedCall())),
                            "unverified nested call "+site.nestedCall());
            }
            return after;
        }
    }

    public static void main(String[] args) throws IOException {
        require(args.length==7,"source, paths, paired SDK, paired classpaths, private draft required");
        Path base=Path.of(args[0]).toRealPath();
        Path output=Path.of(args[6]).toAbsolutePath().normalize();
        require(!Files.exists(output,LinkOption.NOFOLLOW_LINKS) && !output.startsWith(base)
                && !base.startsWith(output) && output.getParent().toRealPath().equals(output.getParent()),
                "use a fresh private draft");
        var paths=Files.readAllLines(Path.of(args[1]));
        require(!paths.isEmpty() && paths.size()<=4096 && new HashSet<>(paths).size()==paths.size(),
                "invalid file list");
        for (String name:paths) {
            Path f=base.resolve(name);
            require(name.matches("[a-zA-Z0-9_$-]+(?:/[a-zA-Z0-9_$-]+)*/[a-zA-Z_$][a-zA-Z0-9_$]*\\.java")
                    && f.equals(f.toRealPath()) && f.startsWith(base) && Files.size(f)<=2_000_000,"invalid Java path");
        }
        for (int i=2;i<=3;i++) {
            require(args[i+2].startsWith(args[i]+java.io.File.pathSeparator),"ambiguous game classpath");
            verify(Path.of(args[i]),i==3);
        }
        var evidence=new Evidence(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
        var draft=run(base,paths,args[4],evidence,null,null);
        require(draft.size()==paths.size(),"incomplete input");
        Files.createDirectory(output);
        for (var entry:draft.entrySet()) {
            var dest=output.resolve(entry.getKey());
            Files.createDirectories(dest.getParent());
            Files.writeString(dest,entry.getValue(),StandardOpenOption.CREATE_NEW);
        }
        run(output,paths,args[5],evidence,draft,null);
        System.out.println(new Gson().toJson(evidence));
    }
}
