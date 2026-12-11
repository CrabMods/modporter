# Reviewed native variable-range sound factory

The optional Forge 1.20.1→1.19.2 source profile backports only the native
variable-range SoundEvent construction inside a directly returned expression
supplier passed to the genuine DeferredRegister.register overload. It does
not change its registration, holder storage/lookup, codec, fixed-range
variants, public ABI or a consumer. Methods references and unrelated or
opaque holders are not rewritten.

The modern call evaluates the ResourceLocation expression before triggering
SoundEvent initialization. An inline new-expression would change that. The
target supplier uses a fresh, compiler-verified native ResourceLocation
local, evaluates the exact original argument there once, then invokes the
old one-argument native constructor. Both sides use range 16 and the
variable range flag; the same original resource expression and comments
in its argument remain, including a caller's own prefix helper.

As with [reviewed owned audio](../forge1192-owned-native-audio/OPS.md), use
the closed file/build inventory, the exact separate full target staging
tree and the modern-audio / target-audio compiler artifact manifests.
This rule requires the explicit route profile first TSV row:

    profile PUBLISHER_1201_TO_FORGE_435_VARIABLE_SOUND_FACTORY

Use literal tabs. Analyze and dry-run are no-write; ordinary Port only
accepts the exact verification-backed candidate in a separate matching
copied project. The final normal output must match the certified Java
bytes and target build envelope; no whole-directory atomicity is promised.

Portable checks with an independently built ModPorter CLI:

    python3 verify-r2.py /path/to/jdk/bin/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-audio.tsv /path/to/target-audio.tsv /path/to/fresh-output

The JVM order smoke intentionally uses controlled distinct classes whose
initializers were not run before the test; it is not a claim Forge loads
a second cold copy of SoundEvent.

    /path/to/jdk/bin/java SupplierClassInitOrderSmoke.java
    /path/to/jdk/bin/java -cp "$MODPORTER_CLASSPATH" NativeTypeTokenSmoke.java \
      /path/to/fresh-native-type-smoke /path/to/target-audio.tsv

This is normal backend/source coverage and separately measured stock audio
lifecycle, not a whole-mod or client playback port. Existing
ResourceLocation deprecation diagnostics are retained. Holder rebind,
registry alias resolution and codec changes remain separate obligations.
