package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Keep custom map decoration markers in the native map codec and render submission. */
internal class Neo2612LegacyStationMarkers {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface && type.getMethodsByName("addStationMarker").size == 1) {
                actions += stationData(type)
            }
            if (isMapPersistenceMixin(type)) {
                mapPersistence(unit, type)?.let { actions += it }
            }
            for (nested in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val adapterRender = nested.getMethodsByName("render").singleOrNull {
                    it.parameters.map { p -> p.typeAsString } == listOf("MapDecoration", "PoseStack", "MultiBufferSource",
                        "MapItemSavedData", "MapDecorationTextureManager", "boolean", "int", "int")
                }
                if (adapterRender != null) {
                    adapter(unit, adapterRender)?.let { actions += it }
                }
            }
            if (type.isInterface) {
                val contractRender = type.getMethodsByName("render").singleOrNull {
                    it.parameters.map { p -> p.typeAsString } ==
                        listOf("PoseStack", "MultiBufferSource", "boolean", "int", "MapItemSavedData", "int")
                }
                if (contractRender != null) {
                    actions += contract(unit, contractRender)
                }
            } else {
                val markerRender = type.getMethodsByName("render").singleOrNull {
                    it.parameters.map { p -> p.typeAsString } ==
                        listOf("PoseStack", "MultiBufferSource", "boolean", "int", "MapItemSavedData", "int")
                }
                if (markerRender != null) {
                    marker(unit, markerRender)?.let { actions += it }
                }
            }
        }
        return actions
    }

    private fun isMapPersistenceMixin(type: ClassOrInterfaceDeclaration): Boolean {
        val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return false
        return mixin.findAll(ClassExpr::class.java).any {
            runCatching { it.type.resolve().describe() == "net.minecraft.world.level.saveddata.maps.MapItemSavedData" }.getOrDefault(false)
        } && type.methods.any { it.nameAsString.endsWith("\$onLoad") } && type.methods.any { it.nameAsString.endsWith("\$onSave") }
    }

    private fun stationData(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val tags = StaticJavaParser.parseMethodDeclaration("net.minecraft.nbt.ListTag modporter\$stationMarkerTags();")
        return { owner.addMember(tags); Unit }
    }

    private fun mapPersistence(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val load = owner.methods.singleOrNull { it.nameAsString.endsWith("\$onLoad") } ?: return null
        val save = owner.methods.singleOrNull { it.nameAsString.endsWith("\$onSave") } ?: return null
        if (!load.isStatic || save.isStatic || listOf(load, save).any {
                it.parameters.size != 3 || it.getParameter(0).typeAsString != "CompoundTag" || !it.isAnnotationPresent("Inject")
            }) return null
        val loadReturn = load.body.orElse(null)?.statements?.firstOrNull() ?: return null
        val saveOutput = save.body.orElse(null)?.statements?.lastOrNull() ?: return null
        val saveCall = (saveOutput as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (loadReturn.toString() != "MapItemSavedData mapData = cir.getReturnValue();" ||
            saveCall.nameAsString != "put" || saveCall.arguments.size != 2 || saveCall.getArgument(1).toString() != "listTag") return null
        val keyExpr = saveCall.getArgument(0).toString()
        val dataInterfaceName = save.findAll(com.github.javaparser.ast.expr.CastExpr::class.java)
            .firstOrNull()?.type?.asString() ?: "StationMapData"
        val shadow = StaticJavaParser.parseBodyDeclaration("""
    @Shadow @Final @org.spongepowered.asm.mixin.Mutable
    public static com.mojang.serialization.Codec<MapItemSavedData> CODEC;
        """.trimIndent())
        val loadMethodName = load.nameAsString
        val codec = StaticJavaParser.parseMethodDeclaration("""
            @Inject(method = "<clinit>", at = @At("TAIL"))
            private static void modporter${'$'}stationMarkerCodec(CallbackInfo ci) {
                CODEC = com.mojang.serialization.Codec.mapPair(
                    com.mojang.serialization.MapCodec.assumeMapUnsafe(CODEC),
                    com.mojang.serialization.Codec.PASSTHROUGH.optionalFieldOf($keyExpr))
                    .xmap(pair -> {
                        MapItemSavedData data = pair.getFirst();
                        pair.getSecond().ifPresent(markers -> {
                            CompoundTag compound = new CompoundTag();
                            compound.put($keyExpr, markers.convert(net.minecraft.nbt.NbtOps.INSTANCE).getValue());
                            $loadMethodName(data, compound);
                        });
                        return data;
                    }, data -> com.mojang.datafixers.util.Pair.of(data,
                        java.util.Optional.of(new com.mojang.serialization.Dynamic<>(net.minecraft.nbt.NbtOps.INSTANCE,
                            (($dataInterfaceName) data).modporter${'$'}stationMarkerTags()))))
                    .codec();
            }
        """.trimIndent())
        return {
            check(load.getAnnotationByName("Inject").orElseThrow().remove())
            check(save.getAnnotationByName("Inject").orElseThrow().remove())
            check(loadReturn.remove())
            load.parameters.clear()
            load.addParameter("MapItemSavedData", "mapData")
            load.addParameter("CompoundTag", "compound")
            save.setName("modporter\$stationMarkerTags").setType("ListTag").parameters.clear()
            save.addMarkerAnnotation("Override")
            check(saveOutput.replace(StaticJavaParser.parseStatement("return listTag;")))
            owner.addMember(shadow)
            owner.addMember(codec)
            unit.imports.removeIf { it.nameAsString == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable" }
        }
    }

    private fun adapter(unit: CompilationUnit, method: MethodDeclaration): (() -> Unit)? {
        val body = method.body.orElse(null) ?: return null
        val restore = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "modporter\$fromDecoration" } ?: return null
        val submit = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "render" && it.arguments.size == 6 } ?: return null
        if (restore.arguments.map(Any::toString) != listOf("decoration") ||
            body.statements.lastOrNull()?.toString() != "return legacy.render(index);" ||
            submit.arguments.map(Any::toString) != listOf("poseStack", "bufferSource", "inItemFrame", "packedLight", "mapData", "index")) {
            return null
        }
        return {
            method.getParameter(0).setType("$STATE.MapDecorationRenderState")
            method.getParameter(2).setType(COLLECTOR).setName("collector")
            method.getParameter(3).setType(STATE)
            method.getParameter(4).setType("net.minecraft.client.renderer.texture.TextureAtlas")
            restore.setArgument(0, expression(
                "new MapDecoration(decoration.type, decoration.x, decoration.y, decoration.rot, java.util.Optional.ofNullable(decoration.name))"))
            submit.setArgument(1, NameExpr("collector"))
            unit.imports.removeIf { it.nameAsString in ADAPTER_IMPORTS }
        }
    }

    private fun contract(unit: CompilationUnit, method: MethodDeclaration): () -> Unit = {
        method.getParameter(1).setType(COLLECTOR).setName("collector")
        method.getParameter(4).setType(STATE)
        unit.imports.removeIf { it.nameAsString in CONTRACT_IMPORTS }
    }

    private fun marker(unit: CompilationUnit, method: MethodDeclaration): (() -> Unit)? {
        val body = method.body.orElse(null) ?: return null
        val buffer = body.statements.singleOrNull { it.toString() == "VertexConsumer buffer = bufferSource.getBuffer(RenderType.text(TEXTURE));" }
            ?: return null
        val matrix = body.statements.singleOrNull { it.toString() == "Matrix4f mat = poseStack.last().pose();" } ?: return null
        val quads = body.statements.filterIsInstance<ExpressionStmt>().filter { it.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString == "addVertex" } }
        if (quads.size != 4) return null
        val vertices = quads.map { it.findAll(MethodCallExpr::class.java).single { c -> c.nameAsString == "addVertex" } }
        val text = method.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "drawInBatch" } ?: return null
        if (text.arguments.size != 10 || text.getArgument(0).toString() != "component" ||
            text.getArgument(9).toString() != "packedLight") return null
        val signature = contract(unit, method)
        return {
            signature()
            check(buffer.remove())
            check(matrix.remove())
            val submission = StaticJavaParser.parseStatement(
                "collector.submitCustomGeometry(poseStack, net.minecraft.client.renderer.rendertype.RenderTypes.text(TEXTURE), (pose, buffer) -> {});")
            val command = submission.asExpressionStmt().expression.asMethodCallExpr()
            val geometry = command.getArgument(2) as LambdaExpr
            val first = body.statements.indexOf(quads.first())
            for ((quad, vertex) in quads.zip(vertices)) {
                vertex.setArgument(0, NameExpr("pose"))
                check(quad.remove())
                geometry.body.asBlockStmt().addStatement(quad)
            }
            body.addStatement(first, submission)
            check(text.replace(expression("collector.order(1).submitText(poseStack, 0.0F, 0.0F, component.getVisualOrderText(), " +
                "false, Font.DisplayMode.NORMAL, packedLight, -1, Integer.MIN_VALUE, 0)")))
            unit.imports.removeIf { it.nameAsString in MARKER_IMPORTS }
        }
    }

    private fun expression(source: String): Expression = StaticJavaParser.parseExpression(source)

    private companion object {
        const val COLLECTOR = "net.minecraft.client.renderer.SubmitNodeCollector"
        const val STATE = "net.minecraft.client.renderer.state.MapRenderState"
        val CONTRACT_IMPORTS = setOf("net.minecraft.client.renderer.MultiBufferSource", "net.minecraft.world.level.saveddata.maps.MapItemSavedData")
        val ADAPTER_IMPORTS = CONTRACT_IMPORTS + "net.minecraft.client.resources.MapDecorationTextureManager"
        val MARKER_IMPORTS = setOf("org.joml.Matrix4f", "com.mojang.blaze3d.vertex.VertexConsumer",
            "net.minecraft.client.renderer.RenderType", "net.minecraft.client.renderer.rendertype.RenderType")
    }
}
