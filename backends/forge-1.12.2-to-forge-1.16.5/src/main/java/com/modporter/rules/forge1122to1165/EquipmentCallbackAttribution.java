package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Pure equipment callback contracts only. No slot numbers and no registration rewrites. */
final class EquipmentCallbackAttribution {
    private static final String LIVING = "net.minecraft.entity.LivingEntity";
    private static final String SLOT = "net.minecraft.inventory.EquipmentSlotType";
    private static final String STACK = "net.minecraft.item.ItemStack";
    private static final List<String> LABELS = List.of("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD");

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources, Set<Path> selected,
                                   boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy, EquipmentCallbackAttribution::verify);
    }

    private static Plan verify(Unit unit, boolean legacy) {
        var declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        var owner = (TypeElement) unit.element(declaration);
        require(declaration.getKind() == Tree.Kind.INTERFACE && owner.getModifiers().contains(Modifier.PUBLIC) &&
            declaration.getModifiers().getAnnotations().isEmpty() && declaration.getExtendsClause() == null &&
            declaration.getImplementsClause().isEmpty() && declaration.getTypeParameters().isEmpty(),
            "Only a complete, independent public callback interface is covered");
        var entity = unit.binary(legacy ? "net.minecraft.entity.EntityLivingBase" : LIVING);
        var slot = unit.binary(legacy ? "net.minecraft.inventory.EntityEquipmentSlot" : SLOT);
        var stack = unit.binary(STACK);
        require(entity.getKind() == ElementKind.CLASS && entity.getModifiers().contains(Modifier.ABSTRACT) &&
            unit.task().getTypes().asElement(entity.getSuperclass()).equals(unit.binary("net.minecraft.entity.Entity")) &&
            stack.getKind() == ElementKind.CLASS && slot.getKind() == ElementKind.ENUM &&
            slot.getEnclosedElements().stream().filter(e -> e.getKind() == ElementKind.ENUM_CONSTANT)
                .map(e -> e.getSimpleName().toString()).toList().equals(LABELS),
            "Expected native entity hierarchy and six canonical equipment slots");

        var names = Map.of(entity, LIVING, stack, STACK, slot, SLOT);
        var edits = new ArrayList<Edit>();
        var proof = new ArrayList<String>();
        var imports = new HashSet<Element>();
        for (var entry : unit.declarations().getImports()) {
            var node = entry.getQualifiedIdentifier();
            var type = unit.element(node);
            require(!entry.isStatic() && names.containsKey(type) && imports.add(type),
                "Only direct imports of the three callback roles are supported");
            if (legacy && !type.equals(stack)) edits.add(unit.span(node, type.toString(), names.get(type)));
        }
        require(imports.equals(names.keySet()), "Incomplete native equipment role imports");
        proof.add("interface:" + owner.getQualifiedName());
        var methods = new HashSet<String>();
        var roles = List.of(entity, stack, slot);
        for (var member : declaration.getMembers()) {
            require(member instanceof MethodTree, "No callback state or nested types");
            var method = (MethodTree) member;
            var op = (ExecutableElement) unit.element(member);
            String name = op.getSimpleName().toString();
            require(methods.add(name) && op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) &&
                method.getBody() == null && method.getDefaultValue() == null && method.getReceiverParameter() == null &&
                method.getThrows().isEmpty() && !op.isVarArgs() && op.getTypeParameters().isEmpty() &&
                method.getModifiers().getAnnotations().isEmpty() && op.getReturnType().getKind() == TypeKind.VOID &&
                method.getReturnType() instanceof PrimitiveTypeTree && method.getParameters().size() == roles.size(),
                "Only abstract void equipment notifications are supported");
            for (int i = 0; i < roles.size(); i++) {
                var parameter = method.getParameters().get(i);
                var expected = roles.get(i);
                var node = parameter.getType();
                require(node instanceof IdentifierTree && expected.equals(unit.element(node)) &&
                    parameter.getModifiers().getAnnotations().isEmpty() &&
                    unit.task().getTypes().isSameType(op.getParameters().get(i).asType(), expected.asType()),
                    "Expected ordered living entity, item stack and equipment slot parameters");
                if (legacy && !expected.equals(stack)) {
                    var next = names.get(expected);
                    edits.add(unit.span(node, expected.getSimpleName().toString(), next.substring(next.lastIndexOf('.') + 1)));
                }
            }
            proof.add("callback:" + name + ":" + LIVING + "," + STACK + "," + SLOT + "->void");
        }
        require(!methods.isEmpty(), "No native equipment notification found");
        return new Plan(List.copyOf(edits), List.copyOf(proof));
    }
}
