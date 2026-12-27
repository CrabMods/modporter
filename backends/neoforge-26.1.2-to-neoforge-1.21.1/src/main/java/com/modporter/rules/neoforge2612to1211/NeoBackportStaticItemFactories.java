package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.Type;
import java.util.*;
import java.util.function.Predicate;

/**
 * Candidate-local ordinary explicit event registration path; the declared owner is derived,
 * never authorized by a resource filename, mod namespace alone, or an old author checkout.
 */
final class NeoBackportStaticItemFactories {
    private static final String MOD = "net.neoforged.fml.common.Mod";
    private static final String REGISTER = "net.neoforged.neoforge.registries.DeferredRegister";
    private static final String HOLDER = "net.neoforged.neoforge.registries.DeferredHolder";
    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String REGISTRIES = "net.minecraft.core.registries.Registries";
    private static final String EVENT_BUS = "net.neoforged.bus.api.IEventBus";
    private static final String KEY = "net.minecraft.resources.ResourceKey";

    /**
     * Both versions pass the registry entry's actual id to Items.register(String, Function).
     * A plain 1.21.1 Item gets its identity from registration. Keep the same overload and
     * builder, removing only the redundant key on a fresh, non-escaping Properties instance.
     */
    static List<NeoBackportItemPredicateOwner.Edit> inlineItemIds(String source, CompilationUnit unit, boolean resolved) {
        var edits = new ArrayList<NeoBackportItemPredicateOwner.Edit>();
        for (var call : unit.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals("register") || call.getArguments().size() != 2 ||
                !(call.getArgument(1) instanceof LambdaExpr lambda) ||
                !(lambda.getBody() instanceof ExpressionStmt body) ||
                !(body.getExpression() instanceof ObjectCreationExpr item) ||
                !bound(unit, item.getType().getNameWithScope(), ITEM) || item.getArguments().size() != 1 ||
                !(item.getArgument(0) instanceof MethodCallExpr set) || !set.getNameAsString().equals("setId")) continue;

            check(resolved, "Inline Item.Properties.setId requires the resolved source classpath");
            if (!item.getType().resolve().asReferenceType().getQualifiedName().equals(ITEM)) continue;
            check(item.getAnonymousClassBody().isEmpty() && item.getScope().isEmpty() &&
                set.getTypeArguments().isEmpty() && set.getArguments().size() == 1 &&
                set.getScope().filter(p -> safePropertyBuilder(p, unit, "")).isPresent(),
                "Inline item identity requires fresh ordinary Item.Properties");
            check(call.getScope().filter(Expression::isNameExpr).isPresent() && call.getTypeArguments().isEmpty() &&
                call.getArgument(0).isStringLiteralExpr() && lambda.getParameters().size() == 1 &&
                lambda.getParameter(0).getType().isUnknownType() && lambda.getParameter(0).getAnnotations().isEmpty(),
                "Inline item identity needs one inferred registration id");
            var receiver = call.getScope().orElseThrow().asNameExpr();
            if (!(call.getParentNode().orElse(null) instanceof VariableDeclarator holder) ||
                !(holder.getParentNode().orElse(null) instanceof FieldDeclaration declaration) ||
                !declaration.isStatic() || !declaration.isFinal() ||
                !(declaration.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner)) {
                throw new IllegalArgumentException("Inline item registration must initialize a direct static final field");
            }
            var field = one(owner.getFields().stream().filter(f -> f.isStatic() && f.isFinal())
                .flatMap(f -> f.getVariables().stream()).toList(),
                v -> v.getNameAsString().equals(receiver.getNameAsString()), "one static final item register");
            check(field.getInitializer().orElse(null) instanceof MethodCallExpr factory &&
                factory.getNameAsString().equals("createItems") && factory.getArguments().size() == 1 &&
                factory.getScope().filter(s -> bound(unit, s.toString(), REGISTER)).isPresent() &&
                factory.resolve().declaringType().getQualifiedName().equals(REGISTER) &&
                receiver.calculateResolvedType().describe().equals(REGISTER + ".Items"),
                "Unproved DeferredRegister.Items receiver for inline item identity");
            check(!shadowsValue(unit, Set.of("net", "Item", "ResourceKey", "Registries", "DeferredRegister")) &&
                unit.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() || i.getName().getIdentifier().equals("net")),
                "Ambiguous inline registry key owner");
            check(set.getArgument(0) instanceof MethodCallExpr key && key.getNameAsString().equals("create") &&
                key.getTypeArguments().isEmpty() && key.getScope().filter(s -> bound(unit, s.toString(), KEY)).isPresent() &&
                key.getArguments().size() == 2 && isMember(unit, key.getArgument(0), REGISTRIES, "ITEM") &&
                sameName(key.getArgument(1), lambda.getParameter(0).getNameAsString()) &&
                key.resolve().declaringType().getQualifiedName().equals(KEY) &&
                key.getArgument(0).asFieldAccessExpr().resolve().asField().declaringType().getQualifiedName().equals(REGISTRIES),
                "Inline item key must be Registries.ITEM with this lambda's id");
            var base = set.getScope().orElseThrow();
            check(base.calculateResolvedType().describe().equals(ITEM + ".Properties"),
                "Unproved inline Item.Properties owner");
            int start = range(source, base, "").b, end = range(source, set, "").b;
            String suffix = source.substring(start, end);
            check(suffix.stripLeading().startsWith(".setId") && !suffix.contains("/*") && !suffix.contains("//") &&
                !suffix.contains("\\u"), "Cannot discard inline item identity comments or escapes");
            edits.add(new NeoBackportItemPredicateOwner.Edit(start, suffix, ""));
        }
        return List.copyOf(edits);
    }

    record ItemBinding(String itemId, String holderField, String concreteFactory, String propertiesOwner,
                       String propertiesFactory, List<String> nonPropertiesArguments, int line) {}
    record Witness(String declaringMod, String bootstrapOwner, String declarationOwner, String registerField,
                   List<ItemBinding> items, int busLine) {}

    /**
     * Identity witness only. Read declared source paths, require a native direct nonconditional
     * mod bus registration and exact literal keys. It cannot admit item behavior or mismatched SDKs.
     */
    static Witness inspect(Map<String,String> tree, String entryPath, String itemsPath, boolean identified) {
        check(!entryPath.equals(itemsPath) && tree.containsKey(entryPath) && tree.containsKey(itemsPath), "missing ordinary owner paths");
        JavaParser parser = new JavaParser(new ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        var units = new TreeMap<String, CompilationUnit>();
        for (var e: tree.entrySet()) {
            check(e.getKey().startsWith("src/main/java/") && e.getKey().endsWith(".java") && e.getValue().length() <= 1_048_576,
                "ordinary main Java declarations required");
            var p = parser.parse(e.getValue());
            check(p.isSuccessful() && p.getResult().isPresent(), "unparsed declared source: " + e.getKey());
            units.put(e.getKey(),p.getResult().orElseThrow());
        }
        var entryUnit = units.get(entryPath);
        var itemsUnit = units.get(itemsPath);
        var entry = singleOwner(entryUnit);
        var declaration = singleOwner(itemsUnit);
        // During static field initialization even an apparently ordinary type or
        // constant may resolve to a member inherited from another registry owner.
        check(!declaration.isInterface() && declaration.getExtendedTypes().isEmpty() &&
            declaration.getImplementedTypes().isEmpty() && declaration.getTypeParameters().isEmpty() &&
            itemsUnit.getImports().stream().noneMatch(i -> i.isStatic()),
            "unproved inherited or imported ITEM registration scope");
        var name = qname(entry);
        var items = qname(declaration);
        check(entryUnit.getImports().stream().noneMatch(i->i.isStatic() || i.isAsterisk() || i.getName().getIdentifier().equals("net")) &&
            !shadowsValue(entryUnit,Set.of("net",declaration.getNameAsString())),
            "item registration receiver can be a non-native or unrelated value");
        var all = new TreeMap<String,List<ClassOrInterfaceDeclaration>>();
        var topLevel = new HashSet<String>();
        for (var u : units.values()) for (var t : u.getTypes()) {
            topLevel.add(qname(t));
            if (!t.isClassOrInterfaceDeclaration()) continue;
            all.computeIfAbsent(qname(t), k->new ArrayList<>()).add(t.asClassOrInterfaceDeclaration());
        }
        check(all.get(name).size()==1 && all.get(items).size()==1 && entryPath.endsWith("/"+name.replace('.','/')+".java") &&
            itemsPath.endsWith("/"+items.replace('.','/')+".java"), "ambiguous or aliased project item owner");
        var modAnnotation = one(entry.getAnnotations(), a -> a.isSingleMemberAnnotationExpr() &&
            bound(entryUnit,a.getNameAsString(),MOD), "a native mod entry marker");
        var constant = one(entry.getFields().stream().filter(f -> f.isStatic() && f.isFinal()).flatMap(f->f.getVariables().stream()).toList(),
            v -> v.getType().asString().equals("String") && isSelfField(modAnnotation.asSingleMemberAnnotationExpr().getMemberValue(),entry,v.getNameAsString()),
            "a same-owner mod-id literal");
        var id=modAnnotation.asSingleMemberAnnotationExpr().getMemberValue();
        if (id.isFieldAccessExpr())
            requireProjectOwner(entryUnit,id.asFieldAccessExpr().getScope().toString(),name,topLevel,true);
        String namespace=literal(constant.getInitializer().orElseThrow());
        check(namespace.matches("[a-z][a-z0-9_]{1,63}"),"not a loader namespace");
        var register = one(declaration.getFields().stream().filter(f->f.isStatic() && f.isFinal()).flatMap(f->f.getVariables().stream()).toList(),
            v->genericItem(itemsUnit,v.getType(),REGISTER,1) && v.getInitializer().map(Expression::isMethodCallExpr).orElse(false),
            "one declaration of native DeferredRegister<Item>");
        var make=register.getInitializer().orElseThrow().asMethodCallExpr();
        check(make.getNameAsString().equals("create") && make.getScope().map(x->bound(itemsUnit,x.toString(),REGISTER)).orElse(false) &&
            make.getArguments().size()==2 && isMember(itemsUnit,make.getArgument(0),REGISTRIES,"ITEM") &&
            isMember(itemsUnit,make.getArgument(1),name,constant.getNameAsString()), "register is not explicitly bound to this mod ITEM registry");
        requireProjectOwner(itemsUnit,make.getArgument(1).asFieldAccessExpr().getScope().toString(),name,topLevel,true);
        String field=register.getNameAsString();
        var ctor=one(entry.getConstructors(),ConstructorDeclaration::isPublic,"one public injected mod constructor");
        check(entry.getConstructors().size()==1,"alternate mod construction path");
        check(entry.isPublic() && !entry.isAbstract() && !entry.isInterface() && entry.getTypeParameters().isEmpty() &&
            entry.getExtendedTypes().isEmpty() && entry.getImplementedTypes().isEmpty() && ctor.getTypeParameters().isEmpty(),
            "unproved FML lifecycle owner");
        // Both JavaFML containers look up actual parameter classes, not assignable
        // subtypes, and reject the same injected class appearing more than once.
        var roles = new HashSet<String>();
        for (var parameter : ctor.getParameters()) {
            var type = parameter.getType();
            var role = one(List.of(EVENT_BUS, "net.neoforged.fml.ModContainer", "net.neoforged.api.distmarker.Dist"),
                t -> expectedType(entryUnit,type,t), "known FML constructor injection");
            String spelling = type.asClassOrInterfaceType().getNameWithScope();
            check(!parameter.isVarArgs() && type.asClassOrInterfaceType().getTypeArguments().isEmpty() && roles.add(role),
                "unsupported or duplicate FML injection");
            check(entry.getMembers().stream().noneMatch(m -> m instanceof TypeDeclaration<?> t &&
                t.getNameAsString().equals(spelling)), "nested type shadows the FML injection");
        }
        var bus=one(ctor.getParameters(),p->expectedType(entryUnit,p.getType(),EVENT_BUS),"native mod event bus");
        var busCall=one(ctor.getBody().getStatements().stream().filter(Statement::isExpressionStmt)
            .map(x->x.asExpressionStmt().getExpression()).filter(Expression::isMethodCallExpr)
            .map(Expression::asMethodCallExpr).toList(), m->m.getNameAsString().equals("register") &&
                m.getScope().map(x->isMember(entryUnit,x,items,field)).orElse(false) && m.getArguments().size()==1 &&
                sameName(m.getArgument(0),bus.getNameAsString()),"one direct unguarded ITEM subscription");
        var subscriber=busCall.getScope().orElseThrow().asFieldAccessExpr().getScope().toString();
        requireProjectOwner(entryUnit,subscriber,items,topLevel,true);
        String root=subscriber.split("\\.",2)[0];
        check(!shadowsValue(entryUnit, Set.of(root)) && ctor.findAll(TypePatternExpr.class).stream()
            .noneMatch(p -> p.getNameAsString().equals(root)), "ITEM subscriber can be a constructor-local value");
        // A top-level statement alone does not ensure subscription: on a normal
        // constructor return it must already have received the injected value.
        for (var statement : ctor.getBody().getStatements()) {
            if (statement.isExpressionStmt() && statement.asExpressionStmt().getExpression()==busCall) break;
            check(preservesSubscription(statement,bus.getNameAsString()),
                "constructor may skip the ITEM subscription or replace its injected bus");
        }
        long busConsumers = units.values().stream().flatMap(u->u.findAll(MethodCallExpr.class).stream().filter(m ->
            m.getNameAsString().equals("register") && m.getScope().map(x->isMember(u,x,items,field)).orElse(false))).count();
        check(busConsumers==1,"additional external registration effect");
        for (var u:units.values()) {
            check(u.getImports().stream().noneMatch(i -> i.isStatic() &&
                (i.getNameAsString().equals(items+"."+field) || i.isAsterisk() && i.getNameAsString().equals(items))),
                "the native ITEM register has a secondary imported owner");
            for (var fetch:u.findAll(FieldAccessExpr.class)) {
                if(!isMember(u,fetch,items,field)) continue;
                var parent=fetch.getParentNode().orElse(null);
                check(parent==busCall || parent instanceof MethodCallExpr m && m.getScope().orElse(null)==fetch &&
                    m.getNameAsString().equals("getEntries") && m.getArguments().isEmpty(),
                    "the native ITEM register escapes direct entry and read-only enumeration");
            }
        }
        check(declaration.findAll(NameExpr.class).stream().noneMatch(n -> n.getNameAsString().equals(field) &&
            !(n.getParentNode().orElse(null) instanceof MethodCallExpr m && m.getScope().orElse(null)==n &&
                m.getNameAsString().equals("register"))), "native ITEM register has an unproved local alias");
        check(units.values().stream().noneMatch(u -> u.findAll(ObjectCreationExpr.class).stream().anyMatch(
            c -> c.getType().getNameAsString().equals(entry.getNameAsString())) ||
            u.findAll(MethodReferenceExpr.class).stream().anyMatch(c -> c.getIdentifier().equals("new") &&
                (c.getScope().toString().equals(entry.getNameAsString()) || c.getScope().toString().equals(name)))),
            "mod can be constructed outside its JavaFML lifecycle");
        var candidates=declaration.getFields().stream().filter(f->f.isPublic() && f.isStatic() && f.isFinal())
            .flatMap(f->f.getVariables().stream()).filter(v->v.getInitializer().map(Expression::isMethodCallExpr).orElse(false))
            .filter(v->v.getInitializer().orElseThrow().asMethodCallExpr().getScope().map(x->sameName(x,field)).orElse(false)
                && v.getInitializer().orElseThrow().asMethodCallExpr().getNameAsString().equals("register")).toList();
        long allLocalCalls=declaration.findAll(MethodCallExpr.class).stream().filter(c->c.getNameAsString().equals("register") &&
            c.getScope().map(x->sameName(x,field)).orElse(false)).count();
        check(!candidates.isEmpty() && candidates.size()==allLocalCalls,"additional or nonliteral ITEM entries need their own proof");
        var ids=new HashSet<String>();
        var result=new ArrayList<ItemBinding>();
        for(var v:candidates) {
            check(genericItem(itemsUnit,v.getType(),HOLDER,2),"not a native deferred item holder");
            var call=v.getInitializer().orElseThrow().asMethodCallExpr();
            check(call.getArguments().size()==2 && call.getArgument(1).isLambdaExpr(),"not a direct native item supplier");
            String local=literal(call.getArgument(0));
            check(local.matches("[a-z0-9_./-]+") && ids.add(local),"invalid or collided ITEM id");
            var lam=call.getArgument(1).asLambdaExpr();
            // Both pinned DeferredRegister APIs accept Function<id, ? extends I>.
            // Keep that overload and the spelling of its inferred argument. Switching
            // to Supplier would insert an additional delegate before the factory.
            check(lam.getParameters().size()==1 && lam.getBody().isExpressionStmt() &&
                lam.getBody().asExpressionStmt().getExpression().isObjectCreationExpr(),"not a direct item factory");
            if (!identified) {
                var key=lam.getParameter(0);
                check(!lam.isEnclosingParameters() && key.getType().isUnknownType() && key.getAnnotations().isEmpty() &&
                    lam.getBody().findAll(NameExpr.class).stream().noneMatch(n -> sameName(n,key.getNameAsString())),
                    "target factory must retain a single unused native key");
            }
            var obj=lam.getBody().asExpressionStmt().getExpression().asObjectCreationExpr();
            check(obj.getAnonymousClassBody().isEmpty() && obj.getScope().isEmpty() && !obj.getArguments().isEmpty(),"wrapped or dynamic item factory");
            var spelling=obj.getType().getNameWithScope();
            var exactFactory=fullyBoundType(spelling,itemsUnit,all);
            requireProjectOwner(itemsUnit,spelling,exactFactory,topLevel,false);
            String propsOwner=null;
            Expression props=obj.getArgument(0);
            if(identified) {
                check(props.isMethodCallExpr(),"new item properties owner missing");
                var m=props.asMethodCallExpr();
                check(m.getNameAsString().equals("useItemDescriptionPrefix") && m.getArguments().isEmpty() &&
                    m.getScope().map(Expression::isMethodCallExpr).orElse(false),"unproved item description selection");
                var set=m.getScope().orElseThrow().asMethodCallExpr();
                check(set.getNameAsString().equals("setId") && set.getArguments().size()==1 &&
                    set.getArgument(0).isMethodCallExpr() && set.getScope().isPresent(),"nothing binds item identity to method argument");
                var key=set.getArgument(0).asMethodCallExpr();
                check(key.getNameAsString().equals("create") && key.getArguments().size()==2 &&
                    key.getScope().map(x->bound(itemsUnit,x.toString(),KEY)).orElse(false) &&
                    isMember(itemsUnit,key.getArgument(0),REGISTRIES,"ITEM") &&
                    sameName(key.getArgument(1),lam.getParameter(0).getNameAsString()),"constructor identity is not this native registry key");
                check(obj.getArguments().stream().skip(1).noneMatch(a->a.findAll(NameExpr.class).stream()
                    .anyMatch(e->e.getNameAsString().equals(lam.getParameter(0).getNameAsString()))), "identifier also consumed by unrelated factory behavior");
                props=set.getScope().orElseThrow();
            }
            check(props.isMethodCallExpr(),"unproved properties supplier");
            var p=props.asMethodCallExpr();
            check(p.getScope().isEmpty() && p.getArguments().isEmpty(),"unproved properties supplier");
            var property=propertySupplier(declaration,p.getNameAsString());
            result.add(new ItemBinding(namespace+":"+local,v.getNameAsString(),exactFactory,items,property.getNameAsString(),
                obj.getArguments().stream().skip(1).map(Object::toString).toList(),v.getBegin().orElseThrow().line));
        }
        return new Witness(namespace,name,items,field,List.copyOf(result),busCall.getBegin().orElseThrow().line);
    }


    /** Nonportable witness, minted only after matching declarations on both sides within one CLI stage. */
    static final class RecipeResultIdentity {
        private final java.nio.file.Path stage;
        private final String namespace, file, preimage, projected;
        private final Map<String,String> declaredSources;
        private final Set<String> results;

        private RecipeResultIdentity(java.nio.file.Path stage, String namespace, String file, String preimage,
                                     String projected, Set<String> results, Map<String,String> declaredSources) {
            this.stage = stage;
            this.namespace = namespace;
            this.file = file;
            this.preimage = preimage;
            this.projected = projected;
            this.results = Set.copyOf(results);
            this.declaredSources = Map.copyOf(declaredSources);
        }

        void checkStage(java.nio.file.Path expected) throws java.io.IOException {
            check(stage.equals(expected), "item recipe proof belongs to another staged project");
            check(originalSource(expected, file).equals(preimage), "staged item recipe proof input changed");
            var javaRoot = expected.resolve("src/main/java");
            check(java.nio.file.Files.isDirectory(javaRoot, java.nio.file.LinkOption.NOFOLLOW_LINKS),
                "declared Java root changed after recipe result proof");
            try (var paths = java.nio.file.Files.walk(javaRoot)) {
                var tree = paths.limit(4097).toList();
                check(tree.size() <= 4096 && tree.stream().noneMatch(java.nio.file.Files::isSymbolicLink),
                    "unbounded or linked Java tree after recipe result proof");
                var actual = tree.stream().filter(p -> java.nio.file.Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && p.getFileName().toString().endsWith(".java"))
                    .map(p -> expected.relativize(p).toString().replace('\\','/')).sorted().toList();
                check(actual.equals(declaredSources.keySet().stream().sorted().toList()), "source set changed after recipe result proof");
            }
            for (var declared : declaredSources.entrySet())
                check(sourceDigest(originalSource(expected, declared.getKey())).equals(declared.getValue()),
                    "declared Java input changed after recipe result proof");
        }

        void checkPlannedEdit(java.nio.file.Path path, String before, String after) {
            check(stage.resolve(file).equals(path) && preimage.equals(before) && projected.equals(after),
                "staged item recipe proof is not the exact proposed Java edit");
        }

        boolean permitsResult(String recipeNamespace, String item) {
            return namespace.equals(recipeNamespace) && results.contains(item);
        }
    }

    record Outcome(String file, String before, String after, List<String> admitted, List<String> held,
                   RecipeResultIdentity resultIdentity) {}

    /** A same-input preview; eligibility of recipes, visuals and target JAR is independently required. */
    static boolean mayHaveFactories(String source) {
        return source.contains("DeferredRegister") && source.contains("useItemDescriptionPrefix") && source.contains("setId");
    }

    static Outcome project(Map<String,String> tree, String route, String ownerModId) {
        return project(tree, route, ownerModId, null, null);
    }

    static Outcome project(Map<String,String> tree, String route, String ownerModId,
                           java.nio.file.Path stage, Map<String,String> rawTree) {
        check("neoforge-26.1.2-to-neoforge-1.21.1".equals(route), "wrong item factory route");
        var parser = new JavaParser(new ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        var units = new TreeMap<String, CompilationUnit>();
        var all = new TreeMap<String, List<ClassOrInterfaceDeclaration>>();
        var entries = new ArrayList<String>();
        var registers = new ArrayList<String>();
        for (var e : tree.entrySet()) {
            check(e.getKey().startsWith("src/main/java/") && e.getKey().endsWith(".java") &&
                e.getValue().length() <= 1_048_576 && tree.size() <= 4096, "incomplete or unbounded main Java scope");
            var parsed = parser.parse(e.getValue());
            check(parsed.isSuccessful() && parsed.getResult().isPresent(), "unparsed main Java source");
            var u = parsed.getResult().orElseThrow();
            var pkg = u.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
            check(!pkg.equals("net") && !pkg.startsWith("net.minecraft") && !pkg.startsWith("net.neoforged") &&
                !pkg.equals("java.lang"), "project shadows the native registry or Java owners");
            check(u.getImports().stream().noneMatch(i -> i.getNameAsString().startsWith("java.lang.reflect") ||
                    i.getNameAsString().startsWith("java.lang.invoke")) &&
                u.findAll(MethodCallExpr.class).stream().noneMatch(m -> Set.of("forName","loadClass","getDeclaredConstructor",
                    "getDeclaredConstructors","getConstructor","getConstructors","newInstance","findConstructor","unreflectConstructor")
                    .contains(m.getNameAsString())), "dynamic registration/construction has no source-bound owner");
            units.put(e.getKey(),u);
            for (var t : u.getTypes()) {
                check(!t.getNameAsString().equals("net"), "ambiguous native package-root value");
                if (!t.isClassOrInterfaceDeclaration()) continue;
                var c = t.asClassOrInterfaceDeclaration();
                all.computeIfAbsent(qname(c), unused -> new ArrayList<>()).add(c);
                if (c.getAnnotations().stream().anyMatch(a -> bound(u,a.getNameAsString(),MOD))) entries.add(e.getKey());
                if (c.getFields().stream().flatMap(f -> f.getVariables().stream())
                    .anyMatch(v -> genericItem(u,v.getType(),REGISTER,1))) registers.add(e.getKey());
            }
        }
        check(entries.size()==1 && registers.size()==1, "not one bound mod and one explicit native item register");
        check(all.values().stream().allMatch(v -> v.size()==1), "ambiguous candidate built class");
        final Set<String> nativeShadows=Set.of("net","Item","Properties","Registries","DeferredRegister","ResourceKey","IEventBus","Mod");
        check(all.keySet().stream().noneMatch(n -> nativeShadows.contains(n.substring(n.lastIndexOf('.')+1))),
            "candidate declares types shadowing the native item proof");
        String target=registers.get(0), before=tree.get(target);
        var bound=inspect(tree,entries.get(0),target,true);
        check(bound.declaringMod().equals(ownerModId), "Java item owner differs from the admitted root metadata");
        check(all.get(bound.declarationOwner()).size()==1, "ambiguous registry owner");
        var u=units.get(target);
        var registry=all.get(bound.declarationOwner()).get(0);
        // No text-based mod names or preimage hash allowlist: only a finite native grammar and whole owned closure.
        for (var i : u.getImports()) check(!i.isAsterisk() && !i.isStatic(), "ambiguous native import");
        check(u.getImports().stream().noneMatch(i -> i.getName().getIdentifier().equals("net")),
            "native package prefix can be an imported type");
        check(!shadowsValue(u,Set.of("net","Item","Registries","DeferredRegister","ResourceKey")),
            "native owner is shadowed by a project value");
        var keep = new ArrayList<String>();
        var hold = new ArrayList<String>();
        var replacements = new ArrayList<Rewrite>();
        for (var item : bound.items()) {
            var v=registry.getFields().stream().flatMap(f -> f.getVariables().stream())
                .filter(a -> a.getNameAsString().equals(item.holderField())).findFirst().orElseThrow();
            var call=v.getInitializer().orElseThrow().asMethodCallExpr();
            var lam=call.getArgument(1).asLambdaExpr();
            var obj=lam.getBody().asExpressionStmt().getExpression().asObjectCreationExpr();
            if (!item.nonPropertiesArguments().isEmpty() || !safeConstructors(item.concreteFactory(), all, new HashSet<>())) {
                hold.add(item.itemId());
                continue;
            }
            var p=propertySupplier(registry,item.propertiesFactory());
            check(p.getTypeParameters().isEmpty() && !p.isNative() && !p.isSynchronized() &&
                p.getBody().orElseThrow().getStatements().size()==1 &&
                p.getBody().orElseThrow().getStatement(0).isReturnStmt() &&
                p.getBody().orElseThrow().getStatement(0).asReturnStmt().getExpression()
                  .filter(x->safePropertyBuilder(x,u,"")).isPresent(), "factory properties are not a fresh ordinary Item.Properties");
            check(!lam.isEnclosingParameters() && lam.getParameter(0).getType().isUnknownType() &&
                lam.getParameter(0).getAnnotations().isEmpty(),
                "factory parameter is not an ordinary inferred native resource id");
            var keyVar=lam.getParameter(0).getName();
            var props=obj.getArgument(0);
            var propBase=props.asMethodCallExpr().getScope().orElseThrow().asMethodCallExpr().getScope().orElseThrow();
            var token=range(before,keyVar,keyVar.asString());
            check(before.substring(token.a,token.b).equals(keyVar.asString()),"factory lambda parameter token drift");
            var outer=range(before,props,"");
            var value=range(before,propBase,"");
            check(outer.a<=value.a && value.b<outer.b &&
                !before.substring(value.b,outer.b).contains("/*") && !before.substring(value.b,outer.b).contains("//") &&
                before.substring(value.b,outer.b).stripLeading().startsWith(".setId"),
                "construction property trivia cannot be discarded");
            replacements.add(new Rewrite(value.b,outer.b,""));
            keep.add(item.itemId());
        }
        StringBuilder out=new StringBuilder(before);
        replacements.sort(Comparator.comparingInt(Rewrite::a).reversed());
        int previous=before.length();
        for (var e:replacements) {
            check(e.a<=e.b && e.b<=previous,"item factory edits overlap");
            out.replace(e.a,e.b,e.text);
            previous=e.a;
        }
        check(parser.parse(out.toString()).isSuccessful(),"target factory source fails grammar");
        RecipeResultIdentity resultIdentity = null;
        // A partial factory plan still gives diagnostics, never recipe authorization.
        if (stage != null && !keep.isEmpty() && hold.isEmpty()) {
            check(!ownerModId.equals("minecraft"), "project namespace cannot admit native item results");
            var afterTree = new TreeMap<>(tree);
            afterTree.put(target, out.toString());
            var targetBinding = inspect(afterTree, entries.get(0), target, false);
            check(bound.declaringMod().equals(targetBinding.declaringMod()) &&
                bound.bootstrapOwner().equals(targetBinding.bootstrapOwner()) &&
                bound.declarationOwner().equals(targetBinding.declarationOwner()) &&
                bound.registerField().equals(targetBinding.registerField()) && bound.busLine()==targetBinding.busLine() &&
                bound.items().stream().map(NeoBackportStaticItemFactories::withoutDiagnosticLine).toList()
                    .equals(targetBinding.items().stream().map(NeoBackportStaticItemFactories::withoutDiagnosticLine).toList()),
                "target ITEM key, class, owner, bus or declaration changed");
            check(new LinkedHashSet<>(keep).equals(bound.items().stream().map(ItemBinding::itemId)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))),
                "target ITEM declarations do not exactly match the admitted factories");
            check(rawTree != null && rawTree.keySet().equals(tree.keySet()),
                "staged project source inputs differ from the ownership plan");
            var sourceDigests = new TreeMap<String,String>();
            rawTree.forEach((path, source) -> sourceDigests.put(path, sourceDigest(source)));
            resultIdentity = new RecipeResultIdentity(stage, ownerModId, target, rawTree.get(target),
                out.toString(), new LinkedHashSet<>(keep), sourceDigests);
        }
        return new Outcome(target,before,out.toString(),List.copyOf(keep),List.copyOf(hold),resultIdentity);
    }

    private static ItemBinding withoutDiagnosticLine(ItemBinding x) {
        return new ItemBinding(x.itemId(), x.holderField(), x.concreteFactory(), x.propertiesOwner(),
            x.propertiesFactory(), x.nonPropertiesArguments(), 0);
    }

    private static String originalSource(java.nio.file.Path stage, String relative) throws java.io.IOException {
        var path = stage.resolve(relative);
        check(java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
            java.nio.file.Files.size(path) <= 1_048_576L,
            "project recipe identity requires the staged Java preimage");
        return java.nio.file.Files.readString(path);
    }

    private static String sourceDigest(String source) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Rewrite(int a, int b, String text) {}
    private static Rewrite range(String source, Node node, String value) {
        var rg=node.getRange().orElseThrow();
        var lines=new ArrayList<Integer>(); lines.add(0);
        for(int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            if(c=='\n' || c=='\r' && (i+1==source.length() || source.charAt(i+1)!='\n')) lines.add(i+1);
        }
        int a=lines.get(rg.begin.line-1)+rg.begin.column-1,b=lines.get(rg.end.line-1)+rg.end.column;
        check(a<b && b<=source.length(),"factor source range drift");
        return new Rewrite(a,b,value);
    }
    private static boolean safeConstructors(String name, Map<String,List<ClassOrInterfaceDeclaration>> all, Set<String> path) {
        if (!path.add(name)) return false;
        var type=one(all.getOrDefault(name,List.of()),v->true,"one authored item constructor owner");
        var unit=type.findCompilationUnit().orElseThrow();
        if (unit.getImports().stream().anyMatch(i->i.isAsterisk() || i.isStatic() ||
                i.getName().getIdentifier().equals("Properties") && !i.getNameAsString().equals(ITEM+".Properties") ||
                i.getName().getIdentifier().equals("Item") && !i.getNameAsString().equals(ITEM)) ||
            !type.getTypeParameters().isEmpty() || type.getExtendedTypes().size()!=1 ||
            !type.getMethodsByName("getDescriptionId").isEmpty() || !type.getMethodsByName("getOrCreateDescriptionId").isEmpty() ||
            !type.getMethodsByName("getName").isEmpty() || !type.getMethodsByName("getDefaultInstance").isEmpty() ||
            !type.getMethodsByName("components").isEmpty() || type.findAll(TypeDeclaration.class).stream().anyMatch(t->
                Set.of("Item","Properties","net").contains(t.getNameAsString())) || type.getMembers().stream().anyMatch(m ->
                m.isInitializerDeclaration() || m.isFieldDeclaration() && m.asFieldDeclaration().getVariables()
                    .stream().anyMatch(v -> v.getInitializer().isPresent()))) return false;
        if (type.getConstructors().size()!=1) return false;
        var ctor=type.getConstructors().get(0);
        if (!ctor.isPublic() || ctor.getParameters().size()!=1 || ctor.getParameter(0).isVarArgs() ||
            !Set.of("Properties","Item.Properties",ITEM+".Properties").contains(ctor.getParameter(0).getTypeAsString()) ||
            ctor.getBody().getStatements().size()!=1 || !ctor.getBody().getStatement(0).isExplicitConstructorInvocationStmt()) return false;
        var call=ctor.getBody().getStatement(0).asExplicitConstructorInvocationStmt();
        if (call.isThis() || call.getExpression().isPresent() || call.getArguments().size()!=1 ||
            !safePropertyBuilder(call.getArgument(0),unit,ctor.getParameter(0).getNameAsString())) return false;
        var ext=type.getExtendedTypes().get(0).getNameWithScope();
        if (bound(unit,ext,ITEM)) {
            return unit.getTypes().size()==1 && unit.findAll(TypeDeclaration.class).stream()
                .noneMatch(t->Set.of("Item","Properties").contains(t.getNameAsString()));
        }
        var owners=all.keySet().stream().filter(x->bound(unit,ext,x)).toList();
        return owners.size()==1 && safeConstructors(owners.get(0),all,path);
    }

    /** Exact ordinary 1.21.1/26.1.2 builder members; leave every Component/ID or effectful choice unknown. */
    private static boolean safePropertyBuilder(Expression x, CompilationUnit unit, String parameter) {
        if (x.isNameExpr()) return !parameter.isEmpty() && x.asNameExpr().getNameAsString().equals(parameter);
        if (x.isObjectCreationExpr()) {
            var newProps=x.asObjectCreationExpr();
            String name=newProps.getType().getNameWithScope();
            return parameter.isEmpty() && (name.equals(ITEM+".Properties") ||
                    name.equals("Item.Properties") && bound(unit,"Item",ITEM)) &&
                newProps.getScope().isEmpty() && newProps.getArguments().isEmpty() &&
                newProps.getAnonymousClassBody().isEmpty();
        }
        if(!x.isMethodCallExpr()) return false;
        var call=x.asMethodCallExpr();
        if (call.getScope().isEmpty() || !call.getTypeArguments().isEmpty() ||
            !safePropertyBuilder(call.getScope().orElseThrow(),unit,parameter)) return false;
        return call.getNameAsString().equals("fireResistant") && call.getArguments().isEmpty() ||
            call.getNameAsString().equals("stacksTo") && call.getArguments().size()==1 &&
            call.getArgument(0).isIntegerLiteralExpr() && call.getArgument(0).toString().equals("1");
    }

    private static boolean preservesSubscription(Node node, String bus) {
        // A lambda or class member returns in its own context, not the mod
        // constructor. Still inspect arguments of anonymous class creation.
        if (node instanceof LambdaExpr || node instanceof BodyDeclaration<?>) return true;
        if (node instanceof ReturnStmt) return false;
        if (node instanceof AssignExpr write) {
            Expression target = write.getTarget();
            while (target.isEnclosedExpr()) target = target.asEnclosedExpr().getInner();
            if (sameName(target,bus)) return false;
        }
        for (var child : node.getChildNodes()) if (!preservesSubscription(child,bus)) return false;
        return true;
    }

    // An unqualified no-argument call binds the fixed-arity declaration, not
    // the first same-name overload in source order (including a varargs one).
    // Use precisely the same binding for the witness and the builder body.
    private static MethodDeclaration propertySupplier(ClassOrInterfaceDeclaration owner, String name) {
        var method=one(owner.getMethodsByName(name), m->m.getParameters().isEmpty(),
            "one zero-argument properties supplier");
        check(method.isStatic() && method.getBody().isPresent() && method.getType().asString().equals("Item.Properties"),
            "authored zero-argument properties supplier");
        return method;
    }

    // A top-level lookup alone is not Java name resolution. A member type
    // can hide an import, and an explicit import can hide a package peer.
    // A qualified name is only unambiguous if its package root stays a package.
    // Values can shadow the receiver of a field read, not a constructor type.
    private static void requireProjectOwner(CompilationUnit unit, String spelling, String expected,
                                             Set<String> topLevel, boolean fieldRead) {
        int dot=spelling.indexOf('.');
        String first=dot<0 ? spelling : spelling.substring(0,dot);
        var host=unit.getType(0);
        boolean shadow=host.getMembers().stream().anyMatch(m ->
            m instanceof TypeDeclaration<?> t && t.getNameAsString().equals(first) ||
            fieldRead && m instanceof FieldDeclaration f && f.getVariables().stream().anyMatch(v -> v.getNameAsString().equals(first)));
        shadow |= unit.getImports().stream().anyMatch(i -> i.getName().getIdentifier().equals(first) &&
            (dot>=0 || !i.getNameAsString().equals(expected)));
        if (dot>=0) {
            var local=unit.getPackageDeclaration().map(p -> p.getNameAsString()+".").orElse("");
            shadow |= topLevel.contains(local+first);
        }
        check(!shadow && bound(unit,spelling,expected), "shadowed ITEM proof owner: "+spelling);
    }

    private static String fullyBoundType(String source, CompilationUnit u, Map<String,List<ClassOrInterfaceDeclaration>> types) {
        var c=types.keySet().stream().filter(t->bound(u,source,t)).toList();
        String full=one(c,t->true,"a uniquely authored concrete item constructor");
        check(types.get(full).size()==1 && !types.get(full).get(0).isAbstract() && !types.get(full).get(0).isInterface(),"construction type is not concrete");
        return full;
    }
    private static boolean genericItem(CompilationUnit u, Type t, String owner, int arguments) {
        if(!expectedType(u,t,owner))return false;
        var args=t.asClassOrInterfaceType().getTypeArguments().orElseThrow();
        return args.size()==arguments && args.stream().allMatch(a->expectedType(u,a,ITEM));
    }
    private static ClassOrInterfaceDeclaration singleOwner(CompilationUnit u) {
        check(u.getTypes().size() == 1 && u.getType(0).isClassOrInterfaceDeclaration()
            && u.getImports().stream().noneMatch(i -> i.isAsterisk()), "wrong native declaration owner/import");
        return u.getType(0).asClassOrInterfaceDeclaration();
    }
    private static String qname(TypeDeclaration<?> type) { return type.getFullyQualifiedName().orElseThrow(); }
    private static <T> T one(List<T> values, Predicate<T> p, String what) {
        var result = values.stream().filter(p).toList();
        check(result.size() == 1, "expected " + what);
        return result.get(0);
    }
    private static boolean bound(CompilationUnit u, String spelling, String owner) {
        if (spelling.equals(owner)) return true;
        int dot = owner.lastIndexOf('.');
        if (!owner.substring(dot + 1).equals(spelling)) return false;
        if (u.getPackageDeclaration().map(p -> p.getNameAsString().equals(owner.substring(0,dot))).orElse(false)) return true;
        return u.getImports().stream().anyMatch(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(owner));
    }
    private static boolean expectedType(CompilationUnit u, Type t, String owner) {
        return t.isClassOrInterfaceType() && bound(u,t.asClassOrInterfaceType().getNameWithScope(),owner);
    }
    private static boolean isMember(CompilationUnit u, Expression e, String owner, String field) {
        return e.isFieldAccessExpr() && e.asFieldAccessExpr().getNameAsString().equals(field) &&
            bound(u, e.asFieldAccessExpr().getScope().toString(), owner);
    }
    private static boolean isSelfField(Expression e, ClassOrInterfaceDeclaration c, String field) {
        if (sameName(e,field)) return true;
        return e.isFieldAccessExpr() && e.asFieldAccessExpr().getNameAsString().equals(field) &&
            Set.of(c.getNameAsString(),qname(c)).contains(e.asFieldAccessExpr().getScope().toString());
    }
    private static boolean shadowsValue(CompilationUnit u, Set<String> names) {
        return u.findAll(SimpleName.class).stream().anyMatch(n -> names.contains(n.asString()) &&
            n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof TypeDeclaration<?> || p instanceof EnumConstantDeclaration ||
                p instanceof com.github.javaparser.ast.type.TypeParameter).orElse(false));
    }
    private static boolean sameName(Expression e, String name) { return e.isNameExpr() && e.asNameExpr().getNameAsString().equals(name); }
    private static String literal(Expression e) {
        check(e.isStringLiteralExpr(), "dynamic identifier/path");
        return e.asStringLiteralExpr().asString();
    }
    private static void check(boolean ok, String reason) { if(!ok) throw new IllegalArgumentException(reason); }
}
