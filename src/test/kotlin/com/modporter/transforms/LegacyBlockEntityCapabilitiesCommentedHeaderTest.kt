package com.modporter.transforms

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.modporter.core.transforms.structural.LegacyBlockEntityCapabilities
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.removeLegacyCapabilityCacheState
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegacyBlockEntityCapabilitiesCommentedHeaderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `comment-split Create chute header retains the runtime capability provider interface`() {
        val sourceRoot = tempDir.resolve("src/main/java/com/example")
        sourceRoot.createDirectories()
        sourceRoot.resolve("ChuteBlockEntity.java").writeText(
            """
            package com.example;

            import com.modporter.generated.example.compat.Capability;
            import com.modporter.generated.example.compat.LazyOptional;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.items.IItemHandler;

            public class // , IAirCurrentSource {
            ChuteBlockEntity extends // , IAirCurrentSource {
            BlockEntity implements // , IAirCurrentSource {
            IHaveGoggleInformation {
                private final LazyOptional<IItemHandler> lazyHandler = LazyOptional.empty();

                public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
                    if (cap == Capabilities.ItemHandler.BLOCK)
                        return lazyHandler.cast();
                    return super.getCapability(cap, side);
                }
            }

            interface IHaveGoggleInformation {
            }
            """.trimIndent()
        )

        val result = LegacyBlockEntityCapabilities.migrate(
            tempDir,
            "example",
            { "com.modporter.generated.example.compat" },
            dryRun = false
        )
        val migrated = sourceRoot.resolve("ChuteBlockEntity.java").readText()
        val unit = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
        ).parse(migrated).result.orElseThrow()
        val chute = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .single { it.nameAsString == "ChuteBlockEntity" }

        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertEquals(
            listOf("IHaveGoggleInformation", "LegacyCapabilityProvider"),
            chute.implementedTypes.map { it.nameAsString }
        )
        assertTrue(migrated.contains("// , IAirCurrentSource {"), migrated)
        assertTrue(migrated.contains("return lazyHandler.cast();"), migrated)
        assertTrue(migrated.contains("return LazyOptional.empty();"), migrated)
        assertTrue(
            migrated.contains("import com.modporter.generated.example.compat.LegacyCapabilityProvider;"),
            migrated
        )
    }

    @Test
    fun `annotated one-and-two-arg forwarding proxy adapts and cache cleanup keeps getter-referenced fields`() {
        val sourceRoot = tempDir.resolve("src/main/java/com/example")
        sourceRoot.createDirectories()
        val compatRoot = tempDir.resolve("src/main/java/com/modporter/generated/example/compat")
        compatRoot.createDirectories()
        compatRoot.resolve("Capability.java").writeText(
            "package com.modporter.generated.example.compat;\npublic class Capability<T> {}\n"
        )
        compatRoot.resolve("LazyOptional.java").writeText(
            "package com.modporter.generated.example.compat;\npublic class LazyOptional<T> { public static <T> LazyOptional<T> empty() { return new LazyOptional<>(); } }\n"
        )

        val proxyFile = sourceRoot.resolve("ProxyBE.java")
        proxyFile.writeText(
            """
            package com.example;

            import com.modporter.generated.example.compat.Capability;
            import com.modporter.generated.example.compat.LazyOptional;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import org.jetbrains.annotations.NotNull;
            import org.jetbrains.annotations.Nullable;

            public class ProxyBE extends BlockEntity {
                @NotNull
                public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
                    if (cap == Capabilities.ItemHandler.BLOCK) {
                        return LazyOptional.empty();
                    }
                    return super.getCapability(cap, side);
                }

                @Override
                @NotNull
                public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap) {
                    return super.getCapability(cap);
                }
            }
            """.trimIndent()
        )

        val result = LegacyBlockEntityCapabilities.migrate(
            tempDir,
            "example",
            { "com.modporter.generated.example.compat" },
            dryRun = false
        )
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        val adapted = proxyFile.readText()
        assertTrue(adapted.contains("implements LegacyCapabilityProvider"), adapted)
        assertTrue(!adapted.contains("@Override"), adapted)
        assertTrue(!adapted.contains("super.getCapability"), adapted)
        assertTrue(adapted.contains("return LazyOptional.empty();"), adapted)

        val ownerSource = """
            package com.example;
            public class OwnerBE {
                private final LazyOptional<Object> keptHolder = LazyOptional.of(() -> this);
                private final LazyOptional<Object> deadHolder = LazyOptional.of(() -> this);
                public LazyOptional<Object> getKeptHolder() { return keptHolder; }
            }
        """.trimIndent()
        val cleaned = StructuralRefactorPass().removeLegacyCapabilityCacheState(
            ownerSource,
            setOf("keptHolder", "deadHolder"),
            ownerClassName = "OwnerBE"
        )
        assertTrue(cleaned.contains("keptHolder"), cleaned)
        assertTrue(!cleaned.contains("deadHolder"), cleaned)
    }

    @Test
    fun `cross-file @Mod constant resolves modId so proxy BlockEntity adapts and withdraws gate`() {
        val base = tempDir.resolve("src/main/java/com/example")
        val libDir = base.resolve("lib")
        val tileDir = base.resolve("tile")
        libDir.createDirectories()
        tileDir.createDirectories()

        libDir.resolve("References.java").writeText(
            """
            package com.example.lib;

            public class References {
                public static final String MODID = "example";
            }
            """.trimIndent()
        )
        base.resolve("ExampleMod.java").writeText(
            """
            package com.example;

            import com.example.lib.References;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.common.Mod;

            @Mod(References.MODID)
            public class ExampleMod {
                public ExampleMod(IEventBus modEventBus) {
                }
            }
            """.trimIndent()
        )
        base.resolve("Reg.java").writeText(
            """
            package com.example;

            import com.example.tile.CenterBE;
            import com.example.tile.ProxyBE;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class Reg {
                public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = null;
                public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CenterBE>> CENTER_BE = null;
                public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ProxyBE>> PROXY_BE = null;
            }
            """.trimIndent()
        )
        val centerFile = tileDir.resolve("CenterBE.java")
        centerFile.writeText(
            """
            package com.example.tile;

            import com.example.Reg;
            import com.modporter.generated.example.compat.Capability;
            import com.modporter.generated.example.compat.LazyOptional;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler;
            import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
            import net.neoforged.neoforge.items.IItemHandler;
            import net.neoforged.neoforge.items.ItemStackHandler;
            import org.jetbrains.annotations.NotNull;
            import org.jetbrains.annotations.Nullable;

            public class CenterBE extends BlockEntity {
                private final FluidTank inputTank = new FluidTank(1000);
                private final ItemStackHandler stackHandler = new ItemStackHandler(1);
                private final LazyOptional<IFluidHandler> inputTankHolder = LazyOptional.of(() -> inputTank);
                private final LazyOptional<IItemHandler> stackHolder = LazyOptional.of(() -> stackHandler);

                public CenterBE(BlockPos pos, BlockState state) {
                    super(Reg.CENTER_BE.get(), pos, state);
                }

                public LazyOptional<IFluidHandler> getInputTankHolder() {
                    return inputTankHolder;
                }

                @NotNull
                public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
                    if (cap == Capabilities.ItemHandler.BLOCK) {
                        return stackHolder.cast();
                    }
                    return super.getCapability(cap, side);
                }
            }
            """.trimIndent()
        )
        val proxyFile = tileDir.resolve("ProxyBE.java")
        proxyFile.writeText(
            """
            package com.example.tile;

            import com.example.Reg;
            import com.modporter.generated.example.compat.Capability;
            import com.modporter.generated.example.compat.LazyOptional;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import org.jetbrains.annotations.NotNull;
            import org.jetbrains.annotations.Nullable;

            public class ProxyBE extends BlockEntity {
                public ProxyBE(BlockPos pos, BlockState state) {
                    super(Reg.PROXY_BE.get(), pos, state);
                }

                @NotNull
                public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
                    BlockPos center = BlockPos.ZERO;
                    if (level != null && level.getBlockEntity(center) instanceof CenterBE be) {
                        if (cap == Capabilities.ItemHandler.BLOCK) {
                            return be.getCapability(cap, side);
                        }
                        if (cap == Capabilities.FluidHandler.BLOCK) {
                            return be.getInputTankHolder().cast();
                        }
                    }
                    return super.getCapability(cap, side);
                }

                @NotNull
                public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap) {
                    BlockPos center = BlockPos.ZERO;
                    if (level != null && level.getBlockEntity(center) instanceof CenterBE be) {
                        if (cap == Capabilities.ItemHandler.BLOCK) {
                            return be.getCapability(cap);
                        }
                        if (cap == Capabilities.FluidHandler.BLOCK) {
                            return be.getInputTankHolder().cast();
                        }
                    }
                    return super.getCapability(cap);
                }
            }
            """.trimIndent()
        )

        val result = StructuralRefactorPass().apply(tempDir)
        val proxyText = proxyFile.readText()
        val centerText = centerFile.readText()

        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(proxyText.contains("implements LegacyCapabilityProvider"), proxyText)
        assertTrue(proxyText.contains("LegacyBlockEntityCapabilityQueries.get(be, cap, side)"), proxyText)
        assertTrue(proxyText.contains("LegacyBlockEntityCapabilityQueries.get(be, cap, null)"), proxyText)
        assertTrue(centerText.contains("inputTankHolder"), centerText)
    }
}
