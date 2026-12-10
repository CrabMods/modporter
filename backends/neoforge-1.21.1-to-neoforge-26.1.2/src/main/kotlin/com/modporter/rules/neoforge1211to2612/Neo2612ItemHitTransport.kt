package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.stmt.Statement
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Shared 1.21.1 Item hit-result transport for source callbacks which have separately proved that every normal return is true.
 *
 * 26.1.2 invokes Item#hurtEnemy as void and derives ItemStack#hurtEnemy's result/stat branch from the post-callback WEAPON
 * component. A callback which breaks the final item empties the stack before that check. This bridge binds activation to the
 * exact ItemStack and initial Item identities, restoring only the old true/ITEM_USED result. Player post-hit invocation keeps
 * its native nonempty-stack guard in both versions, so a breaking hit still skips postHurtEnemy.
 */
internal class Neo2612ItemHitTransport(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins
) {
    private var requested = false
    private val pkg: String by lazy {
        "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.supportOwner(project))}.v2612.items"
    }
    private val frames get() = "$pkg.LegacyItemHitFrames"

    /** Marks the shared bridge as required, registers its one target-bound Mixin, and returns the frame helper FQCN. */
    fun request(): String {
        if (!requested) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                MIXIN,
                mixinSource(),
                ITEM_STACK,
                TARGET_ITEM_STACK_SOURCE,
                TARGET_ITEM_STACK_SHA256,
                family = "item hit results"
            ))
            requested = true
        }
        return frames
    }

    /** A fresh first-body statement for a proved constant-true callback whose first parameter is [stackName]. */
    fun activation(stackName: String): Statement {
        require(IDENTIFIER.matches(stackName)) { "Item hit stack parameter is not a Java identifier: $stackName" }
        return StaticJavaParser.parseStatement("${request()}.activate($stackName, this);")
    }

    fun generated(): Map<Path, String> = if (!requested) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemHitFrames.java") to frameSource()
    )

    fun notes(): List<ReportNote> = if (!requested) emptyList() else listOf(
        ReportNote(
            "Item hit result bridge",
            "A target-source-bound, identity-scoped ItemStack frame restores the 1.21.1 callback true result and Player " +
                "ITEM_USED award after a proved constant-true Item callback, including when the callback empties the stack. " +
                "The native nonempty-stack guard still skips Player postHurtEnemy on a breaking hit. Source-model and stub " +
                "tests do not constitute native Mixin weaving or gameplay proof."
        )
    )

    private fun mixinSource(): String = """
        // SPDX-License-Identifier: Apache-2.0
        package @PACKAGE@;

        import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
        import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
        import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.ItemStack;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;

        /** Restores the old true/stat branch only for an identity-matched migrated Item callback. */
        @Mixin(ItemStack.class)
        public abstract class $MIXIN {
            @WrapMethod(method = "hurtEnemy(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z")
            private boolean modporter_itemHit_frame(LivingEntity mob, LivingEntity attacker, Operation<Boolean> original) {
                ItemStack stack = (ItemStack) (Object) this;
                $frames.Frame frame = $frames.open(stack, stack.getItem());
                try {
                    return original.call(mob, attacker);
                } finally {
                    $frames.close(frame);
                }
            }

            @ModifyExpressionValue(method = "hurtEnemy(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;has(Lnet/minecraft/core/component/DataComponentType;)Z"),
                require = 1)
            private boolean modporter_itemHit_result(boolean original) {
                return original || $frames.active((ItemStack) (Object) this);
            }
        }
    """.trimIndent() + "\n"

    private fun frameSource(): String = """
        // SPDX-License-Identifier: Apache-2.0
        package $pkg;

        import java.util.ArrayDeque;
        import java.util.Objects;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        /** Identity-bound invocation state shared by migrated Item callbacks and the ItemStack target Mixin. */
        public final class LegacyItemHitFrames {
            private static final ThreadLocal<ArrayDeque<Frame>> FRAMES = new ThreadLocal<>();

            private LegacyItemHitFrames() {}

            public static Frame open(ItemStack stack, Item initialItem) {
                Objects.requireNonNull(stack, "stack");
                Objects.requireNonNull(initialItem, "initialItem");
                ArrayDeque<Frame> frames = FRAMES.get();
                if (frames == null) {
                    frames = new ArrayDeque<>();
                    FRAMES.set(frames);
                }
                Frame frame = new Frame(stack, initialItem);
                frames.push(frame);
                return frame;
            }

            public static void activate(ItemStack stack, Item item) {
                Frame frame = current(stack);
                if (frame != null && frame.initialItem == item) frame.active = true;
            }

            public static boolean active(ItemStack stack) {
                Frame frame = current(stack);
                return frame != null && frame.active;
            }

            public static void close(Frame expected) {
                ArrayDeque<Frame> frames = FRAMES.get();
                if (frames == null || frames.peek() != expected) {
                    throw new IllegalStateException("Item hit frames closed out of order");
                }
                frames.pop();
                if (frames.isEmpty()) FRAMES.remove();
            }

            static int frameDepth() {
                ArrayDeque<Frame> frames = FRAMES.get();
                return frames == null ? 0 : frames.size();
            }

            private static Frame current(ItemStack stack) {
                ArrayDeque<Frame> frames = FRAMES.get();
                if (frames == null) return null;
                Frame frame = frames.peek();
                return frame != null && frame.stack == stack ? frame : null;
            }

            public static final class Frame {
                private final ItemStack stack;
                private final Item initialItem;
                private boolean active;

                private Frame(ItemStack stack, Item initialItem) {
                    this.stack = stack;
                    this.initialItem = initialItem;
                }
            }
        }
    """.trimIndent() + "\n"

    private companion object {
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val MIXIN = "LegacyItemHitMixin"
        const val TARGET_ITEM_STACK_SOURCE = "net/minecraft/world/item/ItemStack.java"
        const val TARGET_ITEM_STACK_SHA256 = "15d4b428b48d6a84f0b14683a23f23c5c0adc2dee4638cd1d857c05e7a38c98c"
        val IDENTIFIER = Regex("[\\p{javaJavaIdentifierStart}_$][\\p{javaJavaIdentifierPart}_$]*")
    }
}
