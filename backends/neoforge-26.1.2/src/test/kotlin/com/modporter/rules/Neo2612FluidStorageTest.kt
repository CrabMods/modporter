package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyWorldFloodFluids
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612FluidStorageTest {
    @TempDir lateinit var temp: Path

    @Test fun `pulley snapshot members are parsed even with the default static parser language level`() {
        val sources = temp.resolve("pulley-api").apply {
            resolve("net/minecraft/world/level/levelgen/structure/BoundingBox.java").apply {
                parent.createDirectories()
                writeText("package net.minecraft.world.level.levelgen.structure; public class BoundingBox {}")
            }
            resolve("net/minecraft/core/BlockPos.java").apply {
                parent.createDirectories()
                writeText("package net.minecraft.core; public class BlockPos {}")
            }
        }
        val sourceFile = sources.resolve("com/example/kinetic/fluids/transfer/FluidManipulationBehaviour.java").apply {
            parent.createDirectories()
            writeText("""
                package com.example.kinetic.fluids.transfer;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.levelgen.structure.BoundingBox;
                public abstract class FluidManipulationBehaviour {
                    private BoundingBox affectedArea;
                    private BlockPos rootPos;
                    private boolean infinite;
                    private boolean counterpartActed;
                    private Object frontier;
                    private Object visited;
                    private int revalidateIn;
                    public void counterpartActed() { counterpartActed = true; }
                }
            """.trimIndent())
        }
        val original = StaticJavaParser.getParserConfiguration()
        StaticJavaParser.setConfiguration(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        try {
            val solver = CombinedTypeSolver(JavaParserTypeSolver(sources), ReflectionTypeSolver())
            val sourceParser = JavaParser(
                ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
                    .setSymbolResolver(JavaSymbolSolver(solver))
            )
            val unit = sourceParser.parse(sourceFile).result.orElseThrow()
            LexicalPreservingPrinter.setup(unit)
            val actions = Neo2612LegacyWorldFloodFluids.plan(unit, "test.LegacyFluidHandler", "test.LegacyHosePulleyJournal")
            assertTrue(actions.isNotEmpty(), "Expected manipulation actions")
            actions.forEach { it() }
            val output = LexicalPreservingPrinter.print(unit)
            val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            assertTrue(targetParser.parse(output).isSuccessful, output)
            assertContains(output, "private record SearchState(")
            assertContains(output, "modporterSnapshotSearch();")
        } finally {
            StaticJavaParser.setConfiguration(original)
        }
    }

    private fun put(root: Path,path: String,text: String)=root.resolve(path).also { it.parent.createDirectories();it.writeText(text.trimIndent()) }
    private fun project(name: String)=temp.resolve(name).createDirectories().also { put(it,"gradle.properties","mod_id=example\n") }
    private fun api(): Path=temp.resolve("api").also { api ->
        if(api.exists())return@also
        mapOf(
            "net/neoforged/neoforge/fluids/capability/IFluidHandler.java" to "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandler {}",
            "net/neoforged/neoforge/fluids/FluidType.java" to "package net.neoforged.neoforge.fluids; public class FluidType { public boolean isLighterThanAir() { return false; } }",
            "net/neoforged/neoforge/fluids/FluidStack.java" to "package net.neoforged.neoforge.fluids; public class FluidStack { public FluidType getFluidType() { return null; } public int getAmount() { return 0; } }",
            "net/neoforged/neoforge/fluids/capability/templates/FluidTank.java" to """
                package net.neoforged.neoforge.fluids.capability.templates;
                import net.neoforged.neoforge.fluids.FluidStack;
                public class FluidTank implements net.neoforged.neoforge.fluids.capability.IFluidHandler {
                    protected FluidStack fluid;
                    protected int capacity;
                    protected java.util.function.Predicate<FluidStack> validator;
                    public FluidTank(int capacity) {}
                    public FluidTank(int capacity,java.util.function.Predicate<FluidStack> validator) {}
                    protected void onContentsChanged() {}
                    public FluidStack getFluid() { return fluid; }
                    public void setFluid(FluidStack stack) { fluid=stack; }
                    public boolean isFluidValid(FluidStack stack) { return true; }
                    public FluidTank setValidator(java.util.function.Predicate<FluidStack> validator) { return this; }
                }
            """,
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP,DOWN }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/neoforged/neoforge/capabilities/BlockCapability.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapability<T,C> {}",
            "net/neoforged/neoforge/capabilities/Capabilities.java" to """
                package net.neoforged.neoforge.capabilities;
                public class Capabilities {
                    public static final class FluidHandler {
                        public static final BlockCapability<net.neoforged.neoforge.fluids.capability.IFluidHandler,net.minecraft.core.Direction> BLOCK=null;
                        public static final Object ITEM=null;
                    }
                }
            """,
            "net/neoforged/neoforge/capabilities/RegisterCapabilitiesEvent.java" to """
                package net.neoforged.neoforge.capabilities;
                public class RegisterCapabilitiesEvent {
                    public <T,C,B> void registerBlockEntity(BlockCapability<T,C> capability,Object type,java.util.function.BiFunction<B,C,T> provider) {}
                }
            """,
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level { public <T,C> T getCapability(net.neoforged.neoforge.capabilities.BlockCapability<T,C> capability,net.minecraft.core.BlockPos pos,C context) { return null; } }
            """,
            "library/Tanks.java" to "package library; public class Tanks { public static net.neoforged.neoforge.fluids.capability.templates.FluidTank create() { return null; } }"
        ).forEach { (name,text)->put(api,name,text) }
    }
    private fun migrate(source: Path):com.modporter.core.pipeline.PassResult {
        val solver=CombinedTypeSolver()
        val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(),config));solver.add(JavaParserTypeSolver(source.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        return Neo2612ApiTypesPass(context,{config},{solver}).apply(source)
    }
    private val declarations="""
        import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
        import net.neoforged.neoforge.fluids.FluidStack;
        import net.neoforged.neoforge.capabilities.Capabilities;
        import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
    """
    @Test fun `fluid item presence uses ItemAccess and a handler that escapes stays refused`() {
        put(api(), "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack { public Object getCapability(Object key) { return null; } }
        """)
        val source = project("presence")
        val file = put(source, "src/main/java/example/Queries.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.capabilities.Capabilities;
            class Queries {
                ItemStack stack() { return null; }
                boolean present() { return stack().getCapability(Capabilities.FluidHandler.ITEM) != null; }
                boolean absent() { return null == (stack().getCapability(Capabilities.FluidHandler.ITEM)); }
            }
        """)
        val accepted = migrate(source)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val text = file.readText()
        StaticJavaParser.parse(text)
        assertContains(text, "LegacyFluidItemPresence.hasCapability(stack());")
        assertContains(text, "!com.modporter.generated.example.v2612.transfer.LegacyFluidItemPresence.hasCapability(stack());")
        val transfer = source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer")
        val bridge = transfer.resolve("LegacyFluidItemPresence.java").readText()
        assertContains(bridge, "!stack.isEmpty() && ItemAccess.forStack(stack).getCapability(Capabilities.Fluid.ITEM) != null")
        assertFalse(transfer.resolve("LegacyFluidHandler.java").exists())

        val escape = project("escape")
        val unsupported = put(escape, "src/main/java/example/Escape.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.capabilities.Capabilities;
            class Escape {
                Object handler(ItemStack stack) { return stack.getCapability(Capabilities.FluidHandler.ITEM); }
            }
        """)
        val before = unsupported.readText()
        val refused = migrate(escape)
        assertTrue(refused.errors.any { "Fluid item capability needs ItemAccess and container identity transport" in it },
            refused.errors.joinToString())
        assertEquals(before, unsupported.readText())
    }

    @Test fun `read-only fluid aliases and detached one-item drain keep their distinct container contracts`() {
        val api = api()
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
            public class ItemStack {
                public IFluidHandlerItem getCapability(Object key) { return null; }
                public ItemStack copy() { return this; }
                public void setCount(int count) {}
            }
        """)
        put(api, "net/neoforged/neoforge/fluids/capability/IFluidHandler.java", """
            package net.neoforged.neoforge.fluids.capability;
            public interface IFluidHandler { enum FluidAction { SIMULATE, EXECUTE } }
        """)
        put(api, "net/neoforged/neoforge/fluids/capability/IFluidHandlerItem.java", """
            package net.neoforged.neoforge.fluids.capability;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.fluids.FluidStack;
            public interface IFluidHandlerItem extends IFluidHandler {
                int getTanks();
                FluidStack getFluidInTank(int index);
                FluidStack drain(int amount, FluidAction action);
                ItemStack getContainer();
            }
        """)
        put(api, "com/modporter/generated/example/compat/LazyOptional.java", """
            package com.modporter.generated.example.compat;
            public final class LazyOptional<T> {
                public static <T> LazyOptional<T> ofNullable(T value) { return null; }
                public T orElse(T fallback) { return fallback; }
                public void ifPresent(java.util.function.Consumer<? super T> consumer) {}
            }
        """)
        val source = project("fluid-consumers")
        val original = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import com.modporter.generated.example.compat.LazyOptional;
            class Containers {
                boolean hasContents(ItemStack stack) {
                    LazyOptional<IFluidHandlerItem> capability = LazyOptional.ofNullable(stack.getCapability(Capabilities.FluidHandler.ITEM));
                    IFluidHandlerItem tank = capability.orElse(null);
                    if (tank == null) return false;
                    for (int i = 0; i < tank.getTanks(); i++) {
                        if (tank.getFluidInTank(i).getAmount() > 0) return true;
                    }
                    return false;
                }
                ItemStack empty(ItemStack stack, FluidAction action) {
                    ItemStack split = stack.copy();
                    split.setCount(1);
                    LazyOptional<IFluidHandlerItem> capability = LazyOptional.ofNullable(split.getCapability(Capabilities.FluidHandler.ITEM));
                    IFluidHandlerItem tank = capability.orElse(null);
                    if (tank == null) return stack;
                    tank.drain(1000, action);
                    return tank.getContainer().copy();
                }
                void inspect(ItemStack stack) {
                    LazyOptional<IFluidHandlerItem> capability = LazyOptional.ofNullable(stack.getCapability(Capabilities.FluidHandler.ITEM));
                    capability.ifPresent(tank -> {
                        for (int i = 0; i < tank.getTanks(); i++) tank.getFluidInTank(i).getAmount();
                    });
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Containers.java", original)
        val accepted = migrate(source)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val text = file.readText()
        StaticJavaParser.parse(text)
        assertEquals(2, Regex("LegacyFluidItemHandler\\.read\\(stack\\)").findAll(text).count(), text)
        assertContains(text, "LegacyFluidItemHandler.detached(split)")
        assertContains(text, "tank.drain(1000, action);")
        assertContains(text, "return tank.getContainer().copy();")

        val shared = project("shared-fluid-container")
        val unsafe = original.replace("return tank.getContainer().copy();", "return split;")
        val unchanged = put(shared, "src/main/java/example/Containers.java", unsafe)
        val result = migrate(shared)
        assertTrue(result.errors.any { "split.getCapability" in it && "container identity" in it }, result.errors.joinToString())
        assertEquals(unsafe, unchanged.readText())
    }

    @Test fun `owned tank factories defer source callbacks and register native providers while queries keep legacy operations`() {
        val source=project("owned")
        val file=put(source,"src/main/java/example/Pot.java","""
            package example;
            $declarations
            class Box<T> { final T value;Box(T value){this.value=value;} T orElse(T fallback){return value==null?fallback:value;} }
            class Pot {
                int notifications;
                final Box<FluidTank> tank=new Box<>(create());
                FluidTank create() {
                    return new FluidTank(2000) {
                        @Override public void onContentsChanged() {
                            // Synchronize the original source observer after a root commit.
                            notifications++;
                            super.onContentsChanged();
                        }
                        @Override public boolean isFluidValid(FluidStack stack) { return !stack.getFluidType().isLighterThanAir(); }
                    };
                }
                static void register(RegisterCapabilitiesEvent event) {
                    event.registerBlockEntity(Capabilities.FluidHandler.BLOCK,new Object(),(Pot pot,net.minecraft.core.Direction side)->side==null?null:pot.tank.orElse(null));
                }
                Object query(net.minecraft.world.level.Level level,net.minecraft.core.BlockPos pos,net.minecraft.core.Direction side) {
                    return level.getCapability(Capabilities.FluidHandler.BLOCK,pos,side);
                }
            }
        """)
        val result=migrate(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText();StaticJavaParser.parse(text)
        assertTrue(text.contains("Box<LegacyFluidTank>"),text)
        assertTrue(text.contains("public void onCommittedContentsChanged()"),text)
        assertTrue(text.contains("super.onCommittedContentsChanged();"),text)
        assertTrue(text.contains("LegacyFluidHandler.nativeOf(side==null?null:pot.tank.orElse(null))"),text)
        assertTrue(text.contains("LegacyFluidHandler.wrap(level.getCapability("),text)
        assertTrue(text.contains("net.neoforged.neoforge.capabilities.Capabilities.Fluid.BLOCK"),text)
        assertTrue(text.contains("// Synchronize the original source observer after a root commit."),text)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyFluidTank.java").exists())
    }
    @Test fun `capability qualifier evaluation remains and source holder types follow the native holder`() {
        val source=project("qualifier")
        val file=put(source,"src/main/java/example/Pot.java","""
            package example;
            $declarations
            class Pot {
                final FluidTank tank=new FluidTank(1000);
                static int captures;
                static Capabilities.FluidHandler capture(){captures++;return null;}
                static void register(RegisterCapabilitiesEvent event) {
                    event.registerBlockEntity(capture().BLOCK,new Object(),(Pot pot,net.minecraft.core.Direction side)->pot.tank);
                }
            }
        """)
        val result=migrate(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText();StaticJavaParser.parse(text)
        assertTrue(text.contains("Capabilities.Fluid capture()"),text)
        assertTrue(text.contains("registerBlockEntity(capture().BLOCK"),text)
    }
    @Test fun `quantity filters mutable subclass state direct backing fields and external providers refuse without partial writes`() {
        val cases=mapOf(
            "quantity" to "return new FluidTank(1000) { @Override public boolean isFluidValid(FluidStack stack){return stack.getAmount()>100;} };",
            "predicate" to "return new FluidTank(1000, stack->stack.getAmount()>100);",
            "state" to "return new FluidTank(1000) { int counter; };",
            "backing" to "return new FluidTank(1000) { @Override public boolean isFluidValid(FluidStack stack){return fluid.getFluidType().isLighterThanAir();} };"
        )
        for((id,body) in cases) {
            val source=project(id);val file=put(source,"src/main/java/example/Pot.java","""
                package example;
                $declarations
                class Pot { FluidTank create(){ $body } }
            """)
            val before=file.readText();val result=migrate(source);assertTrue(result.errors.isNotEmpty(),id);assertEquals(before,file.readText())
        }
        val source=project("external");val file=put(source,"src/main/java/example/Pot.java","""
            package example;
            $declarations
            class Pot { static void register(RegisterCapabilitiesEvent event) {
                event.registerBlockEntity(Capabilities.FluidHandler.BLOCK,new Object(),(Pot pot,net.minecraft.core.Direction side)->library.Tanks.create());
            } }
        """)
        val before=file.readText();val result=migrate(source)
        assertTrue(result.errors.any { "project-owned journaled" in it },result.errors.joinToString());assertEquals(before,file.readText())
    }

    @Test fun `anonymous FluidTank with resource-only static helper filter and pure super fill drain guard succeeds while getAmount fails`() {
        val api = api()
        put(api, "example/Helper.java", """
            package example;
            import net.neoforged.neoforge.fluids.FluidStack;
            public class Helper {
                public static boolean isAllowed(FluidStack stack) { return stack.getFluidType().isLighterThanAir(); }
                public static boolean hasEnough(FluidStack stack) { return stack.getAmount() > 0; }
            }
        """)
        val good = project("anon-helper-ok")
        val goodFile = put(good, "src/main/java/example/PoolTank.java", """
            package example;
            $declarations
            class PoolTank {
                boolean active() { return true; }
                FluidTank make() {
                    return new FluidTank(1000, f -> Helper.isAllowed(f)) {
                        public int fill(FluidStack resource, IFluidHandler.FluidAction action) {
                            return active() ? super.fill(resource, action) : 0;
                        }
                        public FluidStack drain(int amount, IFluidHandler.FluidAction action) {
                            return active() ? super.drain(amount, action) : FluidStack.EMPTY;
                        }
                        @Override protected void onContentsChanged() { super.onContentsChanged(); }
                    };
                }
            }
        """)
        val accepted = migrate(good)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertContains(goodFile.readText(), "LegacyFluidTank(1000, f -> Helper.isAllowed(f))")
        assertContains(goodFile.readText(), "onCommittedContentsChanged")

        val bad = project("anon-helper-bad")
        val badFile = put(bad, "src/main/java/example/PoolTank.java", """
            package example;
            $declarations
            class PoolTank {
                FluidTank make() { return new FluidTank(1000, f -> Helper.hasEnough(f)); }
            }
        """)
        val before = badFile.readText()
        val refused = migrate(bad)
        assertTrue(refused.errors.any { "resource-only contract" in it }, refused.errors.joinToString())
        assertEquals(before, badFile.readText())
    }
    @Test fun `constructor-bound setFluid observers queue with contents notifications and mutable observers refuse`() {
        val observer = """
            package example;
            $declarations
            public class Observed extends FluidTank {
                private java.util.function.Consumer<FluidStack> callback;
                public Observed(int capacity,java.util.function.Consumer<FluidStack> callback) { super(capacity);this.callback=callback; }
                @Override protected void onContentsChanged() { super.onContentsChanged();callback.accept(getFluid()); }
                @Override public void setFluid(FluidStack stack) { super.setFluid(stack);callback.accept(stack); }
                MUTATION
            }
        """.trimIndent()
        val source=project("observer");val file=put(source,"src/main/java/example/Observed.java",observer.replace("MUTATION",""))
        val derived = put(source, "src/main/java/example/Derived.java", """
            package example;
            $declarations
            public class Derived extends Observed {
                public Derived(int capacity, java.util.function.Consumer<FluidStack> callback) { super(capacity, callback); }
            }
        """)
        val result=migrate(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText();StaticJavaParser.parse(text)
        assertTrue(text.contains("afterCommit(() -> callback.accept(stack))"),text)
        assertTrue(text.contains("onCommittedContentsChanged()"),text)
        assertContains(derived.readText(), "super(capacity, callback);")
        for((id,extra) in mapOf("setter" to "void change(java.util.function.Consumer<FluidStack> next){this.callback=next;}",
            "other" to "void change(Observed other,java.util.function.Consumer<FluidStack> next){other.callback=next;}")) {
            val rejected=project(id);val input=put(rejected,"src/main/java/example/Observed.java",observer.replace("MUTATION",extra));val before=input.readText()
            val failure=migrate(rejected);assertTrue(failure.errors.any { "state outside its journal" in it },failure.errors.joinToString());assertEquals(before,input.readText())
        }
    }
    @Test fun `consumer-only capability use emits the adapter without an unused storage helper`() {
        val source=project("consumer")
        put(source,"src/main/java/example/Read.java","""
            package example;
            class Read { Object query(net.minecraft.world.level.Level level,net.minecraft.core.BlockPos pos,net.minecraft.core.Direction side) {
                return level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK,pos,side);
            } }
        """)
        val result=migrate(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyFluidHandler.java").exists())
        assertFalse(source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyFluidTank.java").exists())
    }

    @Test fun `item fluid providers, var simulation readers, and private helper consumers migrate cleanly`() {
        val api = api()
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
            public class ItemStack {
                public IFluidHandlerItem getCapability(Object key) { return null; }
                public ItemStack copy() { return this; }
                public ItemStack copyWithCount(int count) { return this; }
                public void setCount(int count) {}
            }
        """)
        put(api, "net/neoforged/neoforge/fluids/capability/IFluidHandler.java", """
            package net.neoforged.neoforge.fluids.capability;
            import net.neoforged.neoforge.fluids.FluidStack;
            public interface IFluidHandler {
                enum FluidAction { SIMULATE, EXECUTE }
                int fill(FluidStack resource, FluidAction action);
            }
        """)
        put(api, "net/neoforged/neoforge/fluids/capability/IFluidHandlerItem.java", """
            package net.neoforged.neoforge.fluids.capability;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.fluids.FluidStack;
            public interface IFluidHandlerItem extends IFluidHandler {
                int getTanks();
                FluidStack getFluidInTank(int index);
                FluidStack drain(int amount, FluidAction action);
                ItemStack getContainer();
            }
        """)
        put(api, "net/neoforged/neoforge/capabilities/RegisterCapabilitiesEvent.java", """
            package net.neoforged.neoforge.capabilities;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            import java.util.function.BiFunction;
            public class RegisterCapabilitiesEvent {
                public <T,C,B> void registerBlockEntity(BlockCapability<T,C> capability,Object type,BiFunction<B,C,T> provider) {}
                public <T,C> void registerItem(Object capability, BiFunction<ItemStack, C, T> provider, ItemLike... items) {}
            }
        """)

        val source = project("item-providers")
        val caps = put(source, "src/main/java/example/ItemCaps.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
            import net.neoforged.neoforge.fluids.FluidStack;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
            import net.neoforged.neoforge.fluids.capability.IFluidHandlerItem;
            class CustomWrapper implements IFluidHandlerItem {
                private final ItemStack container;
                CustomWrapper(ItemStack container) { this.container = container; }
                public int getTanks() { return 1; }
                public FluidStack getFluidInTank(int index) { return new FluidStack(); }
                public int fill(FluidStack resource, FluidAction action) { return 0; }
                public FluidStack drain(int amount, FluidAction action) { return new FluidStack(); }
                public ItemStack getContainer() { return container; }
            }
            class ItemCaps {
                static void register(RegisterCapabilitiesEvent event, ItemLike... items) {
                    event.registerItem(Capabilities.FluidHandler.ITEM, (stack, context) -> new CustomWrapper(stack), items);
                }
                int simulateFill(ItemStack stack, FluidStack fluid) {
                    var handler = stack.copyWithCount(1).getCapability(Capabilities.FluidHandler.ITEM);
                    if (!(handler instanceof CustomWrapper)) return 0;
                    return handler.fill(fluid, FluidAction.SIMULATE);
                }
                void roundTrip() {
                    ItemStack input = new ItemStack();
                    ItemStack copy = input.copy();
                    IFluidHandlerItem h = openHandler(copy);
                    h.drain(1000, FluidAction.EXECUTE);
                    ItemStack out = h.getContainer();
                    IFluidHandlerItem sim = openHandler(out);
                    sim.drain(1000, FluidAction.SIMULATE);
                    out.hashCode();
                }
                private static IFluidHandlerItem openHandler(ItemStack stack) {
                    IFluidHandlerItem handler = stack.getCapability(Capabilities.FluidHandler.ITEM);
                    if (handler == null) throw new AssertionError();
                    return handler;
                }
            }
        """)
        val accepted = migrate(source)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val text = caps.readText()
        StaticJavaParser.parse(text)
        assertContains(text, "LegacyFluidItemHandler.registerItem(event, (stack) -> new CustomWrapper(stack), items);")
        assertContains(text, "LegacyFluidItemHandler.read(stack.copyWithCount(1))")
        assertContains(text, "LegacyFluidItemHandler.open(stack)")
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyFluidItemHandler.java").readText()
        assertContains(helper, "public static void registerItem(")
        assertContains(helper, "public static IFluidHandlerItem open(ItemStack stack)")
        assertContains(helper, "public static IFluidHandlerItem inPlace(ItemStack stack)")
    }

    @Test fun `project IFluidHandler helper returning owned FluidTank or null satisfies block capability registration while external helper refuses`() {
        val good = project("handler-helper-ok")
        val file = put(good, "src/main/java/example/Pool.java", """
            package example;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler;
            $declarations
            class Pool {
                private final FluidTank tank = new FluidTank(1000);
                public IFluidHandler fluidHandler(boolean active) {
                    return active ? this.tank : null;
                }
                static void register(RegisterCapabilitiesEvent event) {
                    event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, new Object(), (Pool pool, net.minecraft.core.Direction side) -> pool.fluidHandler(side != null));
                }
            }
        """)
        val okResult = migrate(good)
        assertTrue(okResult.errors.isEmpty(), okResult.errors.joinToString())
        val text = file.readText()
        StaticJavaParser.parse(text)
        assertContains(text, "LegacyFluidHandler.nativeOf(pool.fluidHandler(side != null))")

        val bad = project("handler-helper-bad")
        val badFile = put(bad, "src/main/java/example/Pool.java", """
            package example;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler;
            $declarations
            class Pool {
                public IFluidHandler fluidHandler() {
                    return library.Tanks.create();
                }
                static void register(RegisterCapabilitiesEvent event) {
                    event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, new Object(), (Pool pool, net.minecraft.core.Direction side) -> pool.fluidHandler());
                }
            }
        """)
        val before = badFile.readText()
        val refused = migrate(bad)
        assertTrue(refused.errors.any { "project-owned journaled" in it }, refused.errors.joinToString())
        assertEquals(before, badFile.readText())
    }
}
