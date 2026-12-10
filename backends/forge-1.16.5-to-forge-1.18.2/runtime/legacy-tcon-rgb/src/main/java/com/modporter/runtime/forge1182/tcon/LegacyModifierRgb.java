package com.modporter.runtime.forge1182.tcon;

import slimeknights.tconstruct.library.modifiers.Modifier;

/** Constructor bridge. Missing/incompatible shared runtime is an explicit startup error. */
public interface LegacyModifierRgb {
  void modporter$bindRgb(int rgb);

  static void bind(Modifier next, int rgb) {
    if (rgb < 0 || rgb > 0xFFFFFF) {
      throw new IllegalArgumentException("ModPorter legacy TCon color is not a 24-bit RGB constant");
    }
    if (!(next instanceof LegacyModifierRgb bridge)) {
      throw new IllegalStateException("ModPorter shared TCon color runtime did not attach to the pinned modifier API");
    }
    bridge.modporter$bindRgb(rgb);
  }
}
