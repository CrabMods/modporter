# Direct fresh block registrations

These are opt-in 2318 → 2859 profiles for ordinary Analyze and Port.
No default is changed. Installing and validating the runtime is a separate
deployment step. Neither profile proves registry freshness, whole-mod caller
closure, existing save compatibility, physical client acceptance or a game load.

## Inputs

* Standalone: use a 12-line compiler profile with line 1 replaced by
  `forge1122-typed-incremental-fresh-blocks-v1`. Keep the two original named
  SDK pins, the compiler role, the six ordered support libraries and the two
  Guava pins in lines 2 through 12. Every target source must attribute.
* Combined gameplay: use the 32-line [combined labels](typed-block-labels.md)
  profile with line 1 replaced by
  `forge1122-typed-incremental-biome-labels-fresh-blocks-v1`. Keep lines 2
  through 32 and the original catalog. This mode is incremental, including
  at the level of unrelated public methods in a file.

In either case append two lines:

    forge1122-native-block-registration-runtime/1
    /absolute/path/to/modporter-block-registration-1.0.0.jar

Require an external canonical file with SHA-256
`c9cb857a3349ab3759ab35788c7fbc8f746252a3ba94f2e90cdab66d9ab18981`.
Build, install and independently validate [runtime 1.0.0](../runtime/registration-v1.0.0).
Do not embed the named SDKs, use a deobfuscated helper in production, or
permit a second writer to claim folded keys.

## Proof boundary

Resolve the old static owner and non-varargs descriptor for a standalone
`GameRegistry.registerBlock` statement in a top-level method. The two-argument
form creates a plain item. In the three-argument form the null literal
creates **no** item. Exact stock class literals select one of six independent
direct constructors: ItemBlock, ItemAnvilBlock, ItemLilyPad, ItemCloth,
ItemPiston or ItemSnow. A differently owned class of the same name is not a
match. No reflection, token guessing or permissive default is emitted.

The block must be a bare parameter, local or unqualified static field of this
owner, declared as Block. Keep reads in order, including repeated field reads.
The name may be a direct String parameter or local, a restricted literal, or
that block's virtual `getUnlocalizedName()`, optionally followed by precisely
`.substring(5)` or `.replace("tile.", "")`. Prove the String overloads.
Reject changes that lose comments, rewrite evaluated receivers or depend on
another owner. Reattribute the exact helper signature and compare live
declarations and roles after staged edits, before any write.

An item write can cause extra virtual name reads in 2859:
`ForgeModContainer.mappingChanged` rebuilds mining, use, pickup and drop
statistics via `StatList.reinit`. A counter in an override exposed four extra
reads at AVAILABLE. Both the original and isolated stack-trace controls are
retained as negatives. Across the complete source graph, reject a Block
descendant with an overridden zero-argument name getter when any selected
write creates an item. Check inherited implementations, not just the class
containing the registration. Null-only writes and unrelated same-name
methods do not trigger this condition. Deployment must independently verify
that external implementations, transformed classes, and actual objects
also use the unmodified stock getter. This is not inferred from a bare
parameter declaration or an absent external caller.

The deployment must establish fresh identities, injective names, active
pre-init ownership, non-reentrancy and the other constraints in the module
contract. This rule does not certify these properties merely by finding a call.
Custom constructors, side-effecting class expressions, consumed return values,
method references and vararg constructors are not supported by this profile.

## Open class parameters are not constructors

Standalone migration refuses an open `Class<? extends ItemBlock>`.
In the combined incremental profile an independent void wrapper containing
only that call can remain unmodified. The old block and class bindings must be parameters.
Require identical complete wrapper text, declarations, relocated spans and the
same unresolved API diagnostic on both target snapshots. Do not remove it,
turn it into a default item, infer a finite set from missing internal callers,
or emit a stub. Port's selected rule counters do not establish compilation.

Use **both** `--report details.md` and `--rule-report rules.json`. The former
carries “Unresolved registration left unchanged” with file and line. The
latter is a machine-readable count and refusal ledger, not a list of notes.
Compile the full result separately and require the unresolved caller to be
handled before admitting a distribution.

## Reproduction

Save this under `src/main/java/sample/Names.java` with `[]` in
`src/main/resources/mcmod.info`:

```java
package sample;
import net.minecraft.block.Block;
import net.minecraftforge.fml.common.registry.GameRegistry;
public final class Names {
    public static void standard(Block b, String name) {
        GameRegistry.registerBlock(b, name);
    }
    public static void onlyBlock(Block b) {
        GameRegistry.registerBlock(b, null, b.getUnlocalizedName().substring(5));
    }
}
```

Run ordinary `analyze` then `port` with `--from forge@1.8.9 --to forge@1.12.2
--experimental`, `--src`, `--route-rule-inputs` and fresh report paths.
For Port add `--offline --no-resolve-deps --out` and a fresh output directory.
Expect two selected sites in one file. Compile the old source against 2318
and the result against 2859 and the pinned runtime. Inspect the two distinct
helper methods and verify pre-init ownership, reverse mappings, missing
items, metadata, field reads and downstream name or ore registration in
real loaders. The counts alone are insufficient.
