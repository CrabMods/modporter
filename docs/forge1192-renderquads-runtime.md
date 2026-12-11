# Forge 1.19.2 legacy BLOCK quad copies

This optional rule ports the Forge 1.18.2 concrete `QuadTransformer` when a fresh local `var` is used only for its stock `processMany(List<BakedQuad>)` in the same method, lambda, or enclosing class scope. Other uses, crossed closure boundaries, foreign symbols, and unresolved source or target types are not rewritten. This is not a replacement for model loading, render-layer selection, the dynamic BakedModel interfaces, or a graphics/client acceptance test.

The current `QuadTransformers.applying(...).process(...)` API is not a behavioral alias: the original uses `size()` then `iterator()`, returns a modifiable nonempty list, copies the input quad, and uses different packed normal semantics. The runtime is a separately versioned, package-isolated implementation of that historical CPU path. It does not preserve the removed class as an externally observable type.

## Replay

Build from the reviewed renderquads source with actual Forge 1.19.2–43.5.0 SDK, verified SRG-to-official map, and ForgeAutoRenamingTool. The shared runtime packager's `--family renderquads` expects exact reviewed SRG hash `4f361dfbb76d7bea41db021c4cce020103f76c04e1909a5db5bc281620d9a9d6`. The distinct named SDK helper used in target attribution has hash `bac06e8d0f37cb05fcaddeb4922b8f942885e4ee53ec92fbcd397fcddcd4ae88`; do not substitute SRG for named or vice versa.

For an exact Forge 1.18.2→1.19.2 experimental Port, set JVM property `modporter.forge1182.legacyQuadCopiesEvidence` to five tab-separated fields: absolute ordered old compiler manifest, its SHA-256, absolute ordered target compiler manifest, its SHA-256, and the absolute SRG runtime JAR. Each compiler manifest uses `sha256<TAB>/absolute/physical/library.jar`, UTF-8 LF. First row is the reviewed named Forge SDK. The target puts the exact named quad helper in the second row. Keep all native and additional compiler inputs in their pinned order and use no implicit classpath.

Compile migrated code against the named helper, then package the reobfuscated consumer with the shared runtime tool (`package --family renderquads`). Audit every assembled consumer with `audit --consumer … --consumer …` before deployment. Do not include independent copies of the helper class. Jar-in-Jar metadata and dependencies pin exact artifact version and bytes; this is not a substitute for loading the assembled files together in a single physical instance. The module and package do not overlap the existing key-binding runtime.

No ordinary source is changed unless the whole supplied Java project attributes against the expected old and prospective target inputs. An author project still failing an unrelated target API is not made green by restricting diagnostics to this rule.
