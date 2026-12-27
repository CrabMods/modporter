package com.modporter.rules.fabric1182toforge1182;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;

import java.util.Map;

import static com.modporter.rules.fabric1182toforge1182.Entrypoints.require;
import static com.modporter.rules.fabric1182toforge1182.FabricApi.API;
import static com.modporter.rules.fabric1182toforge1182.FabricApi.receiver;
import static com.modporter.rules.fabric1182toforge1182.SourceEdits.raw;

/** Outbound play packets only. Neither registration nor channel negotiation is inferred. */
final class Networking {
    static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    static final String BUFFER = "net.minecraft.network.FriendlyByteBuf";
    static final String PLAYER = "net.minecraft.server.level.ServerPlayer";
    private static final String RULE = "networking";
    private final Map<String, String> imports;
    private final SourceEdits edits;
    private final boolean client;
    private final boolean yarn;

    Networking(Map<String, String> imports, SourceEdits edits, boolean client, boolean yarn) {
        this.imports = imports;
        this.edits = edits;
        this.client = client;
        this.yarn = yarn;
    }

    void transform(ClassOrInterfaceDeclaration clazz) {
        for (var method : clazz.getMethods()) {
            for (var call : method.findAll(MethodCallExpr.class)) {
                switch (receiver(call)) {
                    case "PacketByteBufs" -> {
                        // A buffer directly inside send is owned by the enclosing edit.
                        if (call.getParentNode().orElseThrow() instanceof MethodCallExpr parent &&
                                isSender(parent)) continue;
                        edits.rewrite(call, RULE, buffer(call));
                    }
                    case "ServerPlayNetworking", "ClientPlayNetworking" -> send(clazz, method, call);
                    default -> { /* unrelated owner */ }
                }
            }
        }
    }

    private boolean isSender(MethodCallExpr call) {
        return receiver(call).equals("ServerPlayNetworking") || receiver(call).equals("ClientPlayNetworking");
    }

    private String buffer(MethodCallExpr call) {
        require(!yarn && (API + "networking.v1.PacketByteBufs").equals(imports.get("PacketByteBufs")) &&
                call.getNameAsString().equals("create") && call.getArguments().isEmpty() && call.getTypeArguments().isEmpty(),
                call, RULE, "Expected official-mapped PacketByteBufs.create()");
        return "new " + BUFFER + "(io.netty.buffer.Unpooled.buffer())";
    }

    private void send(ClassOrInterfaceDeclaration clazz, MethodDeclaration method, MethodCallExpr call) {
        String owner = client ? "ClientPlayNetworking" : "ServerPlayNetworking";
        String expected = API + (client ? "client." : "") + "networking.v1." + owner;
        var statement = call.getParentNode().orElseThrow();
        require(!yarn && owner.equals(receiver(call)) && expected.equals(imports.get(owner)) &&
                call.getNameAsString().equals("send") && call.getArguments().size() == (client ? 2 : 3) &&
                call.getTypeArguments().isEmpty() && statement instanceof ExpressionStmt &&
                method.getBody().isPresent() && statement.getParentNode().orElseThrow() == method.getBody().orElseThrow(),
                call, RULE, "Expected a direct side-specific send in a method body");

        // Materialize *all* arguments before touching the connection. In particular
        // a throwing buffer factory must run before dereferencing a null player.
        StringBuilder block = new StringBuilder("{ ");
        int index = 0;
        if (!client) capture(block, clazz, method, call.getArgument(index++), PLAYER, "mpPlayer");
        capture(block, clazz, method, call.getArgument(index++), LOCATION, "mpChannel");
        capture(block, clazz, method, call.getArgument(index), BUFFER, "mpData");
        String connection = client ? "net.minecraft.client.Minecraft.getInstance().getConnection()" : "mpPlayer.connection";
        String packet = client ? "ServerboundCustomPayloadPacket" : "ClientboundCustomPayloadPacket";
        block.append(connection).append(".send(new net.minecraft.network.protocol.game.").append(packet)
                .append("(mpChannel, mpData)); }");
        edits.rewrite(statement, RULE, block.toString());
    }

    private void capture(StringBuilder block, ClassOrInterfaceDeclaration clazz, MethodDeclaration method,
                         Expression arg, String type, String name) {
        String simple = type.substring(type.lastIndexOf('.') + 1);
        String value;
        if (type.equals(BUFFER) && arg.isMethodCallExpr() && receiver(arg.asMethodCallExpr()).equals("PacketByteBufs")) {
            value = buffer(arg.asMethodCallExpr());
        } else {
            require(type.equals(imports.get(simple)), arg, RULE, "Unproven packet argument type " + type);
            if (arg.isNameExpr()) {
                var params = method.getParameters().stream().filter(p ->
                        p.getNameAsString().equals(arg.asNameExpr().getNameAsString())).toList();
                require(params.size() == 1 && !params.get(0).isVarArgs() &&
                        params.get(0).getType().asString().equals(simple), arg, RULE,
                        "Expected this method's exact " + simple + " parameter");
            } else {
                require(arg.isMethodCallExpr(), arg, RULE, "Unproven packet argument");
                var factory = arg.asMethodCallExpr();
                var candidates = clazz.getMethodsByName(factory.getNameAsString());
                require(factory.getScope().isEmpty() && factory.getArguments().isEmpty() && factory.getTypeArguments().isEmpty() &&
                        candidates.size() == 1 && candidates.get(0).isStatic() && candidates.get(0).getParameters().isEmpty() &&
                        candidates.get(0).getBody().isPresent() && candidates.get(0).getType().asString().equals(simple),
                        arg, RULE, "Expected a unique local static factory returning " + simple);
            }
            value = raw(arg);
        }
        block.append("final ").append(type).append(' ').append(name).append(" = ").append(value).append("; ");
    }
}
