# Reviewed native eye position, offset, and center

The optional Forge 1.20.1 to Forge 1.19.2 rule covers an unreassigned local BlockPos constructed in one direct statement from the exact inherited, final native Entity.getEyePosition method, native BlockPos.containing(Position), and native offset(Vec3i). It rewrites a same-scope center consumer to the old native Vec3.atCenterOf. This is a closed nominal rule, not a general replacement of virtual BlockPos or Entity calls.

The target first evaluates the original eye-position expression into a fresh local, then allocates the exact old BlockPos(Vec3). The expression is not reevaluated; the offset expression remains after allocation, and the original center still occurs at its prior source location. Compilers authenticate the native members before and after the rewrite. Reassignment, deferred or open receiver paths, another eye overload, mismatched staged source, and shadow or collision of the fresh local are not admitted. Unicode escape source is conservatively refused for this scope, so escape-expanded identifiers cannot silently shadow the new local. Default execution is unchanged. No runtime or signing authority is consumed.

Follow the closed manifest/workspace procedure in [reviewed biome keys](../forge1192-biome-native-keys/OPS.md), with header profile<TAB>PUBLISHER_1201_TO_FORGE_435_OWNED_EYE_OFFSET_CENTER. Generate the exact modern compiler projection using official installed Forge 47.3.0 artifacts:

    python3 derive-owned-eye-offset-compiler.py FRESH_SDK STOCK_47_3 JDK17_BIN FORGE_AUTO_RENAMING_TOOL_JAR SRGUTILS_0_6_2_JAR pack-version
    python3 close-owned-eye-offset-original.py STOCK_47_3 FRESH_SDK/composed-item-chunk-named-server-compile.jar FRESH_MODERN_TSV

The historical pack-version argument selects this immutable 370-declaration server projection; it does not edit a pack. The SHA-256 is 41d2ba85715b1e7156c867fedb1f81c966b4d8d32862188d2b3719fe1cea262d. The exact target 43.5 mapped named SDK remains 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b; reuse the target-structure-tag role from the [target compiler instructions](../forge1192-structure-tag-key/OPS.md).

    python3 verify-owned-eye-offset-center.py /path/to/java "$MODPORTER_CLASSPATH" \
      FRESH_MODERN_TSV /path/to/target-structure-tag.tsv FRESH_OUTPUT

The replay runs the ordinary CLI on newly created plain Java fixtures. It does not start Forge. New small independent official API probes compared 484 offset/center interactions plus two observable exception rows, including signed overflow, NaN/infinity, zero-offset identity, getter ordering, and exactly-once eye expression behavior. This is neither a gameplay nor whole-source mod acceptance claim.
