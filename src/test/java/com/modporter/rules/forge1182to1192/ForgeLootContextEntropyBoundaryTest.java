package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ForgeLootContextEntropyBoundaryTest {
    @TempDir Path workspace;
    private static final String CONSUMER = """
        package sample;
        import java.util.Random;
        import net.minecraft.world.level.storage.loot.LootContext;
        class Consumer {
          static int draw(LootContext context) {
            Random random = context.getRandom();
            return random.nextInt(7);
          }
        }
        """;

    @Test void independentExactProducerWithExternalRandomHoldsTheConsumerInBothModes() throws Exception {
        Path consumer = source("Consumer", CONSUMER);
        String producer = """
            package sample;
            import java.util.Random;
            import net.minecraft.world.level.storage.loot.LootContext.Builder;
            class Producer {
              static Builder configure(Builder builder, Random supplied) {
                return builder.withOptionalRandomSeed(0L, supplied);
              }
            }
            """;
        Path injection = source("Producer", producer);
        var pass = new BlockTickRandomSource();
        var planned = pass.analyze(workspace);
        var applied = pass.apply(workspace);
        assertEquals(planned, applied);
        assertEquals(2, applied.getSkipped().size());
        assertTrue(applied.getChanges().isEmpty());
        assertEquals(CONSUMER, Files.readString(consumer));
        assertEquals(producer, Files.readString(injection));
    }

    @Test void sameMethodSpellingOnUnrelatedOwnerDoesNotHoldStockConsumer() throws Exception {
        Path consumer = source("Consumer", CONSUMER);
        source("Producer", """
            package sample;
            import java.util.Random;
            class Producer {
              static class Builder {
                Builder withRandom(Random supplied) { return this; }
              }
              static Builder configure(Builder builder, Random supplied) {
                return builder.withRandom(supplied);
              }
            }
            """);
        var pass = new BlockTickRandomSource();
        assertEquals(1, pass.analyze(workspace).getChanges().size());
        var applied = pass.apply(workspace);
        assertEquals(1, applied.getChanges().size());
        assertTrue(applied.getSkipped().isEmpty());
        assertTrue(Files.readString(consumer).contains("net.minecraft.util.RandomSource random"));
    }

    private Path source(String name, String body) throws Exception {
        Path f = workspace.resolve("src/main/java/sample/" + name + ".java");
        Files.createDirectories(f.getParent());
        return Files.writeString(f, body);
    }
}

