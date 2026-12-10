package com.modporter.runtime.forge1182.tcon.mixin;

import com.modporter.runtime.forge1182.tcon.LegacyModifierRgb;

import net.minecraft.network.chat.TextColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import slimeknights.tconstruct.library.modifiers.Modifier;

/**
 * Only explicitly migrated instances get a fixed color. Ordinary TCon and unrelated
 * addons continue to use the real pack manager and its existing precedence.
 */
@Mixin(value = Modifier.class, remap = false)
abstract class LegacyModifierColorMixin implements LegacyModifierRgb {
  @Unique private volatile Integer modporter$fixedRgb;

  @Override
  @Unique
  public final synchronized void modporter$bindRgb(int rgb) {
    if (rgb < 0 || rgb > 0xFFFFFF || modporter$fixedRgb != null) {
      throw new IllegalStateException("Invalid or repeated ModPorter legacy TCon color initialization");
    }
    modporter$fixedRgb = rgb;
  }

  // External TCon owns this unmapped, uniquely named method; Minecraft return types
  // are still reobfuscated normally as part of compiling the shared runtime.
  @Inject(method = "getTextColor", at = @At("HEAD"), cancellable = true, require = 1, remap = false)
  private void modporter$legacyTextColor(CallbackInfoReturnable<TextColor> cir) {
    Integer rgb = modporter$fixedRgb;
    if (rgb != null) cir.setReturnValue(TextColor.fromRgb(rgb));
  }
}
