# Reviewed same-file ITEM and chunk codec factory composition

Use ordinary `port` with `--experimental` and the existing
`--route-rule-inputs` manifest, beginning with
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_ITEM_AND_CHUNK_CODEC_FACTORIES`.
The existing single-rule profiles and their pins are unchanged; the
normal unconfigured pipeline is untouched.

This scope requires one canonical native `TagKey.create` for
`Registries.ITEM` and one canonical native `DeferredRegister.create`
for `Registries.CHUNK_GENERATOR` in the **same** reviewed Java file.
Both entire Java graphs are compiled in the pinned envelopes. Each
exact method overload and each full generic native field type is
authenticated at its own source span. The location and namespace
arguments are not rewritten. Extra old-registry owner references,
noncanonical qualifiers, wrong binaries, and cross-file candidates
are refused without rewriting one site on its own. This is a scoped
same-file edit of the normal reviewed output; it does not provide a
whole-workspace transaction or a broad multi-file rule.

From the matching real Forge 47.3.0 and 43.5.0 official
`--installServer` trees, JDK 17, ForgeAutoRenamingTool 0.1.22 all-JAR,
and SrgUtils 0.6.2:

```sh
python3 derive-composed-item-chunk-closure.py ORIGINAL_OUTPUT FORGE_47_3_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR original
python3 derive-composed-item-chunk-closure.py TARGET_OUTPUT FORGE_43_5_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR target
```

These are scoped server-named compiler declarations, not joined
ForgeGradle artifacts. Original 82-class SHA-256:
`bc1d837ca81baa00f0bbefd9576a710739476eb1d4abbc28ab7a28db2dd9a996`.
Target 72-class SHA-256:
`65da91eba74508b6dbdeaf8dc8ce728cfdd278dbfcb9b4537933dd75fc635e53`.
Use the ordered projection, exact version-specific DFU and JSR305 as
the compiler inputs. No publisher binaries are included.

```sh
python3 verify-composed-item-chunk-cli.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP ORIGINAL_PROJECTION TARGET_PROJECTION ORIGINAL_DFU TARGET_DFU JSR305
```

Two ordinary Port runs tested a mixed import case and reverse-order
fully qualified case, the exact emitted bytes, four original and four
target ABI spans, separate target javac, argument order in the produced
bytecode, unchanged unconfigured reports, and whole-file refusals.

Separately, one generated target source was compiled, remapped with
native FART against the official changed-version mappings, and loaded
inside a real stock Forge 43.5.0 mod. Its two actual methods created
the chunk codec registration and the ITEM tag in the same register
event's supplier. The scoped original 47.3.0 counterpart performed the
same operations. These runs ended before authentication and world
creation; no tag loading, generated terrain, or whole-mod strict is
claimed.
