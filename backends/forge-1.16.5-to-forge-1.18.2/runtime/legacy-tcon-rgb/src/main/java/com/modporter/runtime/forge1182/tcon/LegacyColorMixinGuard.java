package com.modporter.runtime.forge1182.tcon;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Rejects duplicate bridge symbols or an incompatible pinned target instead of silently renaming them. */
public final class LegacyColorMixinGuard implements IMixinConfigPlugin {
  static final String TARGET = "slimeknights.tconstruct.library.modifiers.Modifier";
  static final String BRIDGE = "com/modporter/runtime/forge1182/tcon/LegacyModifierRgb";
  static final String GETTER_TYPE = "()Lnet/minecraft/network/chat/TextColor;";

  @Override public void onLoad(String pkg) {}
  @Override public String getRefMapperConfig() { return null; }
  @Override public boolean shouldApplyMixin(String name, String mixin) { return TARGET.equals(name); }
  @Override public void acceptTargets(Set<String> mine, Set<String> other) {}
  @Override public List<String> getMixins() { return null; }

  @Override public void preApply(String name, ClassNode target, String mixin, IMixinInfo info) {
    if (!TARGET.equals(name) || !name.replace('.', '/').equals(target.name)) {
      throw new IllegalStateException("ModPorter RGB mixin target is not the supported TCon Modifier");
    }
    List<MethodNode> getters = target.methods.stream().filter(m -> m.name.equals("getTextColor")).toList();
    int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL;
    if (getters.size() != 1 || !getters.get(0).desc.equals(GETTER_TYPE) ||
        (getters.get(0).access & flags) != flags || (getters.get(0).access & Opcodes.ACC_STATIC) != 0) {
      throw new IllegalStateException("Unsupported TCon color getter ABI");
    }
    if (target.interfaces.contains(BRIDGE) ||
        target.fields.stream().anyMatch(f -> f.name.startsWith("modporter$fixedRgb")) ||
        target.methods.stream().anyMatch(m -> m.name.startsWith("modporter$bindRgb") ||
                                             m.name.startsWith("modporter$legacyTextColor"))) {
      throw new IllegalStateException("Duplicate or conflicting ModPorter TCon RGB runtime");
    }
  }

  @Override public void postApply(String name, ClassNode target, String mixin, IMixinInfo info) {
    long n = target.methods.stream().filter(m -> m.name.equals("modporter$bindRgb") && m.desc.equals("(I)V")).count();
    if (!target.interfaces.contains(BRIDGE) || n != 1) {
      throw new IllegalStateException("ModPorter TCon RGB runtime did not attach exactly once");
    }
  }
}
