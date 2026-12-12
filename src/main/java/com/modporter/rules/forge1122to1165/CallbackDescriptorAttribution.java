package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Opaque, declaration-only source API, never an event or a use-site rewrite. */
final class CallbackDescriptorAttribution {
    private static final String NONNULL = "javax.annotation.Nonnull";

    private enum Role {
        PLAYER("net.minecraft.entity.player.EntityPlayer", "net.minecraft.entity.player.PlayerEntity"),
        SERVER("net.minecraft.entity.player.EntityPlayerMP", "net.minecraft.entity.player.ServerPlayerEntity"),
        DYE("net.minecraft.item.EnumDyeColor", "net.minecraft.item.DyeColor"),
        STATE("net.minecraft.block.state.IBlockState", "net.minecraft.block.BlockState"),
        FACING("net.minecraft.util.EnumFacing", "net.minecraft.util.Direction"),
        STACK("net.minecraft.item.ItemStack"),
        WORLD("net.minecraft.world.World"),
        POSITION("net.minecraft.util.math.BlockPos");

        final String source, target;

        Role(String source, String target) {
            this.source = source;
            this.target = target;
        }

        Role(String shared) { this(shared, shared); }

        String name(boolean legacy) { return legacy ? source : target; }
        boolean changes() { return !source.equals(target); }
    }

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                   Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy, (unit, old) ->
            new CallbackDescriptorAttribution(unit, old).verify());
    }

    static Set<String> names(boolean legacy) {
        var names = new HashSet<String>();
        for (Role role : Role.values()) if (role.changes()) names.add(simple(role.name(legacy)));
        return Set.copyOf(names);
    }

    private static String simple(String fqn) { return fqn.substring(fqn.lastIndexOf('.') + 1); }

    private final Unit unit;
    private final boolean old;
    private final TypeElement owner, nonnull;
    private final ClassTree declaration;
    private final Map<Element, Role> nativeTypes = new HashMap<>();
    private final Set<Element> used = new HashSet<>(), imported = new HashSet<>(), nested = new HashSet<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> proof = new ArrayList<>();
    private int renamed;

    private CallbackDescriptorAttribution(Unit unit, boolean old) {
        this.unit = unit;
        this.old = old;
        declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(declaration);
        nonnull = unit.binary(NONNULL);
        require(nonnull.getKind() == ElementKind.ANNOTATION_TYPE, "Expected the publisher parameter annotation");
    }

    private Plan verify() {
        require(declaration.getKind() == Tree.Kind.INTERFACE && owner.getModifiers().contains(Modifier.PUBLIC) &&
            declaration.getModifiers().getAnnotations().isEmpty() && declaration.getExtendsClause() == null &&
            declaration.getImplementsClause().isEmpty() && declaration.getTypeParameters().isEmpty(),
            "Expected a complete, independent public API interface");
        proof.add("interface:" + owner.getQualifiedName());
        for (var line : unit.declarations().getImports()) {
            var tree = line.getQualifiedIdentifier();
            var symbol = unit.element(tree);
            require(!line.isStatic() && symbol instanceof TypeElement && imported.add(symbol),
                "Only unique explicit native role imports are supported");
            if (symbol.equals(nonnull)) continue;
            Role role = Arrays.stream(Role.values()).filter(r -> r.name(old).equals(symbol.toString()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported callback type import"));
            var type = unit.binary(role.name(old));
            var kind = switch (role) {
                case STATE -> old ? ElementKind.INTERFACE : ElementKind.CLASS;
                case DYE, FACING -> ElementKind.ENUM;
                default -> ElementKind.CLASS;
            };
            require(type.equals(symbol) && symbol.getKind() == kind,
                "The declaration must refer to the exact native binary kind");
            if (role == Role.SERVER) require(unit.task().getTypes().asElement(type.getSuperclass())
                .equals(unit.binary(Role.PLAYER.name(old))), "Unverified server player hierarchy");
            nativeTypes.put(symbol, role);
            if (old && role.changes()) edits.add(unit.span(tree, role.source, role.target));
        }
        for (var member : declaration.getMembers()) if (member instanceof ClassTree type) localEnum(type);
        var names = new HashSet<String>();
        for (var member : declaration.getMembers()) {
            if (member instanceof ClassTree) continue;
            require(member instanceof MethodTree, "No state or initializers on an opaque callback API");
            var tree = (MethodTree) member;
            var method = (ExecutableElement) unit.element(member);
            var name = method.getSimpleName().toString();
            require(names.add(name) && method.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
                tree.getBody() == null && tree.getDefaultValue() == null && tree.getReceiverParameter() == null &&
                tree.getThrows().isEmpty() && !method.isVarArgs() && tree.getTypeParameters().isEmpty() &&
                tree.getModifiers().getAnnotations().isEmpty(), "No overloaded, inherited or executable callback");
            int before = renamed;
            String result = slot(tree.getReturnType(), method.getReturnType());
            var parameters = new ArrayList<String>();
            for (int i = 0; i < tree.getParameters().size(); i++) {
                var p = tree.getParameters().get(i);
                var arg = method.getParameters().get(i);
                var annotations = p.getModifiers().getAnnotations();
                String prefix = "";
                if (!annotations.isEmpty()) {
                    require(annotations.size() == 1 && annotations.get(0).getArguments().isEmpty() &&
                        annotations.get(0).getAnnotationType() instanceof IdentifierTree annotation &&
                        unit.element(annotation).equals(nonnull) && !arg.asType().getKind().isPrimitive(),
                        "Only an unchanged, argument-free Nonnull parameter annotation is supported");
                    used.add(nonnull);
                    prefix = "@" + NONNULL + ":";
                }
                parameters.add(prefix + slot(p.getType(), arg.asType()) + " " + arg.getSimpleName());
            }
            require(renamed != before, "Every method needs at least one verified migrating descriptor slot");
            proof.add("method:" + name + "(" + String.join(",", parameters) + ")->" + result);
        }
        require(!names.isEmpty() && used.containsAll(nested), "An empty contract or unused local enum is not eligible");
        used.removeAll(nested);
        require(used.equals(imported), "Native role imports must exactly match the public API");
        edits.sort(Comparator.comparingInt(Edit::start));
        return new Plan(List.copyOf(edits), List.copyOf(proof));
    }

    private String slot(Tree tree, TypeMirror type) {
        if (tree instanceof PrimitiveTypeTree p) {
            require(type.getKind() == p.getPrimitiveTypeKind() &&
                (type.getKind() == TypeKind.VOID || type.getKind().isPrimitive()), "Unexpected primitive slot");
            return type.toString();
        }
        require(tree instanceof IdentifierTree, "Use direct, non-array, non-generic callback slots");
        Element id = unit.element(tree);
        require(id instanceof TypeElement && unit.task().getTypes().isSameType(type, id.asType()),
            "The declared type and the resolved slot must agree");
        used.add(id);
        if (nested.contains(id)) return id.toString();
        Role role = nativeTypes.get(id);
        require(role != null, "Only exact imported native types and owned labels may cross the API");
        if (role.changes()) {
            renamed++;
            if (old) edits.add(unit.span(tree, simple(role.source), simple(role.target)));
        }
        return role.target;
    }

    private void localEnum(ClassTree tree) {
        var type = (TypeElement) unit.element(tree);
        require(type.getKind() == ElementKind.ENUM && owner.equals(type.getEnclosingElement()) &&
            tree.getModifiers().getAnnotations().isEmpty() && tree.getImplementsClause().isEmpty() && nested.add(type),
            "Only a declaration-local label enum may accompany a callback");
        var labels = new ArrayList<String>();
        for (var member : tree.getMembers()) {
            if (member instanceof MethodTree && unit.element(member).getKind() == ElementKind.CONSTRUCTOR &&
                unit.trees().getSourcePositions().getEndPosition(unit.declarations(), member) < 0) continue;
            require(member instanceof VariableTree v && unit.element(v).getKind() == ElementKind.ENUM_CONSTANT &&
                v.getModifiers().getAnnotations().isEmpty() && v.getInitializer() instanceof NewClassTree literal &&
                literal.getArguments().isEmpty() && literal.getClassBody() == null, "Enum labels must be stateless");
            labels.add(((VariableTree) member).getName().toString());
        }
        require(!labels.isEmpty(), "At least one local label is required");
        proof.add("labels:" + type.getQualifiedName() + ":" + String.join(",", labels));
    }
}
