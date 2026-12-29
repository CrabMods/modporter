package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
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
            fixture(imports = "import net.minecraft.world.level.block.LiquidBlock;")
                .replace("class Example", "class Example extends ExternalBase"),
            fixture(type = "net.minecraft.world.level.block.LiquidBlock")
                .replace("class Example", "class Example implements ExternalApi"),
            fixture(tail = "class LiquidBlock {}", type = "net.minecraft.world.level.block.LiquidBlock")
        )) {
            val expected = source.replace("() -> fluid,", "fluid,").replace("() -> source.get(),", "source.get(),")
            assertEquals(expected, pass.migrateLiquidBlockSupplierLambdaArguments(source))
        }
    }

    @Test
    fun `wildcard cannot prove ownership past inherited member types`(@TempDir dir: Path) {
        val base = dir.resolve("Base.java")
        base.writeText("""
            package example;
            import java.util.function.Supplier;
            import net.minecraft.world.level.material.FlowingFluid;
            class Base {
                static class LiquidBlock {
                    LiquidBlock(Supplier<FlowingFluid> source, Object props) {}
                }
            }
        """.trimIndent())
        val child = dir.resolve("Child.java")
        child.writeText("""
            package example;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.material.FlowingFluid;
            class Child extends Base {
                Object make(FlowingFluid fluid, Object props) {
                    return new LiquidBlock(() -> fluid, props);
                }
            }
        """.trimIndent())
        pass.projectValueFacts = ProjectValueFacts.collect(pass, listOf(base, child))
        val source = child.readText()
        assertEquals(source, pass.migrateLiquidBlockSupplierLambdaArguments(source))
        val plain = source.replace(" extends Base", "")
        assertEquals(plain.replace("() -> fluid", "fluid"), pass.migrateLiquidBlockSupplierLambdaArguments(plain))
    }

    @Test
    fun `local and imported shadows override wildcard evidence`() {
        for (source in listOf(
            fixture().replace("class Example", "class Example implements ExternalApi"),
            fixture().replace("class Example", "class Example extends ExternalBase"),
            fixture().replace("class Example", "class Outer extends ExternalBase { class Example") + "\n}",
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
