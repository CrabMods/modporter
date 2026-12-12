import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/** Project-scoped client UI projection. Its private drafts are never release evidence. */
public final class WidgetProjection implements ListProjection.Extension {
    static final String GUI=ListProjection.GUI, W=GUI+"widget.", SCREEN=ListProjection.SCREEN;
    static final String OPTIONS=GUI+"screen.option.GameOptionsScreen", LIST=ListProjection.LIST;
    static final String CTX=GUI+"DrawContext", TEXT="net.minecraft.text.Text", ID="net.minecraft.util.Identifier";
    static final String TOAST="net.minecraft.client.toast.SystemToast", INPUT=W+"TextFieldWidget";
    static final String IMAGE=W+"TexturedButtonWidget", OPTION=W+"OptionListWidget", DRAW="("+CTX+",int,int,float)";
    static final String NARRATE="("+GUI+"screen.narration.NarrationMessageBuilder)";
    static final String GRID=W+"GridWidget", EVENT="org.spongepowered.asm.mixin.injection.callback.CallbackInfo";
    static final String LINKS="net.minecraft.server.ServerLinks";
    final String mixins,helpers;
    final Set<String> features=new TreeSet<>();

    WidgetProjection(String mixins,String helpers) {
        this.mixins=mixins;
        this.helpers=helpers;
    }
    static void check(boolean ok,String msg) { ListProjection.require(ok,"ui: "+msg); }
    @Override public String helper() { return helpers; }
    @Override public void project(ListProjection.Source p) { new Analysis(p).scan(p.unit,null); }

    final class Analysis extends TreePathScanner<Void,Void> {
        final ListProjection.Source p;
        Analysis(ListProjection.Source p) { this.p=p; }

        String key(Tree n) { return p.resolved(n) instanceof ExecutableElement m ? p.key(m) : ""; }
        String raw(Tree n) { return p.raw(n); }
        String name(Tree n) { return p.name(p.resolved(n)); }
        String fqn(Tree n) {
            var mirror=p.trees.getTypeMirror(TreePath.getPath(p.unit,n));
            return mirror==null ? "" : p.task.getTypes().erasure(mirror).toString();
        }
        List<MethodTree> methods(ClassTree type,String sig) {
            return type.getMembers().stream().filter(MethodTree.class::isInstance).map(MethodTree.class::cast)
                    .filter(m->key(m).endsWith("#"+sig)).toList();
        }
        MethodTree one(ClassTree t,String sig) {
            var ms=methods(t,sig);
            check(ms.size()==1 && ms.getFirst().getBody()!=null,"expected one implementation of "+sig);
            return ms.getFirst();
        }
        boolean nameUsed(ClassTree t,String method) {
            return t.getMembers().stream().anyMatch(n->n instanceof MethodTree m && m.getName().contentEquals(method));
        }
        MethodInvocationTree call(StatementTree s) {
            return s instanceof ExpressionStatementTree es && es.getExpression() instanceof MethodInvocationTree m?m:null;
        }
        MethodInvocationTree exactCall(StatementTree s,String k) {
            var c=call(s);
            check(c!=null && key(c).equals(k),"expected "+k);
            return c;
        }
        void clean(Tree n) {
            check(!raw(n).contains("/*") && !raw(n).contains("//"),"cannot displace comments");
        }
        void edit(int from,int to,String out,String rule,Tree old,int offset,String target) {
            check(offset>=0 && offset<=out.length(),"missing "+rule+" anchor");
            p.edits.add(new ListProjection.Change(from,to,out,"ui."+rule,p.start(old),offset,target,"",-1));
        }
        void swap(Tree old,String out,String rule,String target) {
            clean(old);
            edit(p.start(old),p.end(old),out,rule,old,0,target);
        }
        void extra(ClassTree type,Tree anchor,String code,String rule,String sig) {
            String nl=p.text.contains("\r\n")?"\r\n":"\n";
            String out=nl+code.replace("\n",nl);
            int pos=p.end(type)-1;
            check(p.text.charAt(pos)=='}',"invalid member boundary");
            edit(pos,pos,out,rule,anchor,out.indexOf(code.stripLeading().charAt(0)),name(type)+"#"+sig);
        }
        void mark(Tree anchor,String rule,String target) {
            edit(p.start(anchor),p.start(anchor),"",rule,anchor,0,target);
        }
        TypeElement top(Tree node) {
            for (var c=TreePath.getPath(p.unit,node);c!=null;c=c.getParentPath()) {
                if (c.getLeaf() instanceof ClassTree t) return (TypeElement)p.resolved(t);
            }
            throw new IllegalArgumentException("missing enclosing class");
        }

        @Override public Void visitClass(ClassTree node,Void unused) {
            var type=(TypeElement)p.resolved(node);
            if (p.subtype(type,ListProjection.WIDGET) && !methods(node,"render"+DRAW).isEmpty()) {
                var callback=one(node,"render"+DRAW);
                var owner=(ExecutableElement)p.resolved(callback);
                check(p.onlyOverride(callback) && p.overrides(owner,ListProjection.WIDGET,"render"+DRAW)
                        && owner.getModifiers().equals(Set.of(Modifier.PUBLIC)),"unknown widget render override");
                mark(callback,"render-override",p.key(owner));
            }
            if (type.getNestingKind()==NestingKind.TOP_LEVEL) {
                String parent=p.directParent(type);
                if (p.directList(type)) list(node,parent.equals(LIST));
                if (parent.equals(IMAGE)) {
                    check(node.getMembers().stream().filter(m->m instanceof MethodTree mt
                            && mt.getReturnType()==null).count()==1,"ambiguous texture constructor");
                    check(p.onlyOverride(one(node,"renderButton"+DRAW)),"missing texture callback");
                    swap(node.getExtendsClause(),helpers+".PorterLegacyButton","texture-parent",helpers+".PorterLegacyButton");
                    features.add("uv");
                }
                if (parent.equals(OPTIONS) || parent.equals(SCREEN) && !methods(node,"render"+DRAW).isEmpty()) {
                    screen(node,parent.equals(OPTIONS));
                }
                for (var a:node.getModifiers().getAnnotations()) {
                    if (p.annotation(a).equals("org.spongepowered.asm.mixin.Mixin")
                            && a.getArguments().size()==1 && a.getArguments().getFirst() instanceof AssignmentTree target
                            && target.getExpression() instanceof MemberSelectTree clazz && clazz.getIdentifier().contentEquals("class")
                            && name(clazz.getExpression()).equals(GUI+"screen.GameMenuScreen"))
                        menu(node);
                }
            }
            return super.visitClass(node,unused);
        }

        @Override public Void visitMemberSelect(MemberSelectTree node,Void unused) {
            if (p.resolved(node) instanceof VariableElement field && field.getKind().isField()
                    && p.resolved(node.getExpression()) instanceof TypeElement) {
                String key=p.name(field.getEnclosingElement())+"#"+field.getSimpleName();
                if (key.equals(GUI+"screen.TitleScreen#COPYRIGHT")) {
                    swap(node,mixins+".PorterCopyrightAccess.porter$getTitleCredit()",
                            "read-title-credit",mixins+".PorterCopyrightAccess#porter$getTitleCredit()");
                    features.add("credit");
                } else if (key.equals(SCREEN+"#OPTIONS_BACKGROUND_TEXTURE")) {
                    swap(node,helpers+".PorterDraw.tile()","background-tile",helpers+".PorterDraw#tile()");
                    features.add("tile");
                } else if (key.equals(TOAST+".Type#TUTORIAL_HINT")) {
                    var up=getCurrentPath().getParentPath().getLeaf();
                    check(up instanceof MethodInvocationTree m && m.getArguments().size()==4 && m.getArguments().get(1)==node
                            && key(m).equals(TOAST+"#add(net.minecraft.client.toast.ToastManager,"+TOAST+".Type,"+TEXT+","+TEXT+")"),
                            "tutorial identity is used outside a single addition");
                    swap(node,helpers+".PorterToast.HINT","new-hint-type",helpers+".PorterToast#HINT");
                    features.add("toast");
                }
            }
            return super.visitMemberSelect(node,unused);
        }

        @Override public Void visitNewClass(NewClassTree node,Void unused) {
            var type=node.getIdentifier();
            if (name(type).equals(IMAGE)) {
                String args=((p.resolved(node) instanceof ExecutableElement m) ? p.args(m):"");
                String suffix="(int,int,int,int,int,int,int,"+ID+",int,int,"+W+"ButtonWidget.PressAction";
                check((args.equals(suffix+")") || args.equals(suffix+","+TEXT+")"))
                        && node.getEnclosingExpression()==null && p.directParent(top(node)).equals(SCREEN),
                        "unsupported UV constructor: "+args);
                swap(type,helpers+".PorterLegacyButton","uv-button",helpers+".PorterLegacyButton");
                features.add("uv");
            }
            return super.visitNewClass(node,unused);
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree method,Void unused) {
            if (key(method).equals(CTX+"#drawTexture("+ID+",int,int,float,float,int,int,int,int)")) {
                var args=method.getArguments();
                var first=args.getFirst();
                if (p.resolved(first) instanceof VariableElement field && field.getKind()==ElementKind.FIELD
                        && field.getModifiers().equals(Set.of(Modifier.STATIC,Modifier.PRIVATE,Modifier.FINAL))
                        && field.getEnclosingElement().equals(top(method))
                        && p.trees.getTree(field) instanceof VariableTree var
                        && var.getInitializer() instanceof NewClassTree id
                        && key(id).equals(ID+"#<init>(java.lang.String,java.lang.String)")
                        && id.getArguments().getFirst() instanceof LiteralTree ns
                        && id.getArguments().getLast() instanceof LiteralTree file) {
                    String which=switch (ns.getValue()+":"+file.getValue()) {
                        case "realms:textures/gui/realms/trial_icon.png" -> "trial";
                        case "minecraft:textures/gui/world_selection.png" -> "error";
                        default -> "";
                    };
                    if (!which.isEmpty()) {
                        var ref=(MemberSelectTree)method.getMethodSelect();
                        var c=ref.getExpression();
                        check(c instanceof IdentifierTree && p.resolved(c).getKind()==ElementKind.PARAMETER
                                && first instanceof IdentifierTree,"nonordinary icon use");
                        region(method,which);
                        clean(ref);
                        String original=p.text.substring(p.end(ref),p.start(first));
                        check(original.matches("\\s*\\(\\s*"),"nonordinary icon punctuation");
                        String target=helpers+".PorterDraw";
                        edit(p.start(ref),p.start(first),target+"."+which+"("+raw(c)+", ","icon-"+which,method,0,
                                target+"#"+which+"("+CTX+","+ID+",int,int,float,float,int,int,int,int)");
                        features.add(which);
                    }
                }
            }
            return super.visitMethodInvocation(method,unused);
        }

        VariableTree local(ExpressionTree expr,MethodTree method,List<Integer> permittedWrites) {
            check(expr instanceof IdentifierTree && p.resolved(expr) instanceof VariableElement v
                    && v.getKind()==ElementKind.LOCAL_VARIABLE && v.asType().getKind()==TypeKind.INT
                    && v.getEnclosingElement().equals(p.resolved(method))
                    && p.trees.getTree(v) instanceof VariableTree,"unbound icon local");
            var element=p.resolved(expr);
            var writes=new ArrayList<Integer>();
            new TreeScanner<Void,Void>() {
                boolean same(ExpressionTree tree) {
                    while (tree instanceof ParenthesizedTree par) tree=par.getExpression();
                    return tree instanceof IdentifierTree && element.equals(p.resolved(tree));
                }
                @Override public Void visitAssignment(AssignmentTree node,Void unused) {
                    if (same(node.getVariable())) {
                        check(node.getExpression() instanceof LiteralTree l && l.getValue() instanceof Integer,"dynamic UV offset");
                        writes.add((Integer)((LiteralTree)node.getExpression()).getValue());
                    }
                    return super.visitAssignment(node,unused);
                }
                @Override public Void visitCompoundAssignment(CompoundAssignmentTree node,Void unused) {
                    check(!same(node.getVariable()),"compound UV assignment");
                    return super.visitCompoundAssignment(node,unused);
                }
                @Override public Void visitUnary(UnaryTree node,Void unused) {
                    switch(node.getKind()) {
                        case PREFIX_INCREMENT,PREFIX_DECREMENT,POSTFIX_INCREMENT,POSTFIX_DECREMENT ->
                                check(!same(node.getExpression()),"mutable UV offset");
                        default -> { }
                    }
                    return super.visitUnary(node,unused);
                }
            }.scan(method.getBody(),null);
            check(writes.equals(permittedWrites),"unexpected icon writes");
            return (VariableTree)p.trees.getTree(element);
        }

        boolean fixed(ExpressionTree expr,int value) {
            return expr instanceof LiteralTree l && Integer.valueOf(value).equals(l.getValue())
                    || expr instanceof IdentifierTree && p.resolved(expr) instanceof VariableElement e
                    && Integer.valueOf(value).equals(e.getConstantValue());
        }
        void region(MethodInvocationTree method,String which) {
            var enclosing=TreePath.getPath(p.unit,method);
            while (enclosing!=null && !(enclosing.getLeaf() instanceof MethodTree)) enclosing=enclosing.getParentPath();
            check(enclosing!=null,"method scope required");
            var fn=(MethodTree)enclosing.getLeaf();
            var a=method.getArguments();
            check(a.get(3) instanceof LiteralTree u && (which.equals("trial")?Float.valueOf(0):Float.valueOf(96)).equals(u.getValue()),
                    "unexpected texture origin");
            if (which.equals("trial")) {
                check(fixed(a.get(5),8) && fixed(a.get(6),8) && fixed(a.get(7),8) && fixed(a.get(8),16)
                        && fixed(local(a.get(4),fn,List.of(8)).getInitializer(),0),"trial icon is not an 8-by-8 two-state sprite");
                return;
            }
            check(a.get(4) instanceof TypeCastTree cast && fqn(cast).equals("float")
                    && a.get(6) instanceof IdentifierTree && a.get(8) instanceof IdentifierTree
                    && p.resolved(a.get(5)).equals(p.resolved(a.get(6))) && p.resolved(a.get(7)).equals(p.resolved(a.get(8))),
                    "expected square error region");
            var v=local(((TypeCastTree)a.get(4)).getExpression(),fn,List.of());
            var side=local(a.get(5),fn,List.of());
            var texture=local(a.get(7),fn,List.of());
            check(v.getInitializer() instanceof ConditionalExpressionTree hover
                    && hover.getTrueExpression() instanceof IdentifierTree
                    && p.resolved(hover.getTrueExpression()).equals(p.resolved(side))
                    && fixed(hover.getFalseExpression(),0),"error hover offset");
            check(side.getInitializer() instanceof ConditionalExpressionTree size
                    && fixed(size.getTrueExpression(),19) && fixed(size.getFalseExpression(),32),
                    "error icon needs the authored 19/32 sizes");
            // Do not assume the two selection conditions return the same value.
            // The helper handles both mixed cases as well.
            check(texture.getInitializer() instanceof ConditionalExpressionTree tw
                    && fixed(tw.getFalseExpression(),256)
                    && tw.getTrueExpression() instanceof TypeCastTree cast && fqn(cast).equals("int")
                    && cast.getExpression() instanceof ParenthesizedTree g && g.getExpression() instanceof BinaryTree outer
                    && outer.getKind()==Tree.Kind.DIVIDE && fixed(outer.getLeftOperand(),256)
                    && outer.getRightOperand() instanceof ParenthesizedTree r && r.getExpression() instanceof BinaryTree inner
                    && inner.getKind()==Tree.Kind.DIVIDE && fixed(inner.getLeftOperand(),32)
                    && inner.getRightOperand() instanceof TypeCastTree ratio && fqn(ratio).equals("double")
                    && fixed(ratio.getExpression(),19),"error icon texture scale");
        }

        void screen(ClassTree t,boolean options) {
            var render=one(t,"render"+DRAW);
            var body=render.getBody().getStatements();
            var bg=exactCall(body.getFirst(),SCREEN+"#renderBackgroundTexture("+CTX+")");
            var draws=body.stream().map(this::call).filter(Objects::nonNull)
                    .filter(c->key(c).equals(SCREEN+"#render"+DRAW)).toList();
            check(p.onlyOverride(render) && p.overrides((ExecutableElement)p.resolved(render),SCREEN,"render"+DRAW)
                    && raw(bg.getMethodSelect()).equals("this.renderBackgroundTexture") && draws.size()==1
                    && raw(draws.getFirst().getMethodSelect()).equals("super.render")
                    && !nameUsed(t,"renderBackground") && !nameUsed(t,"setInitialFocus")
                    && !nameUsed(t,"renderBackgroundTexture") && !p.text.contains("porter$"),
                    "authored background order");
            String host=name(t);
            var draw=draws.getFirst();
            for (int i=0;i<4;i++)
                check(p.resolved(draw.getArguments().get(i)).equals(p.resolved(render.getParameters().get(i))),
                        "nonlocal super.render argument");
            check(p.resolved(bg.getArguments().getFirst()).equals(p.resolved(render.getParameters().getFirst())),
                    "background is using another context");
            mark(bg,"authored-background",host+"#renderBackgroundTexture("+CTX+")");
            String guard="this.porter$nextBackground = true; try { ";
            var statement=TreePath.getPath(p.unit,draw).getParentPath().getLeaf();
            edit(p.start(statement),p.end(statement),guard+raw(statement)+" } finally { this.porter$nextBackground = false; }",
                    "ordered-drawables",draw,guard.length(),SCREEN+"#render"+DRAW);
            extra(t,render,"    public void renderBackgroundTexture("+CTX+" c) {\n"
                    +"        "+helpers+".PorterDraw.background(c, this.width, this.height);\n    }\n",
                    "menu-background","renderBackgroundTexture("+CTX+")");
            extra(t,render,"    @Override public void renderBackground("+CTX+" c, int x, int y, float delta) {\n"
                    +"        if (!this.porter$nextBackground) super.renderBackground(c, x, y, delta);\n"
                    +"        else this.porter$nextBackground = false;\n    }\n"
                    +"    private boolean porter$nextBackground;\n","single-background","renderBackground"+DRAW);
            var init=one(t,"init()");
            extra(t,init,"    @Override protected void setInitialFocus() {\n"
                    +"        // This screen owns its initial focus in init(). No second keyboard traversal.\n"
                    +"    }\n","authored-focus","setInitialFocus()");
            features.add("background");
            if (options) options(t,init);
            else timedInput(t,init);
        }

        void options(ClassTree t,MethodTree init) {
            var stmts=init.getBody().getStatements();
            check(stmts.size()>=3 && stmts.getFirst() instanceof ExpressionStatementTree e
                    && e.getExpression() instanceof AssignmentTree a && a.getExpression() instanceof NewClassTree
                    && fqn(a.getVariable()).equals(OPTION)
                    && p.resolved(a.getVariable()).getModifiers().equals(Set.of(Modifier.PRIVATE))
                    && !nameUsed(t,"addOptions") && !nameUsed(t,"initTabNavigation")
                    && !nameUsed(t,"close"),"custom option layout");
            var assign=(AssignmentTree)((ExpressionStatementTree)stmts.getFirst()).getExpression();
            var create=(NewClassTree)assign.getExpression();
            var a=create.getArguments();
            check(key(create).equals(OPTION+ListProjection.BEFORE) && create.getClassBody()==null
                    && a.stream().map(this::raw).toList().equals(
                            List.of("this.client","this.width","this.height","32","this.height - 32","25")),
                    "unsupported option geometry");
            var values=exactCall(stmts.get(1),OPTION+"#addAll(net.minecraft.client.option.SimpleOption[])");
            check(values.getMethodSelect() instanceof MemberSelectTree member
                    && raw(member.getExpression()).equals(raw(assign.getVariable()))
                    && values.getArguments().size()==1 && values.getArguments().getFirst() instanceof MethodInvocationTree local
                    && local.getArguments().isEmpty() && p.resolved(local).getModifiers().contains(Modifier.STATIC)
                    && local.getMethodSelect() instanceof MemberSelectTree ref
                    && p.resolved(ref.getExpression()) instanceof TypeElement,"nonlocal option registration");
            var expression=stmts.getFirst();
            int pos=p.start(expression);
            String layout="this.layout.setHeaderHeight(32); this.layout.setFooterHeight(32); ";
            edit(pos,pos,layout,"fixed-option-margins",expression,0,W+"ThreePartsLayoutWidget#setHeaderHeight(int)");
            clean(create);
            edit(p.start(create),p.end(create),"new "+helpers+".PorterOptions(this.client, this.width, this.height, this)",
                    "option-list",create,4,helpers+".PorterOptions");
            swap(values,"this.addOptions()","register-options",name(t)+"#addOptions()");
            extra(t,init,"    @Override protected void addOptions() { "+raw(stmts.get(1))+" }\n",
                    "option-hook","addOptions()");
            extra(t,init,"    @Override protected void initTabNavigation() { this.clearAndInit(); }\n",
                    "preserve-option-resize","initTabNavigation()");
            features.add("options");
        }

        void timedInput(ClassTree t,MethodTree init) {
            var vars=t.getMembers().stream().filter(VariableTree.class::isInstance).map(VariableTree.class::cast)
                    .filter(v->name(v.getType()).equals(INPUT)).toList();
            check(vars.size()==1 && vars.getFirst().getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    && vars.getFirst().getInitializer()==null,"ambiguous ticking input");
            var input=vars.getFirst();
            var field=p.resolved(input);
            var writes=new ArrayList<AssignmentTree>();
            var ticks=new ArrayList<MethodInvocationTree>();
            var focus=new ArrayList<MethodInvocationTree>();
            new TreeScanner<Void,Void>() {
                @Override public Void visitAssignment(AssignmentTree a,Void v) {
                    if (field.equals(p.resolved(a.getVariable()))) writes.add(a);
                    return super.visitAssignment(a,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree c,Void v) {
                    if (c.getMethodSelect() instanceof MemberSelectTree ref && field.equals(p.resolved(ref.getExpression()))) {
                        if (key(c).equals(INPUT+"#tick()")) ticks.add(c);
                        if (key(c).equals(INPUT+"#setFocused(boolean)")) focus.add(c);
                    }
                    return super.visitMethodInvocation(c,v);
                }
            }.scan(t,null);
            check(writes.size()==1 && writes.getFirst().getExpression() instanceof NewClassTree nc
                    && key(nc).equals(INPUT+"#<init>(net.minecraft.client.font.TextRenderer,int,int,int,int,"+INPUT+","+TEXT+")")
                    && nc.getClassBody()==null && field.equals(p.resolved(nc.getArguments().get(5)))
                    && ticks.size()==1 && one(t,"tick()").getBody().getStatements().stream().anyMatch(s->call(s)==ticks.getFirst())
                    && focus.size()==1 && raw(focus.getFirst().getArguments().getFirst()).equals("true")
                    && init.getBody().getStatements().stream().anyMatch(s->call(s)==focus.getFirst()),"caret ownership");
            String type=helpers+".PorterTimedInput";
            swap(input.getType(),type,"ticking-field",type);
            swap(((NewClassTree)writes.getFirst().getExpression()).getIdentifier(),type,"ticking-constructor",type);
            mark(ticks.getFirst(),"preserve-tick",type+"#tick()");
            features.add("tick");
        }

        void list(ClassTree type,boolean custom) {
            check(type.getExtendsClause() instanceof ParameterizedTypeTree pt && pt.getTypeArguments().size()==1
                    && !nameUsed(type,"getEntryAtPosition") && !nameUsed(type,"mouseReleased")
                    && !nameUsed(type,"clickedHeader") && !nameUsed(type,"isSelectButton")
                    && !p.text.contains("porter$"),"list dispatch or names");
            var arg=((ParameterizedTypeTree)type.getExtendsClause()).getTypeArguments().getFirst();
            String row=raw(arg);
            check(row.matches("[a-zA-Z_$][a-zA-Z0-9_$.]*") && p.resolved(arg) instanceof TypeElement,"row type");
            extra(type,type,"    @Override protected "+row+" getEntryAtPosition(double x, double y) {\n"
                    +"        "+row+" row = super.getEntryAtPosition(x, y);\n"
                    +"        return x < this.getScrollbarX() ? row : null;\n    }\n",
                    "scrollbar-hit-boundary","getEntryAtPosition(double,double)");
            extra(type,type,"    @Override public boolean mouseReleased(double x, double y, int button) {\n"
                    +"        super.mouseReleased(x, y, button);\n        return false;\n    }\n",
                    "release-result","mouseReleased(double,double,int)");
            if (custom) {
                check(!nameUsed(type,"mouseClicked") && !nameUsed(type,"appendClickableNarrations")
                        && !nameUsed(type,"updateScrollingState"),"authored dispatch");
                var narrate=one(type,"appendNarrations"+NARRATE);
                check(p.onlyOverride(narrate) && p.overrides((ExecutableElement)p.resolved(narrate),GUI+"Narratable",
                        "appendNarrations"+NARRATE),"narration callback");
                String prefix=p.text.substring(p.start(narrate),p.start(narrate.getParameters().getFirst()));
                check(prefix.matches("@Override\\s+public\\s+void\\s+appendNarrations\\s*\\(\\s*"),"narration entry");
                int pos=p.start(narrate)+prefix.indexOf("appendNarrations");
                p.replace(pos,pos+"appendNarrations".length(),"appendClickableNarrations","ui.narration",
                        narrate,name(type)+"#appendClickableNarrations"+NARRATE);
                extra(type,type,"    @Override public boolean mouseClicked(double x, double y, int button) {\n"
                        +"        int restore = porter$headerButton;\n        porter$headerButton = button;\n"
                        +"        try { return super.mouseClicked(x, y, button); }\n"
                        +"        finally { porter$headerButton = restore; }\n    }\n"
                        +"    private int porter$headerButton;\n"
                        +"    @Override protected boolean isSelectButton(int button) { return true; }\n"
                        +"    @Override protected boolean clickedHeader(int x, int y) { return porter$headerButton == 0; }\n",
                        "click-button","mouseClicked(double,double,int)");
                features.add("custom-list");
            } else {
                check(!nameUsed(type,"render") && !nameUsed(type,"drawMenuListBackground")
                        && !nameUsed(type,"drawHeaderAndFooterSeparators") && nameUsed(type,"mouseClicked"),
                        "native list draw ownership");
                var ctors=type.getMembers().stream().filter(m->m instanceof MethodTree mt && mt.getReturnType()==null)
                        .map(MethodTree.class::cast).toList();
                check(ctors.size()==1,"multiple native list constructors");
                var first=ctors.getFirst().getBody().getStatements().getFirst();
                var ctor=exactCall(first,ListProjection.ALWAYS+ListProjection.BEFORE);
                String save=" this.porter$fullHeight = "+raw(ctor.getArguments().get(2))+";";
                int pos=p.end(first);
                edit(pos,pos,save,"store-full-height",first,1,name(type)+"#porter$fullHeight");
                extra(type,type,"    @Override protected void drawMenuListBackground("+CTX+" c) {\n"
                        +"        "+helpers+".PorterDraw.panel(c, getX(), getY(), getRight(), getBottom(), getScrollAmount());\n"
                        +"    }\n    private final int porter$fullHeight;\n",
                        "panel","drawMenuListBackground("+CTX+")");
                extra(type,type,"    @Override protected void drawHeaderAndFooterSeparators("+CTX+" c) {\n"
                        +"        "+helpers+".PorterDraw.edges(c, getX(), getY(), getRight(), getBottom(), porter$fullHeight);\n"
                        +"    }\n","shadows","drawHeaderAndFooterSeparators("+CTX+")");
                features.add("stock-list");
            }
        }

        BinaryTree compared(IfTree test) {
            var condition=((ParenthesizedTree)test.getCondition()).getExpression();
            check(condition instanceof BinaryTree binary && binary.getKind()==Tree.Kind.EQUAL_TO
                    && binary.getLeftOperand() instanceof IdentifierTree
                    && p.resolved(binary.getLeftOperand()).getKind()==ElementKind.LOCAL_VARIABLE
                    && p.resolved(binary.getRightOperand()).getKind()==ElementKind.ENUM_CONSTANT,"style comparison");
            return (BinaryTree)condition;
        }


        void textPredicate(MethodInvocationTree marker) {
            var test=(ExecutableElement)p.resolved(marker);
            var impl=p.trees.getTree(test);
            check(impl!=null && impl.getBody()!=null && impl.getParameters().size()==2
                    && impl.getBody().getStatements().size()==2,"menu predicate body");
            var body=impl.getBody().getStatements();
            check(body.getFirst() instanceof IfTree first && first.getElseStatement()==null
                    && first.getThenStatement() instanceof BlockTree yes && yes.getStatements().size()==3
                    && body.getLast() instanceof ReturnTree out && out.getExpression() instanceof LiteralTree stop
                    && Boolean.FALSE.equals(stop.getValue()),"unsafe menu predicate");
            var methodPath=p.trees.getPath(test);
            check(methodPath!=null,"missing predicate declaration");
            // Bind the chain, not just the multiset of call descriptors. In
            // particular comparing a literal or a different button is unsafe.
            var guard=(IfTree)body.getFirst();
            var then=((BlockTree)guard.getThenStatement()).getStatements();
            var locals=new Object() {
                Element resolved(Tree n) { return p.trees.getElement(TreePath.getPath(methodPath,n)); }
                boolean same(ExpressionTree e,Tree declaration) {
                    return e instanceof IdentifierTree && resolved(e)!=null && resolved(e).equals(resolved(declaration));
                }
                ExpressionTree receiver(Tree node) {
                    check(node instanceof MethodInvocationTree m && m.getMethodSelect() instanceof MemberSelectTree,
                            "unbound translation predicate call");
                    return ((MemberSelectTree)((MethodInvocationTree)node).getMethodSelect()).getExpression();
                }
            };
            check(((ParenthesizedTree)guard.getCondition()).getExpression() instanceof InstanceOfTree instance
                    && instance.getPattern() instanceof BindingPatternTree button
                    && locals.same(instance.getExpression(),impl.getParameters().getFirst())
                    && locals.resolved(button.getVariable()).asType().toString().equals(W+"ButtonWidget")
                    && then.getFirst() instanceof VariableTree text
                    && locals.same(locals.receiver(text.getInitializer()),button.getVariable())
                    && then.get(1) instanceof VariableTree content
                    && locals.same(locals.receiver(content.getInitializer()),text)
                    && then.getLast() instanceof ReturnTree result && result.getExpression() instanceof BinaryTree both
                    && both.getKind()==Tree.Kind.CONDITIONAL_AND && both.getLeftOperand() instanceof InstanceOfTree type
                    && locals.same(type.getExpression(),content)
                    && p.name(locals.resolved(type.getType())).equals("net.minecraft.text.TranslatableTextContent")
                    && both.getRightOperand() instanceof MethodInvocationTree equals
                    && locals.same(equals.getArguments().getFirst(),impl.getParameters().getLast())
                    && locals.receiver(locals.receiver(equals)) instanceof ParenthesizedTree group
                    && group.getExpression() instanceof TypeCastTree cast && locals.same(cast.getExpression(),content)
                    && locals.resolved(type.getType()).equals(locals.resolved(cast.getType())),
                    "expected the active widget and supplied translation key");
            var calls=new ArrayList<String>();
            new TreeScanner<Void,Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                    var target=p.trees.getElement(TreePath.getPath(methodPath,call));
                    check(target instanceof ExecutableElement,"predicate member");
                    calls.add(p.key((ExecutableElement)target));
                    return super.visitMethodInvocation(call,unused);
                }
                @Override public Void scan(Tree node,Void unused) {
                    if (node!=null) check(switch (node.getKind()) {
                        case BLOCK, IF, PARENTHESIZED, INSTANCE_OF, BINDING_PATTERN, VARIABLE, MODIFIERS,
                             IDENTIFIER, MEMBER_SELECT, METHOD_INVOCATION, RETURN, BOOLEAN_LITERAL,
                             CONDITIONAL_AND, TYPE_CAST -> true;
                        default -> false;
                    },"menu predicate must only read and compare button text");
                    return super.scan(node,unused);
                }
            }.scan(impl.getBody(),null);
            check(calls.equals(List.of(W+"ClickableWidget#getMessage()","net.minecraft.text.Text#getContent()",
                    "java.lang.String#equals(java.lang.Object)","net.minecraft.text.TranslatableTextContent#getKey()")),
                    "unproven button-text read "+calls);
        }

        boolean assignment(StatementTree s,Element index,Element cursor) {
            return s instanceof ExpressionStatementTree a && a.getExpression() instanceof AssignmentTree e
                    && p.resolved(e.getVariable()).equals(index) && e.getExpression() instanceof BinaryTree add
                    && add.getKind()==Tree.Kind.PLUS && p.resolved(add.getLeftOperand()).equals(cursor)
                    && fixed(add.getRightOperand(),1);
        }
        NewClassTree append(IfTree test,Element sequence,Element index) {
            check(test.getThenStatement() instanceof BlockTree block && block.getStatements().size()==1,
                    "ambiguous menu action");
            var invoke=exactCall(((BlockTree)test.getThenStatement()).getStatements().getFirst(),
                    "java.util.List#add(int,java.lang.Object)");
            check(invoke.getMethodSelect() instanceof MemberSelectTree member && p.resolved(member.getExpression()).equals(sequence)
                    && p.resolved(invoke.getArguments().getFirst()).equals(index)
                    && invoke.getArguments().getLast() instanceof NewClassTree,"unbound menu insertion");
            return (NewClassTree)invoke.getArguments().getLast();
        }
        void fallback(ForLoopTree loop,VariableTree row,IfTree anchor,IfTree branch,
                      BinaryTree below,BinaryTree replace,ExpressionTree list) {
            var path=TreePath.getPath(p.unit,loop).getParentPath();
            check(path.getLeaf() instanceof BlockTree,"loop is not a direct statement");
            var scope=((BlockTree)path.getLeaf()).getStatements();
            check(scope.size()>=2 && scope.get(scope.size()-2)==loop && scope.getLast() instanceof IfTree
                    && loop.getInitializer().size()==1 && loop.getInitializer().getFirst() instanceof VariableTree i
                    && fixed(i.getInitializer(),0) && loop.getCondition() instanceof BinaryTree cond
                    && cond.getKind()==Tree.Kind.LESS_THAN && p.resolved(cond.getLeftOperand()).equals(p.resolved(i))
                    && cond.getRightOperand() instanceof MethodInvocationTree size && key(size).equals("java.util.List#size()")
                    && size.getMethodSelect() instanceof MemberSelectTree seq && p.resolved(seq.getExpression()).equals(p.resolved(list))
                    && loop.getUpdate().size()==1 && loop.getUpdate().getFirst().getExpression() instanceof UnaryTree step
                    && step.getKind()==Tree.Kind.POSTFIX_INCREMENT && p.resolved(step.getExpression()).equals(p.resolved(i)),
                    "nonstandard game menu iteration");
            var cursor=p.resolved(loop.getInitializer().getFirst());
            var draw=(IfTree)scope.getLast();
            check(((ParenthesizedTree)draw.getCondition()).getExpression() instanceof BinaryTree gate
                    && gate.getKind()==Tree.Kind.NOT_EQUAL_TO && raw(gate.getRightOperand()).equals("-1")
                    && draw.getElseStatement()==null && draw.getThenStatement() instanceof BlockTree body
                    && body.getStatements().size()==1 && body.getStatements().getFirst() instanceof IfTree choice
                    && choice.getElseStatement() instanceof IfTree icon && icon.getElseStatement()==null,
                    "unexpected fallback gate");
            var index=p.resolved(((BinaryTree)((ParenthesizedTree)draw.getCondition()).getExpression()).getLeftOperand());
            var seq=p.resolved(list);
            var set=call(((BlockTree)branch.getThenStatement()).getStatements().getFirst());
            check(index instanceof VariableElement local && local.getKind()==ElementKind.LOCAL_VARIABLE
                    && p.trees.getTree(local) instanceof VariableTree variable && raw(variable.getInitializer()).equals("-1")
                    && p.resolved(((MethodInvocationTree)row.getInitializer()).getArguments().getFirst()).equals(cursor)
                    && p.resolved(set.getArguments().getFirst()).equals(cursor)
                    && assignment(((BlockTree)anchor.getThenStatement()).getStatements().getFirst(),index,cursor)
                    && branch.getElseStatement() instanceof BlockTree alternative && alternative.getStatements().size()==2
                    && assignment(alternative.getStatements().getFirst(),index,cursor),"placement index is not preserved");
            var choice=(IfTree)((BlockTree)draw.getThenStatement()).getStatements().getFirst();
            var icon=(IfTree)choice.getElseStatement();
            var full=append(choice,seq,index);
            var small=append(icon,seq,index);
            var rowCase=compared(choice);
            var iconCase=compared(icon);
            var buttons=full.getArguments();
            var side=small.getArguments();
            check(p.resolved(rowCase.getLeftOperand()).equals(p.resolved(below.getLeftOperand()))
                    && p.resolved(rowCase.getRightOperand()).equals(p.resolved(below.getRightOperand()))
                    && p.resolved(iconCase.getLeftOperand()).equals(p.resolved(below.getLeftOperand()))
                    && !p.resolved(iconCase.getRightOperand()).equals(p.resolved(below.getRightOperand()))
                    && !p.resolved(iconCase.getRightOperand()).equals(p.resolved(replace.getRightOperand()))
                    && p.resolved(full).equals(p.resolved(set.getArguments().getLast()))
                    && buttons.size()==6 && fixed(buttons.get(2),204) && fixed(buttons.get(3),20)
                    && buttons.get(1) instanceof BinaryTree gap && gap.getKind()==Tree.Kind.PLUS && fixed(gap.getRightOperand(),24)
                    && side.size()>=4 && fixed(side.get(2),20) && fixed(side.get(3),20)
                    && p.resolved(small.getIdentifier()) instanceof TypeElement image && p.subtype(image,IMAGE),
                    "unproven full-size and icon insertion alternatives");
        }

        void menu(ClassTree type) {
            var candidates=type.getMembers().stream().filter(MethodTree.class::isInstance).map(MethodTree.class::cast)
                    .filter(m->key(m).endsWith("("+EVENT+","+GRID+","+GRID+".Adder,"+TEXT+")")).toList();
            check(candidates.size()==1 && !p.text.contains("porter$"),"ambiguous game menu callback");
            var m=candidates.getFirst();
            var annotations=m.getModifiers().getAnnotations();
            check(m.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    && annotations.size()==1 && p.annotation(annotations.getFirst()).equals("org.spongepowered.asm.mixin.injection.Inject")
                    && raw(annotations.getFirst()).replaceAll("\\s+","").equals(
                        "@Inject(method=\"initWidgets\",at=@At(value=\"INVOKE\",target=\"Lnet/minecraft/client/gui/widget/"
                        +"GridWidget;forEachChild(Ljava/util/function/Consumer;)V\"),locals=LocalCapture.CAPTURE_FAILEXCEPTION)"),
                    "game menu at/local capture contract");
            var loops=new ArrayList<ForLoopTree>();
            new TreeScanner<Void,Void>() {
                @Override public Void visitForLoop(ForLoopTree f,Void ignored) {
                    loops.add(f);
                    return super.visitForLoop(f,ignored);
                }
            }.scan(m.getBody(),null);
            check(loops.size()==1 && loops.getFirst().getStatement() instanceof BlockTree,"menu anchor loop");
            var loop=loops.getFirst();
            var steps=((BlockTree)loop.getStatement()).getStatements();
            check(steps.size()==3 && steps.getFirst() instanceof VariableTree v && name(v.getType()).equals(W+"Widget")
                    && v.getInitializer() instanceof MethodInvocationTree get && key(get).equals("java.util.List#get(int)")
                    && get.getMethodSelect() instanceof MemberSelectTree ref && ref.getExpression() instanceof IdentifierTree
                    && steps.get(1) instanceof IfTree && steps.getLast() instanceof IfTree,"menu loop shape");
            var row=(VariableTree)steps.getFirst();
            var list=((MemberSelectTree)((MethodInvocationTree)row.getInitializer()).getMethodSelect()).getExpression();
            check(p.resolved(list) instanceof VariableElement entries && entries.getKind()==ElementKind.LOCAL_VARIABLE
                    && p.trees.getTree(entries) instanceof VariableTree local
                    && local.getInitializer() instanceof MethodInvocationTree access
                    && access.getMethodSelect() instanceof MemberSelectTree getter
                    && getter.getExpression() instanceof ParenthesizedTree group && group.getExpression() instanceof TypeCastTree cast
                    && p.resolved(cast.getExpression()).equals(p.resolved(m.getParameters().get(1)))
                    && fqn(cast.getExpression()).equals(GRID),"unexpected menu owner");
            var below=compared((IfTree)steps.get(1));
            var anchor=(IfTree)steps.getLast();
            check(anchor.getThenStatement() instanceof BlockTree body && body.getStatements().size()==3
                    && body.getStatements().getLast() instanceof IfTree
                    && ((ParenthesizedTree)anchor.getCondition()).getExpression() instanceof MethodInvocationTree marker
                    && marker.getArguments().size()==2 && marker.getMethodSelect() instanceof MemberSelectTree member
                    && p.resolved(member.getExpression()) instanceof TypeElement
                    && marker.getArguments().getLast() instanceof LiteralTree literal && "menu.reportBugs".equals(literal.getValue())
                    && p.resolved(marker.getArguments().getFirst()).equals(p.resolved(row))
                    && p.resolved(marker) instanceof ExecutableElement match
                    && p.args(match).equals("("+W+"Widget,java.lang.String)") && match.getModifiers().contains(Modifier.STATIC)
                    && match.getReturnType().getKind()==TypeKind.BOOLEAN && p.trees.getTree(match)!=null,"unknown menu predicate");
            var marker=(MethodInvocationTree)((ParenthesizedTree)anchor.getCondition()).getExpression();
            textPredicate(marker);
            var branch=(IfTree)((BlockTree)anchor.getThenStatement()).getStatements().getLast();
            var replace=compared(branch);
            var action=((BlockTree)branch.getThenStatement()).getStatements();
            check(action.size()==1 && action.getFirst() instanceof ExpressionStatementTree es && es.getExpression() instanceof MethodInvocationTree set
                    && key(set).equals("java.util.List#set(int,java.lang.Object)")
                    && set.getMethodSelect() instanceof MemberSelectTree member
                    && p.resolved(member.getExpression()).equals(p.resolved(list))
                    && set.getArguments().getLast() instanceof NewClassTree button
                    && p.resolved(button.getIdentifier()) instanceof TypeElement buttonType && p.subtype(buttonType,W+"ButtonWidget")
                    && p.resolved(below.getLeftOperand()).equals(p.resolved(replace.getLeftOperand()))
                    && !p.resolved(below.getRightOperand()).equals(p.resolved(replace.getRightOperand()))
                    && p.resolved(below.getRightOperand()).getEnclosingElement().equals(p.resolved(replace.getRightOperand()).getEnclosingElement()),
                    "unbound menu action");
            fallback(loop,row,anchor,branch,below,replace,list);
            // Mixin reconstructs locals from stack-map frames and can discard a
            // debug-LVT slot. Capture just the used native prefix; do not lower require.
            var tail=m.getParameters().subList(2,4);
            new TreeScanner<Void,Void>() {
                @Override public Void visitIdentifier(IdentifierTree id,Void v) {
                    check(tail.stream().noneMatch(parameter->p.resolved(parameter).equals(p.resolved(id))),
                            "menu callback uses additional LVT locals");
                    return super.visitIdentifier(id,v);
                }
            }.scan(m.getBody(),null);
            var args=m.getParameters();
            int pos=p.end(args.get(1)), end=p.end(args.getLast());
            check(p.text.substring(pos,end).matches("[a-zA-Z0-9_$.,\\s]+"),"menu callback suffix");
            p.replace(pos,end,"","ui.capture-grid-prefix",m,key(m).replace(","+GRID+".Adder,"+TEXT+")",")"));
            String style=raw(below.getLeftOperand());
            String method=raw(marker.getMethodSelect());
            String keep=raw(below.getRightOperand());
            String base=raw(replace.getRightOperand());
            String indent=p.indent(p.start(loop));
            String nl=(p.text.contains("\r\n")?"\r\n":"\n")+indent;
            String plan=String.join(nl,
                    "boolean porter$useLinks = false;",
                    "if (this.client.player != null && !this.client.player.networkHandler.getServerLinks().isEmpty()) {",
                    "    int porter$bugs = 0, porter$feedback = 0, porter$servers = 0;",
                    "    for ("+W+"Widget porter$item : "+raw(list)+") {",
                    "        if ("+method+"(porter$item, \"menu.reportBugs\")) porter$bugs++;",
                    "        if ("+method+"(porter$item, \"menu.feedback\")) porter$feedback++;",
                    "        if ("+method+"(porter$item, \"menu.server_links\")) porter$servers++;",
                    "    }",
                    "    porter$useLinks = porter$bugs == 0 && porter$feedback == 1 && porter$servers == 1;",
                    "    if (porter$useLinks && "+style+" == "+base+") "+style+" = "+keep+";",
                    "}","");
            int where=p.start(loop);
            edit(where,where,plan,"preserve-server-links",loop,plan.indexOf("this.client.player.networkHandler"),LINKS+"#isEmpty()");
            String alt=" || (porter$useLinks && "+method+"("+raw(marker.getArguments().getFirst())+", \"menu.server_links\"))";
            edit(p.end(marker),p.end(marker),alt,"link-anchor",marker,alt.indexOf(method),key(marker));
            features.add("menu");
        }
    }

    static void verify(Path game,boolean next) throws IOException {
        try (var jar=new JarFile(game.toFile(),false)) {
            ListProjection.pin(jar,"gui/widget/TextFieldWidget",next ? "3408c3654bbc63c7fd79234f1a21739d5249cb495ef8c4f92f17945e9f486976"
                    : "84d054e46312277c0a7b8c3c037b28d74320bc2f980cba29e6c424336a305040");
            ListProjection.pin(jar,"gui/widget/TexturedButtonWidget",next ? "c85c0348f77cef26d3f1aec3aac116ec2317f315186a6d3b894060378e46d131"
                    : "fe805380243345a647b9390e715f58d69208731010ce50b7720223e354c0988b");
            ListProjection.pin(jar,"gui/widget/ButtonWidget",next ? "a25aa7fbde10c83a5e942af1b20b334d46b4f0be7b5994f0b16ed24d265ca357"
                    : "225a958cf96a53c49a6f9f4db766c2a846652a895f4b6760e09211fcbf76be05");
            ListProjection.pin(jar,"gui/widget/PressableWidget",next ? "0400410ebac52b0512d89de64a1480ba28eeafdc2c567ea017f58e39c89f2ebd"
                    : "a006c3af750582f998ba9871155f6b15804b7703a73f1991439605ce72b304d0");
            ListProjection.pin(jar,"gui/DrawContext",next ? "56d96af5f4a9e00799169ff0826799727440f367b692b8a824d8a46238d9dfcc"
                    : "b91560e6f63b97902d3227bf4d09b83409800e2f2cc0ff87dd712af3cb2eb8e6");
            ListProjection.pin(jar,"gui/screen/GameMenuScreen",next ? "5508beea692bf5a7720fcb6d4df3a1ef0d59d4858d10760581d775509b4d61f7"
                    : "9ed57227ab3597e95bf7cab5a235123bd33bd066048ae506f00fc02227b98676");
            ListProjection.pin(jar,"gui/screen/TitleScreen",next ? "ec95e7d987d71fb1c073ef957aa7072370286d3cd3c0e723a39d7f80671e81ed"
                    : "162ebfc32ced3971995d36691cbc844e19320fe840ef803cc1e69f989544dd3f");
            ListProjection.pin(jar,"gui/screen/option/GameOptionsScreen",next ? "0465bb90fcc91ccab7ad243e7c03304ce91c5f71a9e6dbbc777190cacb290f7e"
                    : "f4acdb1afa1685d4fb4038d673aaeaac51bc737dc7aef9650dca172680e51260");
            ListProjection.pin(jar,"gui/widget/ElementListWidget",next ? "a4ca01b5dd395caab6c16825224e0e92bee882f43ea8e97f9a0743b64634fde0"
                    : "dfedf81db3dcc92f3a7c59cc821d2c57459e251e594214fb3eef04237aa13c6f");
            ListProjection.pin(jar,"gui/widget/GridWidget",next ? "65e6c357c4abaadff054658a407c8579c5a0724080b79f47c98b612a32d81297"
                    : "76d1806ee0bb6fcde328dd31ad81b28f023d5a121ea392386ee21b7b0b2b5826");
            ListProjection.pin(jar,"gui/widget/OptionListWidget",next ? "2dc5fedc9db198da58967771fd013972b3d8325c40ceeb99d4c3d3b702f84bae"
                    : "cf9417c231eca5d7a84fd4c575ef02435c296f4fd2f922f4650c879a2f9dc098");
            ListProjection.pin(jar,"gui/widget/OptionListWidget$WidgetEntry",next ? "4520db24395467883c76e9545677f2bf7b624af583f5285851d0a6dfb91ef550"
                    : "63c0ba7e80dd36525142fecabafb8b50aba4cd7e6848d4464b1bbef22cb5ce9d");
            ListProjection.pin(jar,"toast/SystemToast",next ? "849ae60d7e725207c24f17a2d3521d91992e06fda086ff5589f89bec1f2c52d3"
                    : "4ca3e37905f1b18739fbe363889efddad480a8c6c5ce3e0aab6c3077eeb51e23");
            ListProjection.pin(jar,"toast/SystemToast$Type",next ? "26ac242f0d30dc65c7e4014d2d49ee8953e4adc734d90a4ae7e000d1fc9f7c25"
                    : "06e08acd852e54f2521323d63d7ee7c8d3152dc07e12d52ac31e56af40d85e8f");
            if (next) ListProjection.pin(jar,"gui/screen/ButtonTextures","f1a4cd55e4bbbcc3daaf6db08b5121fa0f08e665b5e8444f28d2a5e80e1d6b1b");
            if (next) ListProjection.pin(jar,"gui/tooltip/TooltipState","ec3ea0aeb759b610d40bd028900bb58d0883c2c2c144b3a73736a05565a42d12");
            if (next) ListProjection.pin(jar,"gui/widget/ThreePartsLayoutWidget","374970ef7f34fb3ee1b0d6ba38d85f562e9740f9a49f08266cd7c291214ca684");
            if (next) ListProjection.pin(jar,"util/BufferAllocator","f453fc2930da486f37f1dae6fd031b77cae2b6adaac985cd9d95ad1371b8e931");
        }
    }
    static List<String> files(Path base,Path list) throws IOException {
        var files=Files.readAllLines(list);
        check(!files.isEmpty() && files.size()<=4096 && files.size()==new HashSet<>(files).size(),"paths");
        for (String name:files) {
            var path=base.resolve(name);
            check(name.matches("src/main/java/(?:[a-zA-Z_$][a-zA-Z0-9_$]*/)+[a-zA-Z_$][a-zA-Z0-9_$]*\\.java")
                    && path.equals(path.toRealPath()) && Files.size(path)<=2_000_000,"invalid Java path");
        }
        return files;
    }

    public static void main(String[] args) throws IOException {
        check(args.length==12,"source, files, SDK pair, classpath pair, draft, overlay, helper source and paths, names");
        Path base=Path.of(args[0]).toRealPath(), support=Path.of(args[8]).toRealPath();
        Path output=Path.of(args[6]).toAbsolutePath().normalize();
        check(!Files.exists(output,LinkOption.NOFOLLOW_LINKS) && !output.startsWith(base) && !output.startsWith(support)
                && output.getParent().toRealPath().equals(output.getParent()),"fresh private draft");
        var paths=new ArrayList<>(files(base,Path.of(args[1])));
        var additions=files(support,Path.of(args[9]));
        for (int i=2;i<=3;i++) {
            String prefix=i==2?"":Path.of(args[7]).toRealPath()+java.io.File.pathSeparator;
            check(args[i+2].startsWith(prefix+args[i]+java.io.File.pathSeparator),"game path");
            ListProjection.verify(Path.of(args[i]),i==3);
            verify(Path.of(args[i]),i==3);
        }
        for (int i=10;i<=11;i++) check(args[i].matches("[a-zA-Z_][a-zA-Z0-9_]*(?:\\.[a-zA-Z_][a-zA-Z0-9_]*)+"),"bad namespace");
        var rules=new WidgetProjection(args[10],args[11]);
        var evidence=new ListProjection.Evidence(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
        var draft=ListProjection.run(base,paths,args[4],evidence,null,rules);
        check(draft.size()==paths.size(),"incomplete input");
        check(!rules.features.isEmpty(),"no supported UI contract");
        boolean forwarded=evidence.sites().stream().anyMatch(s->s.rule().equals("quad.ended-callback"));
        boolean nativeRender=evidence.sites().stream().anyMatch(s->s.rule().equals("ui.render-override"));
        check(forwarded && nativeRender && rules.features.contains("custom-list"),
                "custom render/dispatch pair required for both access flags");
        Set<String> requested=new TreeSet<>(List.of("PorterGuard","PorterBuilderAccess",
                "PorterTessellatorAccess","PorterAllocatorAccess"));
        for (String use:rules.features) switch(use) {
            case "custom-list", "menu" -> { /* Structural edits only. */ }
            case "options" -> requested.addAll(List.of("PorterOptions","PorterDraw"));
            case "stock-list","trial","error","background","tile" -> requested.add("PorterDraw");
            case "uv" -> requested.add("PorterLegacyButton");
            case "credit" -> requested.add("PorterCopyrightAccess");
            case "tick" -> requested.addAll(List.of("PorterTimedInput","PorterTickClock","PorterInputTime"));
            case "toast" -> requested.add("PorterToast");
            default -> throw new IllegalArgumentException("unregistered UI rule");
        }
        var used=new TreeSet<String>();
        for (String file:additions) {
            String symbol=Path.of(file).getFileName().toString().replace(".java","");
            if (!requested.contains(symbol)) continue;
            check(used.add(symbol),"duplicate UI dependency");
            check(!draft.containsKey(file),"helper collision");
            draft.put(file,Files.readString(support.resolve(file)));
            paths.add(file);
        }
        check(requested.equals(used),"missing UI support");
        Files.createDirectory(output);
        for (var entry:draft.entrySet()) {
            var dest=output.resolve(entry.getKey());
            Files.createDirectories(dest.getParent());
            Files.writeString(dest,entry.getValue(),StandardOpenOption.CREATE_NEW);
        }
        ListProjection.run(output,paths,args[5],evidence,draft,null);
        System.out.println(new Gson().toJson(Map.of("features",rules.features,"support",used,"bindings",evidence)));
    }
}
