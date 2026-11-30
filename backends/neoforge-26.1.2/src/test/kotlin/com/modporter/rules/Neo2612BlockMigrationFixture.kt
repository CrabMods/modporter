package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

internal data class Neo2612BlockMigrationFixture(
    val root: Path,
    val units: List<CompilationUnit>,
    val solver: CombinedTypeSolver
) {
    fun printed(): List<String> = units.map { LexicalPreservingPrinter.print(it) }
}

internal fun blockMigrationFixture(temp: Path, name: String, sources: Map<String, String>): Neo2612BlockMigrationFixture {
    val root = temp.resolve(name).createDirectories()
    root.resolve("gradle.properties").writeText("mod_id=example\n")
    val api = root.resolve("api")
    val sourceRoot = root.resolve("src/main/java")
    blockMigrationApi().forEach { (relative, text) ->
        api.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    }
    val files = sources.map { (relative, text) ->
        sourceRoot.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    }
    val solver = CombinedTypeSolver()
    val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        .setSymbolResolver(JavaSymbolSolver(solver))
    solver.add(JavaParserTypeSolver(api, configuration))
    solver.add(JavaParserTypeSolver(sourceRoot, configuration))
    solver.add(ReflectionTypeSolver())
    val parser = JavaParser(configuration)
    val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
    return Neo2612BlockMigrationFixture(root, units, solver)
}

internal fun assertPrintMatches(unit: CompilationUnit, source: String) {
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    val reparsed = parser.parse(source).result.orElseThrow()
    val intended = parser.parse(unit.toString()).result.orElseThrow()
    assertEquals(intended, reparsed, source)
}

private fun blockMigrationApi(): Map<String, String> = mapOf(
    "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
    "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP }",
    "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY=new ItemStack(); }",
    "net/minecraft/world/phys/HitResult.java" to "package net.minecraft.world.phys; public class HitResult {}",
    "net/minecraft/world/phys/BlockHitResult.java" to "package net.minecraft.world.phys; public class BlockHitResult extends HitResult { public net.minecraft.core.Direction getDirection() { return net.minecraft.core.Direction.UP; } }",
    "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB { public static double lastInflate; public AABB(net.minecraft.core.BlockPos p){} public AABB inflate(double d){lastInflate=d; return this;} }",
    "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
    "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader extends BlockGetter {}",
    "net/minecraft/world/level/LevelAccessor.java" to "package net.minecraft.world.level; public interface LevelAccessor {}",
    "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion {}",
    "net/minecraft/world/level/gameevent/GameEvent.java" to "package net.minecraft.world.level.gameevent; public class GameEvent { public static final GameEvent CONTAINER_OPEN=new GameEvent(),CONTAINER_CLOSE=new GameEvent(); }",
    "net/minecraft/world/entity/InsideBlockEffectApplier.java" to """
        package net.minecraft.world.entity;
        public interface InsideBlockEffectApplier {
            InsideBlockEffectApplier NOOP = new InsideBlockEffectApplier() {
                public void apply() {}
            };
            default void apply() {}
            class StepBasedCollector implements InsideBlockEffectApplier {
                public void advanceStep(int step) { net.minecraft.world.level.Level.trace += ",step" + step; }
                public void applyAndClear(Entity entity) { net.minecraft.world.level.Level.trace += ",clear"; }
            }
        }
    """,
    "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
    "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
    "net/minecraft/world/entity/ContainerUser.java" to "package net.minecraft.world.entity; public interface ContainerUser { boolean hasContainerOpen(net.minecraft.world.level.block.entity.ContainerOpenersCounter c,net.minecraft.core.BlockPos p); double getContainerInteractionRange(); }",
    "net/minecraft/world/level/entity/EntityTypeTest.java" to """
        package net.minecraft.world.level.entity;
        public interface EntityTypeTest<B,T extends B> {
            T tryCast(B value); Class<? extends B> getBaseClass();
            static <B,T extends B> EntityTypeTest<B,T> forClass(Class<T> type) {
                return new EntityTypeTest<>() {
                    public T tryCast(B value) { return type.isInstance(value) ? type.cast(value) : null; }
                    public Class<? extends B> getBaseClass() { return type; }
                };
            }
        }
    """,
    "net/minecraft/world/entity/player/Player.java" to """
        package net.minecraft.world.entity.player;
        public class Player extends net.minecraft.world.entity.LivingEntity implements net.minecraft.world.entity.ContainerUser {
            public final double range; public final boolean owns; public final boolean spectator;
            public Player(){this(7.0,true,false);} public Player(double range,boolean owns,boolean spectator){this.range=range;this.owns=owns;this.spectator=spectator;}
            public double blockInteractionRange(){net.minecraft.world.level.Level.trace += ",range"; return range;}
            public boolean hasContainerOpen(net.minecraft.world.level.block.entity.ContainerOpenersCounter c,net.minecraft.core.BlockPos p){return owns;}
            public double getContainerInteractionRange(){return blockInteractionRange();}
        }
    """,
    "net/minecraft/world/level/Level.java" to """
        package net.minecraft.world.level;
        import java.util.*; import java.util.function.Predicate;
        public class Level implements LevelAccessor, LevelReader {
            public static String trace="";
            public static final List<net.minecraft.world.entity.Entity> entities=new ArrayList<>();
            public void gameEvent(net.minecraft.world.entity.Entity e, net.minecraft.world.level.gameevent.GameEvent g, net.minecraft.core.BlockPos p){trace += ",event";}
            public void scheduleTick(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.Block b, int d){trace += ",tick";}
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntities(net.minecraft.world.level.entity.EntityTypeTest<net.minecraft.world.entity.Entity,T> t, net.minecraft.world.phys.AABB b, Predicate<T> p){
                List<T> result=new ArrayList<>(); for(var entity:entities){T value=t.tryCast(entity); if(value!=null && p.test(value)) result.add(value);} return result;
            }
        }
    """,
    "net/minecraft/server/level/ServerLevel.java" to """
        package net.minecraft.server.level;
        public class ServerLevel extends net.minecraft.world.level.Level {
            public static boolean debug;
            public boolean isDebug(){return debug;}
            public void updateNeighborsAt(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.Block b){trace += ",neighbors";}
        }
    """,
    "net/minecraft/world/level/redstone/Orientation.java" to "package net.minecraft.world.level.redstone; public class Orientation {}",
    "net/minecraft/world/level/block/state/BlockState.java" to """
        package net.minecraft.world.level.block.state;
        public class BlockState {
            public net.minecraft.world.level.block.Block getBlock(){return null;}
            public void entityInside(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.entity.Entity e, net.minecraft.world.entity.InsideBlockEffectApplier a, boolean precise){
                net.minecraft.world.level.Level.trace += ",stateInside";
            }
        }
    """,
    "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
        package net.minecraft.world.level.block.state;
        public class BlockBehaviour {
            protected net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader l, net.minecraft.core.BlockPos p, BlockState s, boolean d){return net.minecraft.world.item.ItemStack.EMPTY;}
            protected void entityInside(BlockState s, net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.entity.Entity e, net.minecraft.world.entity.InsideBlockEffectApplier a, boolean precise){
                net.minecraft.world.level.Level.trace += ",behaviourInside";
            }
            protected void neighborChanged(BlockState s, net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.Block b, net.minecraft.world.level.redstone.Orientation o, boolean m){
                net.minecraft.world.level.Level.trace += ",behaviourNeighbor";
            }
        }
    """,
    "net/neoforged/neoforge/common/extensions/IBlockExtension.java" to """
        package net.neoforged.neoforge.common.extensions;
        public interface IBlockExtension {
            default net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.block.state.BlockState s,
                net.minecraft.world.phys.HitResult hit, net.minecraft.world.level.LevelReader l, net.minecraft.core.BlockPos p,
                net.minecraft.world.entity.player.Player player){return net.minecraft.world.item.ItemStack.EMPTY;}
            default net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader l, net.minecraft.core.BlockPos p,
                net.minecraft.world.level.block.state.BlockState s, boolean d, net.minecraft.world.entity.player.Player player){return net.minecraft.world.item.ItemStack.EMPTY;}
            default boolean onCaughtFire(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.Level l,
                net.minecraft.core.BlockPos p, net.minecraft.core.Direction d, net.minecraft.world.entity.LivingEntity e){return true;}
        }
    """,
    "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour implements net.neoforged.neoforge.common.extensions.IBlockExtension {}",
    "net/minecraft/world/level/block/TntBlock.java" to """
        package net.minecraft.world.level.block;
        public class TntBlock extends Block {
            public boolean onCaughtFire(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.core.Direction d, net.minecraft.world.entity.LivingEntity e){return false;}
            public void wasExploded(net.minecraft.server.level.ServerLevel l, net.minecraft.core.BlockPos p, net.minecraft.world.level.Explosion e){}
        }
    """,
    "net/minecraft/world/level/block/SweetBerryBushBlock.java" to """
        package net.minecraft.world.level.block;
        public class SweetBerryBushBlock extends Block {
            protected void entityInside(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p,
                net.minecraft.world.entity.Entity e, net.minecraft.world.entity.InsideBlockEffectApplier a, boolean precise){}
        }
    """,
    "net/minecraft/world/level/block/entity/ContainerOpenersCounter.java" to """
        package net.minecraft.world.level.block.entity;
        public abstract class ContainerOpenersCounter {
            protected abstract void onOpen(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s);
            protected abstract void onClose(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s);
            protected abstract void openerCountChanged(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s,int a,int b);
            public abstract boolean isOwnContainer(net.minecraft.world.entity.player.Player p);
            public void incrementOpeners(net.minecraft.world.entity.LivingEntity e,net.minecraft.world.level.Level l,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s,double r){}
            public void decrementOpeners(net.minecraft.world.entity.LivingEntity e,net.minecraft.world.level.Level l,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s){}
            public void recheckOpeners(net.minecraft.world.level.Level l,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s){}
            public java.util.List<net.minecraft.world.entity.ContainerUser> getEntitiesWithContainerOpen(net.minecraft.world.level.Level l,net.minecraft.core.BlockPos p){return java.util.List.of();}
            public int getOpenerCount(){return 0;}
        }
    """,
    "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }",
    "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; String[] value() default {}; At at(); }",
    "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
    "org/spongepowered/asm/mixin/injection/Redirect.java" to "package org.spongepowered.asm.mixin.injection; public @interface Redirect { String[] method(); At at(); }",
    "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
    "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<T> extends CallbackInfo {}"
)
