package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122TagCollectorTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java/local/Lists.java")
    private val lang get() = root.resolve("src/main/resources/assets/local/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val sample = """
        package local;
        import java.util.Collections;
        import java.util.EnumSet;
        import java.util.Set;
        import java.util.function.BiConsumer;
        import java.util.function.BinaryOperator;
        import java.util.function.Function;
        import java.util.function.Supplier;
        import java.util.stream.Collector;
        import net.minecraft.nbt.NBTBase;
        import net.minecraft.nbt.NBTTagList;
        public final class Lists {
            private static final Set<Collector.Characteristics> DIRECT =
                Collections.unmodifiableSet(EnumSet.of(Collector.Characteristics.IDENTITY_FINISH));
            public static <E extends NBTBase> Collector<E, NBTTagList, NBTTagList> group() {
                return new Collector<E, NBTTagList, NBTTagList>() {
                    public Supplier<NBTTagList> supplier() { return NBTTagList::new; }
                    public BiConsumer<NBTTagList, E> accumulator() { return NBTTagList::appendTag; }
                    public BinaryOperator<NBTTagList> combiner() {
                        return (first, rest) -> { rest.forEach(first::appendTag); return first; };
                    }
                    public Function<NBTTagList, NBTTagList> finisher() { return Function.identity(); }
                    public Set<Characteristics> characteristics() { return DIRECT; }
                };
            }
        }
    """.trimIndent()
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.COLLECTOR_MODE),
        Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.OLD_NETTY,
            Forge1122StableProducerPass.STOCK_NETTY, Forge1122StableProducerPass.LOG_API,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(java.parent)
        Files.writeString(java, sample)
        Files.createDirectories(lang.parent)
        Files.writeString(lang, "local.group=List\n")
    }

    @Test fun nonThrowingRefusalsAndSelfMergeRetainTheirDistinctContracts() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(sample, Files.readString(java))
        assertFalse(Files.exists(json))
        val installed = pass().apply(root)
        assertTrue(installed.refusals.isEmpty(), installed.refusals.toString())
        val body = Files.readString(java)
        assertTrue("Lists::modporter\$append" in body)
        assertTrue("modporter\$merge(first, rest)" in body)
        assertTrue("addNBTByIndex(list.size(), tag)" in body)
        assertTrue("first == second" in body)
        assertTrue("ConcurrentModificationException" in body)
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    @Test fun customTagDeclarationsAndImplicitChangedCallersHoldTheWholeCohort() {
        for (peer in listOf(
            "package local; abstract class Peer extends net.minecraft.nbt.NBTBase {}",
            "package local; abstract class Peer extends net.minecraft.nbt.NBTTagList {}",
            "package local; class Peer { Object state() { return Lists.group(); } }",
        )) {
            Files.writeString(java.resolveSibling("Peer.java"), peer)
            val refused = pass().apply(root)
            assertTrue(refused.refusals.isNotEmpty() && refused.changes.isEmpty(), peer)
            assertFalse(Files.exists(json))
            assertEquals(sample, Files.readString(java))
        }
    }

    @Test fun alteredIdentityWrongTraversalAndMethodReferenceTriviaStayUntouched() {
        for (source in listOf(
            sample.replace("IDENTITY_FINISH", "CONCURRENT"),
            sample.replace("rest.forEach(first::appendTag)", "first.forEach(rest::appendTag)"),
            sample.replace("return first;", "return rest;"),
            sample.replace("NBTTagList::appendTag", "NBTTagList /* bound */ ::appendTag"),
            sample.replace("first::appendTag", "first /* bound */ ::appendTag"),
            sample.replace("return DIRECT;", "return Collections.emptySet();"),
        )) {
            Files.writeString(java, source)
            val refused = pass().apply(root)
            assertTrue(refused.refusals.isNotEmpty() && refused.changes.isEmpty(), source)
            assertEquals(source, Files.readString(java))
            assertFalse(Files.exists(json))
        }
    }
}
