package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class LiquidBlockSupplierOwnershipTest {
    private val pass = StructuralRefactorPass()

    private fun fixture(imports: String = "", tail: String = "", type: String = "LiquidBlock") = """
        package example;
        import net.minecraft.world.level.block.*;
        import net.minecraft.world.level.material.FlowingFluid;
        import java.util.function.Supplier;
        $imports
        class Example {
            Object make(FlowingFluid fluid, Supplier<FlowingFluid> source, Supplier<String> other, Object props) {
                Object direct = new $type(() -> fluid, props);
                Object supplied = new $type(() -> source.get(), props);
                Object wrong = new $type(() -> other.get(), props);
                return new $type(() -> unknown.get(), props);
            }
        }
        $tail
    """.trimIndent()

    @Test
    fun `only proven flowing fluids on vanilla constructors lose their lambda`() {
        for (source in listOf(
            fixture(),
            fixture(imports = "import net.minecraft.world.level.block.LiquidBlock;"),
            fixture(tail = "class LiquidBlock {}", type = "net.minecraft.world.level.block.LiquidBlock")
        )) {
            val expected = source.replace("() -> fluid,", "fluid,").replace("() -> source.get(),", "source.get(),")
            assertEquals(expected, pass.migrateLiquidBlockSupplierLambdaArguments(source))
        }
    }

    @Test
    fun `local and imported shadows override wildcard evidence`() {
        for (source in listOf(
            fixture(tail = "class LiquidBlock {}"),
            fixture(imports = "import example.custom.LiquidBlock;"),
            fixture().replace("class Example {", "class Example { static class LiquidBlock {}"),
            fixture().replace("net.minecraft.world.level.material.FlowingFluid", "example.custom.FlowingFluid"),
            fixture().replace("import net.minecraft.world.level.block.*;", "")
        )) {
            assertEquals(source, pass.migrateLiquidBlockSupplierLambdaArguments(source))
        }
    }
}
