package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Bound 1.21.1 client calls that changed result shapes or ownership in 26.1.2.
 * The legacy synchronous image is still owned and closed by the calling code. */
internal class Neo2612UiResources {
    private val helpers = mutableSetOf<Path>()

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project))
        return "com.modporter.generated.$owner.v2612.client.LegacyClientImages"
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "DynamicTexture" || creation.arguments.size !in setOf(1, 3)) continue
            val ctor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (ctor.declaringType().qualifiedName != DYNAMIC) continue
            when ((0 until ctor.numberOfParams).map { ctor.getParam(it).type.describe() }) {
                listOf(IMAGE) -> actions += { creation.arguments.addFirst(StaticJavaParser.parseExpression("() -> \"dynamic\"")) }
                listOf("int", "int", "boolean") -> actions += { creation.arguments.addFirst(StringLiteralExpr("dynamic")) }
            }
        }
        for (superCall in unit.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
            if (superCall.isThis || superCall.arguments.size !in setOf(1, 3)) continue
            val ctor = runCatching { Neo2612Resolution.constructor(superCall, types) }.getOrNull() ?: continue
            if (ctor.declaringType().qualifiedName != DYNAMIC) continue
            when ((0 until ctor.numberOfParams).map { ctor.getParam(it).type.describe() }) {
                listOf(IMAGE) -> actions += { superCall.arguments.addFirst(StaticJavaParser.parseExpression("() -> \"dynamic\"")) }
                listOf("int", "int", "boolean") -> actions += { superCall.arguments.addFirst(StringLiteralExpr("dynamic")) }
            }
        }
        var cycleAdapter = false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val receiver = call.scope.orElse(null) ?: continue
            val args = call.arguments
            val name = call.nameAsString
            if (name == "withInitialValue" && args.size == 1 && receiver is MethodCallExpr &&
                receiver.nameAsString == "withValues" && receiver.scope.orElse(null) is ObjectCreationExpr) {
                val builder = receiver.scope.get().asObjectCreationExpr()
                if (builder.type.nameAsString != "Builder" || builder.arguments.size != 1 ||
                    builder.anonymousClassBody.isPresent || receiver.arguments.isEmpty() ||
                    runCatching { builder.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "$CYCLE.Builder") continue
                val type = builder.type.typeArguments.orElse(null)?.singleOrNull() ?: continue
                val owner = unit.types.singleOrNull() as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: continue
                val method = runCatching { Neo2612Resolution.method(receiver, types) }.getOrNull()
                val first = receiver.getArgument(0)
                val listFactory = when {
                    method?.declaringType()?.qualifiedName == "$CYCLE.Builder" && method.hasVariadicParameter() -> "of"
                    method?.numberOfParams == 1 && method.getParam(0).type.describe().substringBefore('<') == "java.util.Collection" -> "copyOf"
                    receiver.arguments.size == 1 && runCatching { first.calculateResolvedType().isArray }.getOrDefault(false) -> "of"
                    else -> continue
                }
                require(owner.getMethodsByName("modporterCycleBuilder").isEmpty()) { "Cycle builder adapter name is already in use" }
                if (!cycleAdapter) {
                    cycleAdapter = true
                    actions += {
                        owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                            private static <V> $CYCLE.Builder<V> modporterCycleBuilder(
                                    java.util.function.Function<V, net.minecraft.network.chat.Component> label,
                                    java.util.List<V> values, V requested) {
                                V initial = requested == null && !values.isEmpty() ? values.getFirst() : requested;
                                return new $CYCLE.Builder<V>(label, () -> initial).withValues(values);
                            }
                        """.trimIndent()))
                    }
                }
                // Evaluate the label, snapshot values and only then read the initial
                // value. Passing the old getter as the target supplier would repeat it.
                actions += {
                    val values = MethodCallExpr(StaticJavaParser.parseExpression("java.util.List"), listFactory)
                    values.setTypeArguments(type.clone())
                    receiver.arguments.forEach { values.addArgument(it.clone()) }
                    val adapter = MethodCallExpr(NameExpr(owner.nameAsString), "modporterCycleBuilder")
                    adapter.setTypeArguments(type.clone())
                    adapter.addArgument(builder.getArgument(0).clone()).addArgument(values).addArgument(args[0].clone())
                    check(call.replace(adapter))
                }
                continue
            }
            if (name == "withInitialValue" && args.size == 1 && args[0] is NameExpr) {
                // Move only a stable local, never an effectful expression, across builder calls.
                val initial = args[0] as NameExpr
                val variable = runCatching { initial.resolve().toAst().orElse(null) }.getOrNull()
                val local = (variable as? com.github.javaparser.ast.body.VariableDeclarator)?.parentNode?.orElse(null)
                if ((local as? VariableDeclarationExpr)?.isFinal != true && (variable as? VariableDeclarationExpr)?.isFinal != true) continue
                var chain: Expression = receiver
                while (chain is MethodCallExpr && chain.nameAsString in setOf("displayOnlyValue", "withValues") &&
                    chain.arguments.all { it is NameExpr || it is LiteralExpr }) chain = chain.scope.orElse(null) ?: break
                val builder = chain as? MethodCallExpr ?: continue
                if (builder.nameAsString != "builder" || builder.arguments.size != 1) continue
                val source = builder.scope.orElse(null)?.toString()
                if (!(source == CYCLE || source == "CycleButton" && unit.imports.any { it.nameAsString == CYCLE })) continue
                if (unit.types.any { it.nameAsString == "CycleButton" }) continue
                actions += {
                    builder.addArgument(initial.clone())
                    check(call.replace(receiver))
                }
                continue
            }
            if (name !in setOf("getPixelRGBA", "takeScreenshot", "resizeDisplay", "register", "init", "contains")) continue
            if (name == "init" && (args.size != 3 || receiver !is ThisExpr || args[0].toString() != "this.minecraft")) continue
            if (name == "register" && (args.size != 2 || !args[0].isStringLiteralExpr)) continue
            if (name == "contains" && (args.size != 1 || (receiver as? MethodCallExpr)?.nameAsString != "getRecipeBook")) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val owner = method?.declaringType()?.qualifiedName ?: runCatching {
                Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName
            }.getOrNull() ?: continue
            when {
                name == "init" && owner == "net.minecraft.client.gui.screens.Screen" -> actions += { args.removeAt(0) }
                // A legacy value() call does not prove a target component has a
                // first float or that the float represents an exact integer.
                name == "contains" && owner in setOf("net.minecraft.stats.RecipeBook", "net.minecraft.stats.ServerRecipeBook") &&
                    (method?.getParam(0)?.type?.describe()?.substringBefore('<') == HOLDER ||
                        runCatching { args[0].calculateResolvedType().asReferenceType().qualifiedName }.getOrNull() == HOLDER) -> {
                    actions += { call.setArgument(0, MethodCallExpr(args[0].clone(), "id")) }
                }
                name == "resizeDisplay" && owner == "net.minecraft.client.Minecraft" && args.isEmpty() ->
                    actions += { call.setName("resizeGui") }
                name == "getPixelRGBA" && owner == IMAGE && args.size == 2 -> actions += {
                    val pixel = call.clone().setName("getPixel")
                    check(call.replace(MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.util.ARGB"), "toABGR").addArgument(pixel)))
                }
                name == "takeScreenshot" && owner == "net.minecraft.client.Screenshot" && args.size == 1 -> {
                    helpers.add(project)
                    actions += { call.setScope(StaticJavaParser.parseExpression(helper(project))) }
                }
                name == "register" && owner == "net.minecraft.client.renderer.texture.TextureManager" &&
                    method?.getParam(1)?.type?.describe() == DYNAMIC -> {
                    helpers.add(project)
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(helper(project)))
                        call.arguments.addFirst(receiver)
                    }
                }
            }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in helpers) return emptyMap()
        val qualified = helper(project)
        val pkg = qualified.substringBeforeLast('.')
        val path = "src/main/java/" + qualified.replace('.', '/') + ".java"
        return mapOf(project.resolve(path) to """
            // SPDX-License-Identifier: Apache-2.0
            package $pkg;

            import com.mojang.blaze3d.buffers.GpuBuffer;
            import com.mojang.blaze3d.pipeline.RenderTarget;
            import com.mojang.blaze3d.platform.NativeImage;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.renderer.texture.DynamicTexture;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.resources.Identifier;

            public final class LegacyClientImages {
                private static final java.util.Map<TextureManager, java.util.Map<String, Integer>> COUNTERS =
                    new java.util.WeakHashMap<>();

                private LegacyClientImages() {}

                public static synchronized Identifier register(TextureManager manager, String prefix, DynamicTexture texture) {
                    int index = COUNTERS.computeIfAbsent(manager, key -> new java.util.HashMap<>()).merge(prefix, 1, Integer::sum);
                    Identifier id = Identifier.withDefaultNamespace("dynamic/" + prefix + "_" + index);
                    manager.register(id, texture);
                    return id;
                }

                public static NativeImage takeScreenshot(RenderTarget target) {
                    var source = java.util.Objects.requireNonNull(target.getColorTexture());
                    int width = target.width;
                    int height = target.height;
                    int stride = source.getFormat().pixelSize();
                    if (stride != 4) throw new IllegalArgumentException("Expected a four-byte color texture");
                    var device = RenderSystem.getDevice();
                    var encoder = device.createCommandEncoder();
                    try (var buffer = device.createBuffer(() -> "Image readback",
                            GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, (long) width * height * stride)) {
                        encoder.copyTextureToBuffer(source, buffer, 0L, () -> {}, 0);
                        try (var fence = encoder.createFence()) {
                            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
                            while (!fence.awaitCompletion(1_000_000L)) {
                                if (System.nanoTime() >= deadline) throw new IllegalStateException("Image readback timed out");
                            }
                        }
                        try (var view = encoder.mapBuffer(buffer, true, false)) {
                            NativeImage image = new NativeImage(width, height, false);
                            try {
                                var data = view.data();
                                for (int y = 0; y < height; y++) {
                                    for (int x = 0; x < width; x++) {
                                        image.setPixelABGR(x, height - y - 1, data.getInt((x + y * width) * stride) | 0xff000000);
                                    }
                                }
                                return image;
                            } catch (RuntimeException | Error failure) {
                                image.close();
                                throw failure;
                            }
                        }
                    }
                }
            }
        """.trimIndent() + "\n")
    }

    private companion object {
        const val IMAGE = "com.mojang.blaze3d.platform.NativeImage"
        const val DYNAMIC = "net.minecraft.client.renderer.texture.DynamicTexture"
        const val CYCLE = "net.minecraft.client.gui.components.CycleButton"
        const val HOLDER = "net.minecraft.world.item.crafting.RecipeHolder"
    }
}
