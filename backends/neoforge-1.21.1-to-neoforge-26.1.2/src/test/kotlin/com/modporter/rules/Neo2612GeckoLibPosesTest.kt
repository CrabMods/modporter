// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityQueries
import com.modporter.rules.neoforge1211to2612.Neo2612GeckoLibPoses
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612GeckoLibPosesTest {
    @TempDir lateinit var project: Path

    private fun write(relative: String, text: String): Path = project.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test fun `bound renderer drives inherited poses with captured entity reads and current bone snapshots`() {
        write("gradle.properties", "mod_id=example")
        val symbols = mapOf(
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public boolean onGround() { return true; }
                    public boolean isInWaterOrBubble() { return false; }
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity extends Entity {}
            """,
            "software/bernie/geckolib/animation/AnimationState.java" to """
                package software.bernie.geckolib.animation;
                public class AnimationState<T> {
                    public software.bernie.geckolib.model.data.EntityModelData getData(Object ticket) { return null; }
                }
            """,
            "software/bernie/geckolib/constant/DataTickets.java" to """
                package software.bernie.geckolib.constant;
                public class DataTickets { public static final Object ENTITY_MODEL_DATA = new Object(); }
            """,
            "software/bernie/geckolib/model/data/EntityModelData.java" to """
                package software.bernie.geckolib.model.data;
                public class EntityModelData { public float headPitch() { return 0; } }
            """,
            "software/bernie/geckolib/cache/object/GeoBone.java" to """
                package software.bernie.geckolib.cache.object;
                public class GeoBone { public void setRotX(float x) {} }
            """,
            "software/bernie/geckolib/model/GeoModel.java" to """
                package software.bernie.geckolib.model;
                import java.util.Optional;
                import software.bernie.geckolib.animation.AnimationState;
                import software.bernie.geckolib.cache.object.GeoBone;
                public class GeoModel<T> {
                    public void setCustomAnimations(T entity, long id, AnimationState<T> state) {}
                    public Optional<GeoBone> getBone(String name) { return Optional.empty(); }
                }
            """,
            "software/bernie/geckolib/renderer/GeoEntityRenderer.java" to """
                package software.bernie.geckolib.renderer;
                import software.bernie.geckolib.model.GeoModel;
                public class GeoEntityRenderer<T> {
                    public GeoEntityRenderer(Object ctx, GeoModel<T> model) {}
                }
            """
        )
        for ((path, text) in symbols) write("api/$path", text)
        val input = mapOf(
            "ParentModel.java" to """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import software.bernie.geckolib.animation.AnimationState;
                import software.bernie.geckolib.model.GeoModel;
                public class ParentModel<T extends LivingEntity> extends GeoModel<T> {
                    @Override public void setCustomAnimations(T entity, long id, AnimationState<T> state) {
                        super.setCustomAnimations(entity, id, state);
                        pose(entity, id, state);
                    }
                    protected void pose(T entity, long id, AnimationState<T> state) {}
                }
            """,
            "FinModel.java" to """
                package example;
                import software.bernie.geckolib.animation.AnimationState;
                import software.bernie.geckolib.constant.DataTickets;
                import software.bernie.geckolib.model.data.EntityModelData;
                import software.bernie.geckolib.cache.object.GeoBone;
                import net.minecraft.world.entity.LivingEntity;
                public class FinModel extends ParentModel<LivingEntity> {
                    @Override protected void pose(LivingEntity entity, long id, AnimationState<LivingEntity> state) {
                        if (entity.onGround() || !entity.isInWaterOrBubble()) return;
                        EntityModelData angles = state.getData(DataTickets.ENTITY_MODEL_DATA);
                        GeoBone fin = getBone("fin").orElseThrow();
                        fin.setRotX(angles.headPitch());
                    }
                }
            """,
            "FinRenderer.java" to """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import software.bernie.geckolib.renderer.GeoEntityRenderer;
                public class FinRenderer extends GeoEntityRenderer<LivingEntity> {
                    public FinRenderer(Object ctx) { super(ctx, new FinModel()); }
                }
            """
        )
        val files = input.mapValues { (name, text) -> write("src/main/java/example/$name", text) }
        val api = project.resolve("api")
        val source = project.resolve("src/main/java")
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(source), JavaParserTypeSolver(api))
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val units = files.mapValues { (_, file) -> LexicalPreservingPrinter.setup(parser.parse(file).result.orElseThrow()) }
        val transport = Neo2612GeckoLibPoses(project, units.values)
        val fin = units.getValue("FinModel.java")
        val waterRead = fin.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isInWaterOrBubble" }
        val queries = Neo2612EntityQueries(project, units.values.toList(), solver, Neo2612GeneratedMixins())
        assertTrue(transport.ownsEntityRead(waterRead))
        assertTrue(queries.plan(fin, transport::ownsEntityRead).isEmpty())
        val rewritten = units.mapValues { (_, unit) ->
            transport.plan(unit).forEach { it() }
            LexicalPreservingPrinter.print(unit).also { assertTrue(parser.parse(it).isSuccessful, it) }
        }
        assertContains(rewritten.getValue("ParentModel.java"), "LegacyGeckoEntityModel<T>")
        assertContains(rewritten.getValue("FinModel.java"), "LegacyGeckoEntityModel.Frame entity")
        assertContains(rewritten.getValue("FinModel.java"), "state.entityModelData()")
        assertContains(rewritten.getValue("FinModel.java"), "LegacyGeckoEntityModel.Bone fin")
        assertContains(rewritten.getValue("FinRenderer.java"), "modporterAnimate(pass.renderState(), bones)")
        assertEquals(1, transport.generated().size)
    }
}
