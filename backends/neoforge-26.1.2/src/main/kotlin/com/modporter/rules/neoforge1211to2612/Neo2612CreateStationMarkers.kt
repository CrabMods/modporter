package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Keep Create's station markers in the native map codec and render submission. */
internal class Neo2612CreateStationMarkers(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (owner.fullyQualifiedName.orElse("")) {
            "com.simibubi.create.ModPorterMapDecorationRenderers" -> listOf(adapter(unit, owner))
            "com.simibubi.create.foundation.map.CustomRenderedMapDecoration" -> listOf(contract(unit, owner.getMethodsByName("render").single()))
            "com.simibubi.create.content.trains.station.StationMarker" -> listOf(marker(unit, owner))
            "com.simibubi.create.content.trains.station.StationMapData" -> listOf(stationData(owner))
            "com.simibubi.create.foundation.mixin.MapItemSavedDataMixin" -> listOf(mapPersistence(unit, owner))
            else -> emptyList()
        }
    }

    private fun stationData(owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.getMethodsByName("addStationMarker").size == 1)
        val tags = StaticJavaParser.parseMethodDeclaration("net.minecraft.nbt.ListTag modporter\$stationMarkerTags();")
        return { owner.addMember(tags) }
    }

    private fun mapPersistence(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val load = owner.getMethodsByName("create\$onLoad").single()
        val save = owner.getMethodsByName("create\$onSave").single()
        require(load.isStatic && !save.isStatic && listOf(load, save).all {
            it.parameters.size == 3 && it.getParameter(0).typeAsString == "CompoundTag" && it.isAnnotationPresent("Inject")
        })
        val loadReturn = load.body.orElseThrow().statements.first()
        val saveOutput = save.body.orElseThrow().statements.last()
        require(loadReturn.toString() == "MapItemSavedData mapData = cir.getReturnValue();" &&
            saveOutput.toString() == "compound.put(STATION_MARKERS_KEY, listTag);")
        val shadow = StaticJavaParser.parseBodyDeclaration("""
    @Shadow @Final @org.spongepowered.asm.mixin.Mutable
    public static com.mojang.serialization.Codec<MapItemSavedData> CODEC;
        """.trimIndent())
        val codec = StaticJavaParser.parseMethodDeclaration("""
            @Inject(method = "<clinit>", at = @At("TAIL"))
            private static void create${'$'}stationMarkerCodec(CallbackInfo ci) {
                CODEC = com.mojang.serialization.Codec.mapPair(
                    com.mojang.serialization.MapCodec.assumeMapUnsafe(CODEC),
                    com.mojang.serialization.Codec.PASSTHROUGH.optionalFieldOf(STATION_MARKERS_KEY))
                    .xmap(pair -> {
                        MapItemSavedData data = pair.getFirst();
                        pair.getSecond().ifPresent(markers -> {
                            CompoundTag compound = new CompoundTag();
                            compound.put(STATION_MARKERS_KEY, markers.convert(net.minecraft.nbt.NbtOps.INSTANCE).getValue());
                            create${'$'}onLoad(data, compound);
                        });
                        return data;
                    }, data -> com.mojang.datafixers.util.Pair.of(data,
                        java.util.Optional.of(new com.mojang.serialization.Dynamic<>(net.minecraft.nbt.NbtOps.INSTANCE,
                            ((StationMapData) data).modporter${'$'}stationMarkerTags()))))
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

    private fun adapter(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val type = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "StationMarkerDecorationRenderer" }
        val method = type.getMethodsByName("render").single()
        require(method.parameters.map { it.typeAsString } == listOf("MapDecoration", "PoseStack", "MultiBufferSource",
            "MapItemSavedData", "MapDecorationTextureManager", "boolean", "int", "int"))
        val body = method.body.orElseThrow()
        val restore = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "modporter\$fromDecoration" }
        require(restore.arguments.map(Any::toString) == listOf("decoration") &&
            body.statements.last().toString() == "return legacy.render(index);")
        val submit = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "render" && it.arguments.size == 6 }
        require(submit.arguments.map(Any::toString) ==
            listOf("poseStack", "bufferSource", "inItemFrame", "packedLight", "mapData", "index"))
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

    private fun contract(unit: CompilationUnit, method: MethodDeclaration): () -> Unit {
        require(method.parameters.map { it.typeAsString } ==
            listOf("PoseStack", "MultiBufferSource", "boolean", "int", "MapItemSavedData", "int"))
        return {
            method.getParameter(1).setType(COLLECTOR).setName("collector")
            method.getParameter(4).setType(STATE)
            unit.imports.removeIf { it.nameAsString in CONTRACT_IMPORTS }
        }
    }

    private fun marker(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val type = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "Decoration" }
        val method = type.getMethodsByName("render").single { it.parameters.size == 6 }
        val signature = contract(unit, method)
        val body = method.body.orElseThrow()
        val buffer = body.statements.single { it.toString() == "VertexConsumer buffer = bufferSource.getBuffer(RenderType.text(TEXTURE));" }
        val matrix = body.statements.single { it.toString() == "Matrix4f mat = poseStack.last().pose();" }
        val quads = body.statements.filterIsInstance<ExpressionStmt>().filter { it.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString == "addVertex" } }
        require(quads.size == 4 && body.statements.containsAll(quads))
        val vertices = quads.map { it.findAll(MethodCallExpr::class.java).single { c -> c.nameAsString == "addVertex" } }
        val coordinates = listOf(listOf("-1", "-1"), listOf("-1", "1"), listOf("1", "1"), listOf("1", "-1"))
        require(vertices.map { it.arguments.subList(1, 3).map(Any::toString) } == coordinates &&
            vertices.all { it.getArgument(0).toString() == "mat" && it.getArgument(3).toString() == "zOffset * index" })
        val text = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "drawInBatch" }
        require(text.arguments.size == 10 && text.getArgument(0).toString() == "component" &&
            text.getArgument(9).toString() == "packedLight")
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
