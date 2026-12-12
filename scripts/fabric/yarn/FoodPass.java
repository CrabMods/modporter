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
 * Join an item-food facade and its public two-number value object. A native
 * component stores a final saturation amount, not the old builder's multiplier.
 * Never derive caller intent from a project ID, field name or sample output.
 */
public final class FoodPass {
    private FoodPass() {}

    static final String STACK = "net.minecraft.item.ItemStack";
    static final String ITEM = "net.minecraft.item.Item";
    static final String PLAYER = "net.minecraft.entity.player.PlayerEntity";
    static final String OLD = "net.minecraft.item.FoodComponent";
    static final String FOOD = "net.minecraft.component.type.FoodComponent";
    static final String EFFECT = "net.minecraft.entity.effect.StatusEffectInstance";
    static final String EFFECTS = "net.minecraft.entity.effect.StatusEffects";
    static final String SINGLE = "net.minecraft.entity.effect.StatusEffect";
    static final String PAIR = "com.mojang.datafixers.util.Pair";
    static final String HOLDER = "net.minecraft.component.ComponentHolder";
    static final String TYPE = "net.minecraft.component.ComponentType";
    static final String MAP = "net.minecraft.component.ComponentMap";
    static final String FOOD_KEY = "net.minecraft.component.DataComponentTypes.FOOD";
    static final String REGISTRY = "net.minecraft.registry.entry.RegistryEntry";
    static final String PREFIX = "modPorterFood";
    static final String FACTORY = PREFIX+"FromAbsolute";
    static final String COMPONENT = PREFIX+"FromComponent";
    static final String POLICY = "fabric.yarn-food-component-values.v1";
    static final Set<Modifier> STATIC = Set.of(Modifier.PUBLIC,Modifier.STATIC);
    static final String ONE = "("+STACK+")";
    static final String TWO = "("+STACK+","+PLAYER+")";
    static final String TUPLE = "(int,float)";

    record Site(String path, long line, int start, int end, String role, String symbol) {}
    record Edit(Site site, String replacement) {}
    record Method(Scan scan, MethodTree tree, ExecutableElement element) {
        String key() { return scan.key(element); }
        String owner() { return scan.name(element.getEnclosingElement()); }
        String args() { return scan.args(element); }
        String result() { return element.getReturnType().toString(); }
        List<? extends StatementTree> body() { return tree.getBody().getStatements(); }
        VariableElement param(int i) { return element.getParameters().get(i); }
        String id(int i) { return param(i).getSimpleName().toString(); }
    }
    record Occurrence(Method method, MethodInvocationTree call) {}
    record Use(String path, long line, String caller, String callee) {}
    record Report(String intent, List<Site> sites, List<YarnPass.Problem> targetErrors) {}

    static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        Unsupported(String why) { super("unsupported component projection: "+why); }
    }

    static void need(boolean ok, String why) {
        if (!ok) throw new Unsupported(why);
    }

    static <T> T only(List<T> items, String what) {
        need(items.size()==1,"expected a unique "+what);
        return items.getFirst();
    }

    static final class Graph {
        final Set<String> names=new HashSet<>();
        final Map<String,Scan> classes=new HashMap<>();
        final List<Method> methods=new ArrayList<>();
        final Map<String,List<Occurrence>> calls=new HashMap<>();
        final List<Site> sites=new ArrayList<>();
        final List<Use> callers=new ArrayList<>();
        final List<YarnPass.Problem> errors=new ArrayList<>();
        final Map<String,Integer> expected=new TreeMap<>();
        final SortedMap<String,String> files=new TreeMap<>();
        Method base, modified, ctor, increment;
        Scan facade, value;
        String valueType;
        String dynamicHunger, dynamicMultiplier;
        int effects;
        final Set<Tree> ownedQueries=Collections.newSetFromMap(new IdentityHashMap<>());

        List<Occurrence> calls(String key) { return calls.getOrDefault(key,List.of()); }
        List<Method> in(String owner) { return methods.stream().filter(m -> m.owner().equals(owner)).toList(); }
        void expect(String key) { expected.merge(key,1,Integer::sum); }
        void expect(String key,int count) { expected.merge(key,count,Integer::sum); }

        void connect() {
            base=only(calls(OLD+"#getSaturationModifier()"),"legacy multiplier read").method();
            facade=base.scan();
            valueType=base.result();
            value=classes.get(valueType);
            need(base.args().equals(ONE) && base.element().getModifiers().equals(STATIC)
                    && value!=null && value!=facade && !valueType.startsWith("net.minecraft."),
                    "two separate, application-owned roles");
            for (var scan:List.of(facade,value)) {
                need(scan.unit.getTypeDecls().size()==1 && !scan.text.contains(PREFIX)
                        && scan.unit.getTypeDecls().getFirst() instanceof ClassTree,
                        "ambiguous/generated owner");
                var cls=(ClassTree)scan.unit.getTypeDecls().getFirst();
                need(cls.getKind()==Tree.Kind.CLASS && cls.getTypeParameters().isEmpty()
                        && cls.getModifiers().getAnnotations().isEmpty() && cls.getExtendsClause()==null
                        && cls.getImplementsClause().isEmpty(),"inherited, generic or decorated value graph");
                files.put(scan.path,YarnContract.sha(scan.text.getBytes(StandardCharsets.UTF_8)));
            }
            need(names.stream().noneMatch(n->n.startsWith("net.minecraft.")
                    || n.startsWith("com.mojang.datafixers.")), "project masks a game API");
            ctor=only(in(valueType).stream().filter(m -> m.element().getKind()==ElementKind.CONSTRUCTOR).toList(),
                    "value constructor");
            increment=only(in(valueType).stream().filter(m -> m.element().getModifiers().equals(Set.of(Modifier.PUBLIC))
                    && m.result().equals("float") && m.args().equals("()")).toList(),"absolute amount getter");
            modified=only(calls(base.key()).stream().map(Occurrence::method)
                    .filter(m -> m.owner().equals(base.owner()) && m.result().equals(valueType)
                            && m.args().equals(TWO)).toList(),"dynamic fallback");
            value.valueObject(ctor,increment);
            facade.defaults(base);
            facade.dynamic(modified);
            for (var occurrence:calls(ITEM+"#isFood()")) {
                need(occurrence.method().scan()==facade,"separate food predicate");
                facade.edible(occurrence.method(),occurrence.call());
            }
            for (var occurrence:calls(OLD+"#isAlwaysEdible()")) {
                need(occurrence.method().scan()==facade,"separate consumption policy");
                facade.consume(occurrence.method(),occurrence.call());
            }
            for (var occurrence:calls(OLD+"#getStatusEffects()")) {
                need(occurrence.method().scan()==facade,"separate effect consumer");
                facade.effects(occurrence.method(),occurrence.call());
                effects++;
            }
            for (var read:calls(ITEM+"#getFoodComponent()")) {
                need(ownedQueries.contains(read.call()),"detached food lookup");
            }
            need(!calls(ITEM+"#isFood()").isEmpty() && !calls(OLD+"#isAlwaysEdible()").isEmpty()
                    && calls(OLD+"#getHunger()").size()==1,"unclosed food query family");
            facade.importType();
            expect(valueType+"#"+FACTORY+TUPLE);
            expect(valueType+"#<init>(int,float,float)");
            expect(valueType+"#<init>(int,float)",2); // dynamic and missing
            expect(base.owner()+"#"+COMPONENT+"("+FOOD+")",2);
            expect(FOOD+"#nutrition()");
            expect(FOOD+"#saturation()");
            expect(ITEM+"#getComponents()");
            expect(MAP+"#get("+TYPE+")");
            int effective=1+calls(ITEM+"#isFood()").size()+calls(OLD+"#isAlwaysEdible()").size()+effects;
            expect(HOLDER+"#get("+TYPE+")",effective);
            expect(FOOD_KEY,effective+1);
            expect(FOOD+"#canAlwaysEat()",calls(OLD+"#isAlwaysEdible()").size());
            if (effects!=0) {
                expect(FOOD+"#effects()",effects);
                expect(FOOD+".StatusEffectEntry#effect()",effects);
            }
            expect(dynamicHunger);
            expect(dynamicMultiplier);
            for (var entry:List.of(base,modified,increment)) {
                for (var use:calls(entry.key())) {
                    Method caller=use.method();
                    callers.add(new Use(caller.scan().path,caller.scan().line(caller.scan().start(use.call())),
                            caller.key(),entry.key()));
                }
            }
            callers.sort(Comparator.comparing(Use::path).thenComparingLong(Use::line).thenComparing(Use::callee));
            sites.sort(Comparator.comparing(Site::path).thenComparingInt(Site::start).thenComparingInt(Site::end));
        }

        String intent(String basis) {
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("schema",1);
            row.put("rule",POLICY);
            row.put("basis_sha256",basis);
            row.put("application_sources",files);
            row.put("prototype",base.key());
            row.put("effective",modified.key());
            row.put("public_constructor",ctor.key());
            row.put("increment",increment.key());
            row.put("dynamic_first",List.of(dynamicHunger,dynamicMultiplier));
            row.put("sites",sites);
            row.put("source_callers",callers);
            row.put("policy",List.of(
                    "Default values: item prototype FOOD. Eligibility, effects and effective fallback: stack FOOD, including additions/removals.",
                    "Keep the dynamic branch, its priority, caller event order and replacement semantics.",
                    "For component-backed results return exact native absolute saturation, including nonzero increments with zero nutrition.",
                    "Legacy multiplier = saturation / (2f * nutrition), or 0f at zero. It can be inexact and is not the source of the returned increment.",
                    "Keep the old public constructor, fields, equals and hashCode. Two equal public pairs may now have different exact increments.",
                    "Do not change rendering gates, probabilities, health estimation, HUD visibility, or other event policy."));
            row.put("alternative","Hold: the old multiplier alone cannot represent every native saturation value.");
            return new Gson().toJson(row)+"\n";
        }
    }

    static final class Scan extends YarnPass.Visit {
        final Graph graph;
        final List<Edit> edits=new ArrayList<>();
        Method current;

        Scan(JavacTask task,CompilationUnitTree unit,String path,Graph graph) throws IOException {
            super(task,unit,path);
            this.graph=graph;
        }
        @Override public Void visitClass(ClassTree t, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof TypeElement type) {
                String fqn=name(type);
                graph.names.add(fqn);
                if (type.getNestingKind()==NestingKind.TOP_LEVEL) graph.classes.put(fqn,this);
            }
            return super.visitClass(t,unused);
        }
        @Override public Void visitMethod(MethodTree t, Void unused) {
            Method outer=current;
            current=null;
            if (t.getBody()!=null && trees.getElement(getCurrentPath()) instanceof ExecutableElement method) {
                current=new Method(this,t,method);
                graph.methods.add(current);
            }
            try { return super.visitMethod(t,unused); }
            finally { current=outer; }
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                String k=key(m);
                if (current==null) {
                    need(!k.startsWith(OLD+"#") && !k.equals(ITEM+"#getFoodComponent()")
                            && !k.equals(ITEM+"#isFood()"),"initializer queries");
                } else graph.calls.computeIfAbsent(k,x -> new ArrayList<>()).add(new Occurrence(current,t));
            }
            return super.visitMethodInvocation(t,unused);
        }
        @Override public Void visitMemberReference(MemberReferenceTree t,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                String k=key(m);
                need(!k.startsWith(OLD+"#") && !k.equals(ITEM+"#getFoodComponent()")
                        && !k.equals(ITEM+"#isFood()"),"functional reference");
            }
            return super.visitMemberReference(t,unused);
        }

        void edit(int a,int b,String replacement,String role,String symbol) {
            need(a>=0 && a<=b && b<=text.length(),"unlocated food edit");
            String before=text.substring(a,b);
            need(!before.contains("//") && !before.contains("/*") && !before.contains("@")
                    && !before.equals(replacement),"annotated or empty food edit");
            Site site=new Site(path,line(a),a,b,role,symbol);
            graph.sites.add(site);
            edits.add(new Edit(site,replacement));
        }
        void edit(Tree t,String replacement,String role,String symbol) {
            edit(start(t),end(t),replacement,role,symbol);
        }
        void insert(int at,String replacement,String role,String symbol) {
            edit(at,at,replacement,role,symbol);
        }
        String apply() {
            edits.sort(Comparator.comparingInt((Edit e)->e.site().start()).thenComparingInt(e->e.site().end()));
            int cursor=0;
            StringBuilder result=new StringBuilder();
            for (Edit e:edits) {
                need(cursor<=e.site().start(),"overlapping food edits");
                result.append(text,cursor,e.site().start()).append(e.replacement());
                cursor=e.site().end();
            }
            return result.append(text,cursor,text.length()).toString();
        }

        boolean same(Tree t,Element e) {
            return t instanceof IdentifierTree && e.equals(resolved(t));
        }
        boolean call(Tree t,String method) {
            return t instanceof MethodInvocationTree && resolved(t) instanceof ExecutableElement m
                    && key(m).equals(method);
        }
        ExpressionTree receiver(Tree t,String method) {
            if (call(t,method) && ((MethodInvocationTree)t).getMethodSelect() instanceof MemberSelectTree sel
                    && ((MethodInvocationTree)t).getTypeArguments().isEmpty()) return sel.getExpression();
            throw new Unsupported("expected receiver of "+method);
        }
        void fromStack(Tree expr,VariableElement stack) {
            need(stack.asType().toString().equals(STACK) && same(receiver(expr,STACK+"#getItem()"),stack),
                    "expected plain stack.getItem()");
        }
        void lookup(Tree expr,VariableElement stack) {
            fromStack(receiver(expr,ITEM+"#getFoodComponent()"),stack);
            graph.ownedQueries.add(expr);
        }
        VariableElement variable(Tree t) {
            if (resolved(t) instanceof VariableElement v) return v;
            throw new Unsupported("unresolved food variable");
        }
        void constructor(Tree ret,VariableTree hunger,VariableTree multiplier) {
            if (!(ret instanceof ReturnTree r) || !(r.getExpression() instanceof NewClassTree n)
                    || !graph.ctor.element().equals(resolved(n)) || n.getClassBody()!=null
                    || n.getEnclosingExpression()!=null || n.getArguments().size()!=2
                    || !same(n.getArguments().getFirst(),variable(hunger))
                    || !same(n.getArguments().getLast(),variable(multiplier))) {
                throw new Unsupported("legacy constructor return");
            }
        }
        VariableElement field(StatementTree stmt,VariableElement arg) {
            if (!(stmt instanceof ExpressionStatementTree step) || !(step.getExpression() instanceof AssignmentTree set)
                    || !(set.getVariable() instanceof MemberSelectTree lhs) || !raw(lhs.getExpression()).equals("this")
                    || !same(set.getExpression(),arg)) throw new Unsupported("constructor must only store parameters");
            var field=variable(lhs);
            need(field.getKind()==ElementKind.FIELD && field.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.FINAL))
                    && field.asType().getKind()==arg.asType().getKind() && field.getAnnotationMirrors().isEmpty(),
                    "field must be public final and unchanged");
            return field;
        }
        void valueObject(Method ctor,Method amount) {
            var cls=(ClassTree)unit.getTypeDecls().getFirst();
            var c=ctor.body();
            // Every field must be plain data; annotations or initializers can
            // carry behavior outside the legacy constructor.
            for (var member:cls.getMembers()) {
                if (member instanceof VariableTree v) need(v.getInitializer()==null,"value field initializer");
                else need(member instanceof MethodTree,"non-method value member");
            }
            need(ctor.args().equals(TUPLE) && c.size()==3 && end(c.getFirst())==-1
                    && ctor.element().getModifiers().equals(Set.of(Modifier.PUBLIC))
                    && ctor.tree().getThrows().isEmpty() && ctor.tree().getTypeParameters().isEmpty()
                    && cls.getMembers().size()==6 && graph.in(ctor.owner()).size()==4,
                    "expected plain value constructor, amount and two equality methods");
            var nutrition=field(c.get(1),ctor.param(0));
            var multiplier=field(c.get(2),ctor.param(1));
            need(graph.in(ctor.owner()).stream().anyMatch(m -> m.key().equals(ctor.owner()+"#equals(java.lang.Object)"))
                    && graph.in(ctor.owner()).stream().anyMatch(m -> m.key().equals(ctor.owner()+"#hashCode()")),
                    "retain author equality and hash code");
            if (amount.body().size()!=1 || !(amount.body().getFirst() instanceof ReturnTree ret)
                    || !(ret.getExpression() instanceof BinaryTree twice) || twice.getKind()!=Tree.Kind.MULTIPLY
                    || !(twice.getRightOperand() instanceof LiteralTree two) || !Float.valueOf(2f).equals(two.getValue())
                    || !(twice.getLeftOperand() instanceof BinaryTree times) || times.getKind()!=Tree.Kind.MULTIPLY
                    || !same(times.getLeftOperand(),nutrition) || !same(times.getRightOperand(),multiplier)) {
                throw new Unsupported("amount must multiply nutrition by legacy multiplier then two");
            }
            String simple=cls.getSimpleName().toString();
            String a=nutrition.getSimpleName().toString(), b=multiplier.getSimpleName().toString();
            String exact=PREFIX+"Exact";
            insert(end(c.get(2)),"\n\t\tthis."+exact+" = 0f;\n\t\tthis."+exact+"Present = false;","legacy-constructor",ctor.key());
            insert(start(ret),"if (this."+exact+"Present) return this."+exact+";\n\t\t",
                    "absolute-priority",amount.key());
            String addition="""

                    // Native saturation is an amount. The old two-field API still
                    // defines equality; the compatibility multiplier may be inexact.
                    private final float %1$s;
                    private final boolean %1$sPresent;

                    private %2$s(int n, float multiplier, float amount) {
                        this.%3$s = n;
                        this.%4$s = multiplier;
                        this.%1$s = amount;
                        this.%1$sPresent = true;
                    }

                    public static %2$s %5$s(int n, float amount) {
                        return new %2$s(n, n == 0 ? 0f : amount / (2f * n), amount);
                    }
                """.formatted(exact,simple,a,b,FACTORY);
            insert(end(cls)-1,addition,"native-value-factory",ctor.owner()+"#"+FACTORY+TUPLE);
        }

        void importType() {
            var matches=unit.getImports().stream()
                    .filter(i -> i.getQualifiedIdentifier().toString().equals(OLD)).toList();
            var imp=only(matches,"literal component import");
            edit(imp.getQualifiedIdentifier(),FOOD,"component-owner",FOOD);
        }
        void select(Tree expression,VariableElement component,String method) {
            if (!(expression instanceof ConditionalExpressionTree branch)
                    || !(branch.getCondition() instanceof BinaryTree cmp) || cmp.getKind()!=Tree.Kind.NOT_EQUAL_TO
                    || !same(cmp.getLeftOperand(),component) || cmp.getRightOperand().getKind()!=Tree.Kind.NULL_LITERAL
                    || !same(receiver(branch.getTrueExpression(),OLD+"#"+method+"()"),component)
                    || !(branch.getFalseExpression() instanceof LiteralTree n) || !Integer.valueOf(0).equals(n.getValue()))
                throw new Unsupported("component fallback must be numeric zero");
        }
        void defaults(Method method) {
            var body=method.body();
            if (body.size()!=4 || !(body.get(0) instanceof VariableTree read)
                    || !variable(read).asType().toString().equals(OLD) || !(body.get(1) instanceof VariableTree hunger)
                    || !(body.get(2) instanceof VariableTree multiplier)) throw new Unsupported("legacy defaults");
            lookup(read.getInitializer(),method.param(0));
            select(hunger.getInitializer(),variable(read),"getHunger");
            select(multiplier.getInitializer(),variable(read),"getSaturationModifier");
            constructor(body.get(3),hunger,multiplier);
            String type=graph.valueType;
            edit(start(read),end(body.get(3)),"return "+COMPONENT+"("+method.id(0)+".getItem().getComponents().get("
                    +FOOD_KEY+"));","default-prototype",method.key());
            String reader="""

                    private static %1$s %2$s(%3$s food) {
                        return food == null ? new %1$s(0, 0f)
                                : %1$s.%4$s(food.nutrition(), food.saturation());
                    }
                """.formatted(type,COMPONENT,FOOD,FACTORY);
            insert(end(method.tree()),reader,"component-value-reader",method.owner()+"#"+COMPONENT+"("+FOOD+")");
        }

        String dynamicField(VariableTree declaration,VariableElement receiver,Method method,TypeKind kind) {
            if (!(declaration.getInitializer() instanceof MethodInvocationTree t)
                    || !(t.getMethodSelect() instanceof MemberSelectTree access)
                    || !same(access.getExpression(),receiver)
                    || !(resolved(t) instanceof ExecutableElement invoke) || !args(invoke).equals(TWO)
                    || invoke.getReturnType().getKind()!=kind || invoke.getModifiers().contains(Modifier.STATIC)
                    || !same(t.getArguments().getFirst(),method.param(0))
                    || !same(t.getArguments().getLast(),method.param(1))) {
                throw new Unsupported("dynamic value source");
            }
            return key(invoke);
        }
        void dynamic(Method method) {
            var body=method.body();
            if (body.size()!=2 || !method.element().getModifiers().equals(STATIC)
                    || !(body.getFirst() instanceof IfTree branch) || branch.getElseStatement()!=null
                    || !(branch.getCondition() instanceof ParenthesizedTree parens)
                    || !(parens.getExpression() instanceof InstanceOfTree test) || test.getPattern()!=null
                    || !(branch.getThenStatement() instanceof BlockTree then) || then.getStatements().size()!=4
                    || !(then.getStatements().get(0) instanceof VariableTree dynamic)
                    || !(dynamic.getInitializer() instanceof TypeCastTree cast)
                    || !(resolved(test.getType()) instanceof TypeElement type) || type.getKind()!=ElementKind.INTERFACE
                    || !type.equals(resolved(cast.getType()))
                    || !(then.getStatements().get(1) instanceof VariableTree hunger)
                    || !(then.getStatements().get(2) instanceof VariableTree multiplier)
                    || !(body.getLast() instanceof ReturnTree ret)
                    || !(ret.getExpression() instanceof MethodInvocationTree call)
                    || !(call.getMethodSelect() instanceof IdentifierTree)
                    || !graph.base.element().equals(resolved(call))
                    || !same(call.getArguments().getFirst(),method.param(0))) {
                throw new Unsupported("dynamic branch must precede the default fallback");
            }
            fromStack(test.getExpression(),method.param(0));
            fromStack(cast.getExpression(),method.param(0));
            graph.dynamicHunger=dynamicField(hunger,variable(dynamic),method,TypeKind.INT);
            graph.dynamicMultiplier=dynamicField(multiplier,variable(dynamic),method,TypeKind.FLOAT);
            constructor(then.getStatements().getLast(),hunger,multiplier);
            edit(call,COMPONENT+"("+method.id(0)+".get("+FOOD_KEY+"))","effective-stack",method.key());
        }
        void edible(Method method,MethodInvocationTree call) {
            need(method.args().equals(ONE) && method.result().equals("boolean")
                    && ((TreePath.getPath(unit,call).getParentPath().getLeaf()) instanceof ReturnTree),
                    "not a food test");
            fromStack(receiver(call,ITEM+"#isFood()"),method.param(0));
            edit(call,"("+method.id(0)+".get("+FOOD_KEY+") != null)","edible-stack",method.key());
        }
        void consume(Method method,MethodInvocationTree call) {
            var holder=receiver(call,OLD+"#isAlwaysEdible()");
            var decl=trees.getTree(variable(holder));
            if (!method.args().equals(TWO) || !method.result().equals("boolean")
                    || !(holder instanceof IdentifierTree) || !(decl instanceof VariableTree local)
                    || variable(local).getKind()!=ElementKind.LOCAL_VARIABLE
                    || !(TreePath.getPath(unit,call).getParentPath().getLeaf() instanceof MethodInvocationTree test)
                    || !call(test,PLAYER+"#canConsume(boolean)")) throw new Unsupported("eating policy");
            lookup(local.getInitializer(),method.param(0));
            edit(local.getInitializer(),method.id(0)+".get("+FOOD_KEY+")","consume-stack",method.key());
            edit(call,raw(holder)+".canAlwaysEat()","always-edible",FOOD+"#canAlwaysEat()");
        }

        void effects(Method method,MethodInvocationTree call) {
            var stack=method.param(0);
            lookup(receiver(call,OLD+"#getStatusEffects()"),stack);
            if (!(TreePath.getPath(unit,call).getParentPath().getLeaf() instanceof EnhancedForLoopTree loop)
                    || !(loop.getStatement() instanceof BlockTree body)
                    || !variable(loop.getVariable()).asType().toString().equals(PAIR+"<"+EFFECT+",java.lang.Float>")
                    || !loop.getVariable().getModifiers().getAnnotations().isEmpty()
                    || body.getStatements().isEmpty()) throw new Unsupported("effect iteration");
            var token=variable(loop.getVariable());
            String name=token.getSimpleName().toString();
            edit(loop.getVariable().getType(),FOOD+".StatusEffectEntry","typed-effect",FOOD+".StatusEffectEntry");
            edit(call,method.id(0)+".get("+FOOD_KEY+").effects()","stack-effects",FOOD+"#effects()");
            String sample=PREFIX+"Effect";
            insert(start(body)+1,"\n\t\t\t"+EFFECT+" "+sample+" = "+name+".effect();",
                    "snapshot-effect",FOOD+".StatusEffectEntry#effect()");
            // effect() creates a copy. Evaluate once per entry. Reject storage,
            // secondary pair access or replacement of the author callback.
            class ReadEffect extends TreeScanner<Void,Void> {
                final Set<Element> snapshots=new HashSet<>();
                int used;
                @Override public Void visitIdentifier(IdentifierTree t,Void unused) {
                    Element e=resolved(t);
                    need(!token.equals(e),"effect pair escapes or probability is consumed");
                    if (snapshots.contains(e)) {
                        var parent=TreePath.getPath(unit,t).getParentPath();
                        if (parent.getLeaf() instanceof BinaryTree cmp && cmp.getKind()==Tree.Kind.NOT_EQUAL_TO
                                && cmp.getRightOperand().getKind()==Tree.Kind.NULL_LITERAL) return null;
                        checkAccess(t);
                    }
                    return null;
                }
                void checkAccess(Tree t) {
                    var parent=TreePath.getPath(unit,t).getParentPath();
                    if (!(parent.getLeaf() instanceof MemberSelectTree select) || select.getExpression()!=t
                            || !(parent.getParentPath().getLeaf() instanceof MethodInvocationTree access)
                            || !(resolved(access) instanceof ExecutableElement method))
                        throw new Unsupported("mutable effect escapes");
                    String k=key(method);
                    need(k.equals(EFFECT+"#getEffectType()") || k.equals(EFFECT+"#getAmplifier()")
                            || k.equals(EFFECT+"#getDuration()"),"unsupported effect operation");
                    graph.expect(k);
                    if (!k.equals(EFFECT+"#getEffectType()")) return;
                    var caller=parent.getParentPath().getParentPath();
                    if (caller.getLeaf() instanceof MemberSelectTree category
                            && category.getExpression()==access
                            && call(caller.getParentPath().getLeaf(),SINGLE+"#getCategory()")) {
                        insert(end(access),".value()","unwrap-effect",REGISTRY+"#value()");
                        graph.expect(REGISTRY+"#value()");
                    } else if (caller.getLeaf() instanceof BinaryTree comparison) {
                        if (comparison.getKind()==Tree.Kind.NOT_EQUAL_TO
                                && comparison.getRightOperand().getKind()==Tree.Kind.NULL_LITERAL) return;
                        if (comparison.getKind()==Tree.Kind.EQUAL_TO && comparison.getLeftOperand()==access
                                && resolved(comparison.getRightOperand()) instanceof VariableElement constant
                                && Scan.this.name(constant.getEnclosingElement()).equals(EFFECTS)) {
                            // Identity of the effect itself, not wrapper identity.
                            // A direct RegistryEntry need not be the canonical reference.
                            String rhs=raw(comparison.getRightOperand());
                            need(access.getMethodSelect() instanceof MemberSelectTree selectType
                                    && selectType.getExpression() instanceof IdentifierTree,
                                    "effect comparison must use a stable local");
                            insert(start(access),"("+raw(access)+" != null && ","null-safe-effect",EFFECT+"#getEffectType()");
                            graph.expect(EFFECT+"#getEffectType()");
                            insert(end(access),".value()","unwrap-effect",REGISTRY+"#value()");
                            insert(end(comparison.getRightOperand()),".value())","unwrap-effect-constant",
                                    EFFECTS+"#"+constant.getSimpleName());
                            graph.expect(REGISTRY+"#value()",2);
                            need(!rhs.contains("/"),"decorated constant");
                            return;
                        }
                        throw new Unsupported("unsupported effect comparison");
                    } else throw new Unsupported("unknown effect type use");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused) {
                    if (call(t,PAIR+"#getFirst()") && same(receiver(t,PAIR+"#getFirst()"),token)) {
                        var parent=TreePath.getPath(unit,t).getParentPath().getLeaf();
                        if (parent instanceof VariableTree local && variable(local).getKind()==ElementKind.LOCAL_VARIABLE
                                && variable(local).asType().toString().equals(EFFECT)) snapshots.add(variable(local));
                        else if (!(parent instanceof BinaryTree cmp && cmp.getKind()==Tree.Kind.NOT_EQUAL_TO
                                && cmp.getRightOperand().getKind()==Tree.Kind.NULL_LITERAL)) checkAccess(t);
                        edit(t,sample,"effect-read",EFFECT);
                        used++;
                        return null;
                    }
                    return super.visitMethodInvocation(t,unused);
                }
            }
            var check=new ReadEffect();
            check.scan(body,null);
            need(check.used>0,"no supported effect read");
        }
    }

    static final class Target extends YarnPass.Visit {
        final Map<String,Integer> tally;
        Target(JavacTask task, CompilationUnitTree unit, String path, Map<String,Integer> tally) throws IOException {
            super(task,unit,path);
            this.tally=tally;
        }
        void hit() {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                tally.merge(key(m),1,Integer::sum);
            }
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
            hit();
            return super.visitMethodInvocation(call,unused);
        }
        @Override public Void visitNewClass(NewClassTree n,Void unused) {
            hit();
            return super.visitNewClass(n,unused);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof VariableElement v
                    && v.getKind()==ElementKind.FIELD && v.getModifiers().contains(Modifier.STATIC)) {
                tally.merge(name(v.getEnclosingElement())+"."+v.getSimpleName(),1,Integer::sum);
            }
            return super.visitMemberSelect(t,unused);
        }
    }
    static void sdk(Path old,Path fresh) throws IOException {
        try (var a=new JarFile(old.toFile(),false);var b=new JarFile(fresh.toFile(),false)) {
            PayloadPass.verifyClass(a,"net.minecraft.entity.player.HungerManager",
                    "62f2abe8a018af71ceda5b2cc27165a96fef18fb0788a040acc16440c4760a90");
            PayloadPass.verifyClass(a,"net.minecraft.item.Item",
                    "c7cc43478b2f40d0beeecd8d450b320762d0d61e3c9bfdabe03753f784a0987c");
            PayloadPass.verifyClass(a,"net.minecraft.item.ItemStack",
                    "37bd264f1dee80a471d58f6e50721c312748dfb4dd68b3a5c82df05a395c7f9d");
            PayloadPass.verifyClass(a,"net.minecraft.item.FoodComponent",
                    "ece26b55946295b853e5c09039b26565a5e201ec50b4950eb1fbbd18e3b6071d");
            PayloadPass.verifyClass(a,"net.minecraft.entity.effect.StatusEffectInstance",
                    "67b056b0009eea0acb2422a5692b1709f6cb8069f95bf657e5a8bf14f1b86bc5");
            PayloadPass.verifyClass(a,"net.minecraft.entity.effect.StatusEffects",
                    "d0288ef617b8760ba479a978499b0bcf91443cfc3772a06996eec34b8e4a15bd");
            PayloadPass.verifyClass(a,"net.minecraft.entity.effect.StatusEffect",
                    "55f856eb88b3df738a6e8d43d24b5fed81973da3ba679703f1e677c37c0eb70e");
            PayloadPass.verifyClass(b,"net.minecraft.entity.player.HungerManager",
                    "70b66b7b11e4bbe5581d433dd64a44a51490a893311c916e5721cc96e9af792c");
            PayloadPass.verifyClass(b,"net.minecraft.item.Item",
                    "6d1b9188c6323571b5c0262537e351099f4fb113b1ab574f2804fecd2a741340");
            PayloadPass.verifyClass(b,"net.minecraft.item.ItemStack",
                    "ca6e0f189445a51a357953461503548050fa00bb817a14635a6fa4eb0cb15b6e");
            PayloadPass.verifyClass(b,"net.minecraft.component.type.FoodComponent",
                    "976c4c2061f83ac7677d60aacd7ff40436369af7419e0e7e71a0d9315b6f2c41");
            PayloadPass.verifyClass(b,"net.minecraft.component.type.FoodComponent$StatusEffectEntry",
                    "3d8bda42a2b951a44a87f50e9d68dfc8713412e90c946b9839318b0637d5e68f");
            PayloadPass.verifyClass(b,"net.minecraft.component.type.FoodComponent$Builder",
                    "8798672270ea5cff2817984bfed71d0a0bbc9edc229f0354824514f12ae1e90c");
            PayloadPass.verifyClass(b,"net.minecraft.entity.player.HungerConstants",
                    "c73523f4e39be4bd1069e16b5ea66ea9c8aa3b7854977f0285eedbae2638f26e");
            PayloadPass.verifyClass(b,"net.minecraft.entity.effect.StatusEffectInstance",
                    "e044356b6a6d92b4f3207a1f2a19d1201431120e48d73e30a0483a8f5e3b4ec8");
            PayloadPass.verifyClass(b,"net.minecraft.entity.effect.StatusEffects",
                    "ef5f3e0839b67c87f56cdaec8b2c50cff62492f8e6c325ff19fc1ae6dc869f43");
            PayloadPass.verifyClass(b,"net.minecraft.entity.effect.StatusEffect",
                    "634bb226408b8638a383751d8ffd50e0768eb0548e90d1efaef682179706fb20");
            PayloadPass.verifyClass(b,"net.minecraft.component.ComponentMap",
                    "a61d0d830f3ccaeeba3e063abdcc8111f786e6ee3c46c5e6680e11295ec3e11b");
            PayloadPass.verifyClass(b,"net.minecraft.component.ComponentHolder",
                    "44dffeefa40194ea2d746bcbda0f5fc3d666dcb20e1375be7cb371423b0d45d9");
            PayloadPass.verifyClass(b,"net.minecraft.component.DataComponentTypes",
                    "bc78634412451be3fb6f2a3eb15cc5d77434eed6a49bcb455f7dfbf926b4e353");
            PayloadPass.verifyClass(b,"net.minecraft.registry.entry.RegistryEntry",
                    "ef68a84d654ac8918deeac120a6e2ee0027468b65a5f81925d547f490b927da5");
        }
    }

    static void run(Graph graph,Path base,List<String> paths,String cp,boolean old) throws IOException {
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
            for (var d:errors) {
                String path=d.getSource()==null ? "" : YarnPass.name(base,d.getSource());
                need(!old && paths.contains(path) && !graph.files.containsKey(path),"error in food graph: "
                        +path+":"+d.getLineNumber()+" "+d.getMessage(Locale.ROOT));
                graph.errors.add(new YarnPass.Problem(path,d.getLineNumber(),d.getCode()));
            }
            var counts=new HashMap<String,Integer>();
            for (var unit:units) {
                String path=YarnPass.name(base,unit.getSourceFile());
                need(paths.contains(path),"unknown compilation unit");
                if (old) new Scan(task,unit,path,graph).scan(unit,null);
                else if (graph.files.containsKey(path)) new Target(task,unit,path,counts).scan(unit,null);
            }
            if (old) graph.connect();
            else for (var e:graph.expected.entrySet()) {
                need(counts.getOrDefault(e.getKey(),0).equals(e.getValue()), "target binding "+e.getKey()
                        +" expected "+e.getValue()+" got "+counts.getOrDefault(e.getKey(),0));
            }
        }
    }

    static List<String> paths(Path base,Path list) throws IOException {
        List<String> paths=Files.readAllLines(list);
        need(!paths.isEmpty() && paths.size()<=2048 && new HashSet<>(paths).size()==paths.size(),"file list");
        for (String name:paths) {
            need(name.matches("[a-zA-Z0-9_$-]+(?:/[a-zA-Z0-9_$-]+)*/[a-zA-Z_$][a-zA-Z0-9_$]*\\.java")
                    && base.resolve(name).toRealPath().equals(base.resolve(name))
                    && Files.size(base.resolve(name))<=2_000_000,"unowned source");
        }
        return paths;
    }
    public static void main(String[] argv) throws IOException {
        need(argv.length==10 || argv.length==12,"source, draft, output, two lists, APIs, classpaths and basis");
        Path base=Path.of(argv[0]).toRealPath(), draft=Path.of(argv[1]).toRealPath();
        Path out=Path.of(argv[2]).toAbsolutePath().normalize();
        need(!out.startsWith(base) && !out.startsWith(draft) && !Files.exists(out,LinkOption.NOFOLLOW_LINKS)
                && argv[9].matches("[0-9a-f]{64}"),"independent output and pinned basis required");
        var before=paths(base,Path.of(argv[3]));
        var after=paths(draft,Path.of(argv[4]));
        need(after.containsAll(before),"missing source");
        var graph=new Graph();
        try {
            run(graph,base,before,argv[7],true);
            for (Scan scan:List.of(graph.facade,graph.value)) {
                need(Files.readString(draft.resolve(scan.path)).equals(scan.text),"upstream changed this family");
            }
        } catch (Unsupported e) {
            if (argv.length!=10) throw e;
            System.out.println(new Gson().toJson(Map.of("held",e.getMessage())));
            return;
        }
        sdk(Path.of(argv[5]),Path.of(argv[6]));
        String intent=graph.intent(argv[9]);
        if (argv.length==12) {
            byte[] supplied=Files.readAllBytes(Path.of(argv[10]));
            need(YarnContract.sha(supplied).equals(argv[11])
                    && Arrays.equals(supplied,intent.getBytes(StandardCharsets.UTF_8)),
                    "stale or ambiguous food impact");
            Files.createDirectory(out);
            for (String name:after) {
                Path target=out.resolve(name);
                Files.createDirectories(target.getParent());
                Scan role=name.equals(graph.facade.path)?graph.facade:name.equals(graph.value.path)?graph.value:null;
                if (role==null) Files.copy(draft.resolve(name),target);
                else Files.writeString(target,role.apply(),StandardOpenOption.CREATE_NEW);
            }
            run(graph,out,after,argv[8],false);
        }
        System.out.println(new Gson().toJson(new Report(intent,graph.sites,graph.errors)));
    }
}
