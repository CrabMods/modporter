package com.modporter.core.transforms.structural

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class BlockEntityLoadInjectorTest {
    private val pass = StructuralRefactorPass()
    private val old = "load(Lnet/minecraft/nbt/CompoundTag;)V"
    private val native = "loadAdditional(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup\$Provider;)V"
    private val source = """
        package example;
        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.world.level.block.entity.CampfireBlockEntity;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

        @Mixin(CampfireBlockEntity.class)
        abstract class SaveHook {
            @Inject(at = @At("RETURN"), method = "$old")
            private void restore(CompoundTag tag, CallbackInfo ci) {
                int modporterProvider = tag.getInt("count");
            }
        }
    """.trimIndent()

    @Test
    fun bindsTheNewDescriptorAndCallbackTogetherWithoutNameCapture() {
        val expected = source.replace(old, native)
            .replace("CallbackInfo ci", "net.minecraft.core.HolderLookup.Provider modporterProvider1, CallbackInfo ci")
        assertEquals(expected, pass.migrateMixinInjectorSignatures(source))
        assertEquals(expected, pass.migrateMixinInjectorSignatures(expected))
    }

    @Test
    fun requiresBothPlatformOwnersAndExactHandlerParameters() {
        for (input in listOf(
            source.replace("net.minecraft.world.level.block.entity", "other"),
            source.replace("org.spongepowered.asm.mixin.injection.callback", "other"),
            source.replace("net.minecraft.nbt", "other"),
            source.replace("SaveHook", "SaveHook<CompoundTag>"),
            source.replace("private void", "private static void"),
            source.replace("CallbackInfo ci", "CallbackInfo ci, int local"),
            source.replace("CompoundTag tag", "CompoundTag[] tag"),
            source.replace("CampfireBlockEntity.class", "{CampfireBlockEntity.class, Other.class}")
        )) assertEquals(input, pass.migrateMixinInjectorSignatures(input))
    }

    @Test
    fun rejectsUnprovenInjectionPointsAndDirectHandlerReferences() {
        for (input in listOf(
            source.replace("RETURN", "INVOKE"),
            source.replace("RETURN", "HEAD"),
            source.replace("\"RETURN\"", "value = \"RETURN\", ordinal = 0"),
            source.replace("@Inject(", "@Inject(remap = false, "),
            source.replace("int modporterProvider", "restore(tag, ci); int modporterProvider"),
            source.replace("int modporterProvider", "var ref = this::restore; int modporterProvider")
        )) assertEquals(input, pass.migrateMixinInjectorSignatures(input))
    }

    @Test
    fun refusesTheWholePlanWhenOneOfTwoHandlersIsUnsupported() {
        val other = source.substringAfter("abstract class SaveHook {").substringBeforeLast('}')
            .replace("restore(", "restoreMore(").replace("RETURN", "INVOKE")
        val mixed = source.substringBeforeLast('}') + other + "}"
        assertEquals(mixed, pass.migrateMixinInjectorSignatures(mixed))
    }
}
