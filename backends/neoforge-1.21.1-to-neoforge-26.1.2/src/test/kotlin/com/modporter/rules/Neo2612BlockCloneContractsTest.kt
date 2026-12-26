package com.modporter.rules

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612BlockCloneContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612BlockCloneContractsTest {
    @TempDir lateinit var temp: Path

    private fun source(hitUse: Boolean = false, directSensitiveCall: Boolean = false) = """
        package example;
        class Frost extends net.minecraft.world.level.block.Block {
            @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                return net.minecraft.world.item.ItemStack.EMPTY;
            }
            @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.phys.HitResult hit, net.minecraft.world.level.LevelReader level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.entity.player.Player player) {
                ${if (hitUse) "hit.toString();" else ""}
                return getCloneItemStack(level, pos, state);
            }
            ${if (directSensitiveCall) "net.minecraft.world.item.ItemStack direct(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.phys.HitResult h, net.minecraft.world.level.LevelReader l, net.minecraft.core.BlockPos p, net.minecraft.world.entity.player.Player player) { return this.getCloneItemStack(s,h,l,p,player); }" else ""}
        }
        class Calls {
            net.minecraft.world.item.ItemStack copy(net.minecraft.world.level.block.Block block,
                    net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos,
                    net.minecraft.world.level.block.state.BlockState state) {
                return block.getCloneItemStack(level, pos, state);
            }
        }
    """

    @Test fun `clone hooks retain bodies and parameters while calls append includeData false`() {
        val fixture = blockMigrationFixture(temp, "clone", mapOf("example/CloneHooks.java" to source()))
        val unit = fixture.units.single()
        val methods = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "getCloneItemStack" }
        val three = methods.single { it.parameters.size == 3 }
        val sensitive = methods.single { it.parameters.size == 5 }
        val threeBody = three.body.orElseThrow()
        val sensitiveBody = sensitive.body.orElseThrow()
        val threeParameters = three.parameters.toList()
        val sensitiveParameters = sensitive.parameters.toList()
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getCloneItemStack" }
        val nested = calls.single { it.scope.isEmpty }
        val native = calls.single { it.scope.isPresent }
        val nestedArguments = nested.arguments.toList()
        val nativeArguments = native.arguments.toList()
        val nativeReceiver = native.scope.orElseThrow()
        val mixins = Neo2612GeneratedMixins()

        val planner = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }
        val printed = fixture.printed().single()
        assertPrintMatches(unit, printed)

        assertSame(threeBody, three.body.orElseThrow())
        assertEquals(4, three.parameters.size)
        threeParameters.forEachIndexed { index, parameter -> assertSame(parameter, three.parameters[index]) }
        assertEquals("boolean", three.parameters.last().typeAsString)
        assertSame(sensitiveBody, sensitive.body.orElseThrow())
        assertEquals(5, sensitive.parameters.size)
        assertSame(sensitiveParameters[2], sensitive.parameters[0])
        assertSame(sensitiveParameters[3], sensitive.parameters[1])
        assertSame(sensitiveParameters[0], sensitive.parameters[2])
        assertEquals("boolean", sensitive.parameters[3].typeAsString)
        assertSame(sensitiveParameters[4], sensitive.parameters[4])

        assertEquals(4, nested.arguments.size)
        nestedArguments.forEachIndexed { index, argument -> assertSame(argument, nested.arguments[index]) }
        assertTrue(nested.arguments.last() is BooleanLiteralExpr && !(nested.arguments.last() as BooleanLiteralExpr).value)
        assertEquals(4, native.arguments.size)
        nativeArguments.forEachIndexed { index, argument -> assertSame(argument, native.arguments[index]) }
        assertTrue(native.arguments.last() is BooleanLiteralExpr && !(native.arguments.last() as BooleanLiteralExpr).value)
        assertTrue(planner.generated().isEmpty())
        val bridge = mixins.registered(fixture.root).single()
        assertEquals("net.minecraft.world.level.block.state.BlockBehaviour", bridge.target)
        assertEquals("d737175c80c05a80276f994249b7a494c129d8c2e8cbd41317a7a640e422a663", bridge.targetSourceSha256)
        assertTrue(bridge.source.contains("@Invoker(\"getCloneItemStack\")"), bridge.source)
        assertTrue(nested.nameAsString.contains("cloneItem") && native.nameAsString.contains("cloneItem"), printed)
        assertTrue(printed.contains("LegacyBlockCloneInvoker"), printed)
        assertTrue(native.scope.orElseThrow().toString().contains("block"), printed)
        assertSame(unit, nativeReceiver.findCompilationUnit().orElse(null))


        val before = fixture.printed().single()
        val second = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
        assertEquals(before, fixture.printed().single())
    }

    @Test fun `used HitResult and direct sensitive callers refuse before mutation`() {
        val hit = blockMigrationFixture(temp, "hit", mapOf("example/Hit.java" to source(hitUse = true)))
        val hitBefore = hit.printed().single()
        assertFailsWith<IllegalArgumentException> {
            Neo2612BlockCloneContracts(hit.root, hit.units, hit.solver, Neo2612GeneratedMixins())
        }
        assertEquals(hitBefore, hit.printed().single())

        val caller = blockMigrationFixture(temp, "caller", mapOf("example/Caller.java" to source(directSensitiveCall = true)))
        assertFailsWith<IllegalArgumentException> {
            Neo2612BlockCloneContracts(caller.root, caller.units, caller.solver, Neo2612GeneratedMixins())
        }
    }

    @Test fun `native pick retains its source face branch and exact super forwarding`() {
        val fixture = blockMigrationFixture(temp, "pick-face", mapOf("example/FacePick.java" to """
            package example;
            import net.minecraft.world.phys.BlockHitResult;
            import net.minecraft.world.phys.HitResult;
            import net.minecraft.core.Direction;
            class FacePick extends net.minecraft.world.level.block.Block {
                @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.block.state.BlockState state,
                    HitResult hit, net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos,
                    net.minecraft.world.entity.player.Player player) {
                    if (hit instanceof BlockHitResult)
                        if (((BlockHitResult) hit).getDirection() == Direction.UP) return net.minecraft.world.item.ItemStack.EMPTY;
                    return super.getCloneItemStack(state, hit, level, pos, player);
                }
            }
        """))
        val unit = fixture.units.single()
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        rule.plan(unit).forEach { it() }
        rule.lateActions(unit).forEach { it() }
        val output = rule.printed(unit, fixture.printed().single())
        assertPrintMatches(unit, output)
        assertTrue(output.contains("LegacyPickFace.UsesFace"), output)
        assertTrue(output.contains("LegacyPickFace.face(level, pos, player)"), output)
        assertTrue(output.contains("if (modporterPickFace != null)"), output)
        assertTrue(output.contains("if (modporterPickFace == Direction.UP)"), output)
        assertTrue(output.contains("super.getCloneItemStack(level, pos, state, includeData, player)"), output)
        assertTrue(mixins.registered(fixture.root).single().source.contains("NetworkRegistry.hasChannel"))
        assertTrue(rule.generated().values.single().contains("player.connection.handlePickItemFromBlock"))
    }

    @Test fun `legacy clone method references and super calls fail closed`() {
        val reference = blockMigrationFixture(temp, "reference", mapOf("example/Reference.java" to """
            package example;
            class Reference { Object capture(net.minecraft.world.level.block.Block block) { return block::getCloneItemStack; } }
        """))
        assertFailsWith<IllegalArgumentException> {
            Neo2612BlockCloneContracts(reference.root, reference.units, reference.solver, Neo2612GeneratedMixins())
        }

        val superCall = blockMigrationFixture(temp, "superclone", mapOf("example/SuperClone.java" to """
            package example;
            class SuperClone extends net.minecraft.world.level.block.Block {
                net.minecraft.world.item.ItemStack helper(net.minecraft.world.level.LevelReader l,
                    net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s) { return super.getCloneItemStack(l,p,s); }
            }
        """))
        assertFailsWith<IllegalArgumentException> {
            Neo2612BlockCloneContracts(superCall.root, superCall.units, superCall.solver, Neo2612GeneratedMixins())
        }
    }

    @Test fun `three-argument clone hook super call forwards includeData without invoker mixin`() {
        val fixture = blockMigrationFixture(temp, "three-super", mapOf("example/SuperThreeClone.java" to """
            package example;
            class SuperThreeClone extends net.minecraft.world.level.block.Block {
                @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader level,
                        net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    return super.getCloneItemStack(level, pos, state);
                }
            }
        """))
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        fixture.units.forEach { rule.plan(it).forEach { action -> action() } }
        val printed = fixture.printed().single()
        val normalized = printed.replace(Regex("\\s+"), " ")
        assertTrue(normalized.contains("getCloneItemStack(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean includeData)"), printed)
        assertTrue(printed.contains("return super.getCloneItemStack(level, pos, state, includeData);"), printed)
        assertTrue(mixins.registered(fixture.root).isEmpty())
        val before = fixture.printed().single()
        val second = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
        assertEquals(before, fixture.printed().single())
    }

    @Test fun `unannotated semantic BlockBehaviour clone overrides transport super calls and sibling delegation while non-block helpers stay untouched`() {
        val fixture = blockMigrationFixture(temp, "semantic-override", mapOf(
            "example/Vault.java" to """
                package example;
                class Vault extends net.minecraft.world.level.block.Block {
                    public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader level,
                            net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                        return super.getCloneItemStack(level, pos, state);
                    }
                    @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.phys.HitResult hit, net.minecraft.world.level.LevelReader level,
                            net.minecraft.core.BlockPos pos, net.minecraft.world.entity.player.Player player) {
                        return getCloneItemStack(level, pos, state);
                    }
                }
            """,
            "example/Plain.java" to """
                package example;
                class Plain {
                    public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader l,
                            net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s) {
                        return net.minecraft.world.item.ItemStack.EMPTY;
                    }
                }
            """
        ))
        val mixins = Neo2612GeneratedMixins()
        val planner = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        val plainBefore = fixture.printed()[1]
        assertTrue(planner.plan(fixture.units[1]).isEmpty())
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }
        val vaultPrinted = fixture.printed()[0]
        val normalized = vaultPrinted.replace(Regex("\\s+"), " ").replace("( ", "(").replace(" )", ")")
        assertTrue(normalized.contains("getCloneItemStack(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean includeData)"), vaultPrinted)
        assertTrue(vaultPrinted.contains("return super.getCloneItemStack(level, pos, state, includeData);"), vaultPrinted)
        assertTrue(vaultPrinted.contains("LegacyBlockCloneInvoker"), vaultPrinted)
        assertTrue(normalized.contains("getCloneItemStack(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean includeData, net.minecraft.world.entity.player.Player player)"), vaultPrinted)
        assertEquals(plainBefore, fixture.printed()[1])

        val second = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, mixins)
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
        assertEquals(vaultPrinted, fixture.printed()[0])
    }

    @Test fun `unannotated authored overload remains untouched`() {
        val fixture = blockMigrationFixture(temp, "unannotated", mapOf("example/Cleaver.java" to """
            package example;
            class Cleaver extends net.minecraft.world.level.block.Block {
                public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.BlockGetter level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }
            }
        """))
        val before = fixture.printed().single()
        val planner = Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
        assertTrue(fixture.units.flatMap { planner.plan(it) }.isEmpty())
        assertEquals(before, fixture.printed().single())
        assertTrue(planner.notes().isEmpty())
    }

    @Test fun `existing target clone overload refuses`() {
        val fixture = blockMigrationFixture(temp, "collision", mapOf("example/Collision.java" to """
            package example;
            class Collision extends net.minecraft.world.level.block.Block {
                @Override public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader l,
                    net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s) { return net.minecraft.world.item.ItemStack.EMPTY; }
                public net.minecraft.world.item.ItemStack getCloneItemStack(net.minecraft.world.level.LevelReader l,
                    net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s, boolean includeData) { return net.minecraft.world.item.ItemStack.EMPTY; }
            }
        """))
        assertFailsWith<IllegalArgumentException> {
            Neo2612BlockCloneContracts(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
        }
    }
}
