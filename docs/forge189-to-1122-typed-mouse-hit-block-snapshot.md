# Forge 1.8.9 → 1.12.2: exact mouse-hit BLOCK snapshot

Select `forge1122-typed-mouse-hit-block-snapshot-v1` with a three-line `--route-rule-inputs` file: the profile name, the exact 2318 stable_22 named SDK, and the separate 2859 staged compiler authority described below. This opt-in is never included in the default pipeline and cannot be combined with the shared legacy runtime.

The old compiler must prove that a local snapshot reads the mutable native `Minecraft.objectMouseOver` field (SRG `field_71476_x`). The exact local must be used in a direct boolean return or conditional with the original order `local != null && local.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK`. The target compiler must prove the exact corresponding mutable `RayTraceResult.typeOfHit` slot (SRG `field_72313_a`) and native `RayTraceResult.Type.BLOCK` enum constant on the staged source. Only source type/namespace spellings change. Receiver evaluation, snapshot order, null short-circuit, reference comparison, and enclosing boolean control flow are untouched.

There is no migration of the ray algorithm, other hit kinds, nominal return/escape, aliases, writes, other hit fields, or drawing. The closed profile refuses these uses before Apply; Apply writes at most one edited Java unit.

## Separate compiler authority

The older compact client SDK is unchanged. Its binary enum exists but its `InnerClasses` source member name is still obfuscated, so it cannot prove `RayTraceResult.Type` in Java source. Use the independently reproducible, compiler-only staged Forge 2859 snapshot authority (SHA-256 `99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1`).

Run the following with the publisher input files (exact names and SHA-256 checks are in the script) and JDK 8:

```sh
python3 scripts/rebuild-forge1122-staged-compiler-authority.py \
  --inputs /path/to/pinned-publisher-inputs --jdk8 /path/to/jdk8 \
  --output /path/to/new-forge2859-compiler-only.jar
```

The rebuild uses Mojang 1.12.2 client/server jars, the Forge 2859 universal and userdev3 archives, its MCPConfig `1.12.2-20200226.224830`, official snapshot `20171003-1.12`, the pinned ForgeGradle mapping/stripping implementation, Mergetool and BinaryPatcher, and the publisher-selected SpecialSource. It preserves the actual Forge-patched Minecraft, outer hit result, and inner enum definitions. The archive is deterministic class-only output, not a standard ForgeGradle userdev worktree or a runtime distribution. No client startup or full mod test is implied.
