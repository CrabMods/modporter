# Typed default names for blocks

The optional input profiles below run through ordinary Analyze and Port. Neither
profile changes the default chain. The helper must be present on both the client
and dedicated deployment; providing its bytes to the planner does not install it.

* Standalone: replace line 1 of a 12-line pinned compiler manifest with
  `forge1122-typed-incremental-block-labels-v1`. Retain the 2318 and 2859
  named SDKs, the compiler library role, the six ordered compiler files and
  the two Guava pins. This profile needs complete target attribution.
* Combined gameplay: replace line 1 of the 30-line
  [biome membership](typed-biome-membership.md) input with
  `forge1122-typed-incremental-biome-block-labels-v1`. Keep lines 2 through
  30 and the authenticated decoration catalog. The incremental proof does not
  claim that unrelated diagnostics disappeared.

In either case append exactly these two lines, using a canonical absolute
external file for the second line:

    forge1122-native-language-labels-runtime/1
    /absolute/path/to/modporter-language-labels-1.0.0.jar

Only the exact [1.0.0 module](../runtime/labels-v1.0.0) is admitted. Before
packaging also validate the physical client language reload handoff. The
module neither eagerly injects strings nor rewrites language-pack files.

## Admission and scope

The old static `LanguageRegistry.addName(Object,String)` dispatches by runtime
type. For a direct, standalone expression statement, prove an exact imported
binary owner and two bare operands declared in this file: a Block and a String,
each a parameter or local. Preserve evaluation order, source comments within
the argument list and the old virtual getter. Bind the edited call to the exact
helper method and compare operand bindings on both sides. Extra registry
uses, evaluated receivers, casts, method references, wrong operand owners,
name conflicts and unproven attribution are not accepted.

This is not Item / ItemStack naming or arbitrary language registry emulation.
Any co-installed component that writes the same defaults table must use the
same bridge. Other client transformers or a different 2859 handoff require
a new physical proof, not relaxed byte checks.

The combined proof distinguishes the whole consuming expression (used for
rebinding diagnostics) from the collector argument actually owned by a
biome-name projector. An independent sibling argument does not inherit a
waiver to expose biome tokens as enum values. On refusal the ordinary suffix
passes cannot partially rewrite unrelated files.

## Reproduction

For the standalone input, save the following as
`src/main/java/sample/Basic.java` and use `[]` as `src/main/resources/mcmod.info`:

```java
package sample;
import net.minecraft.block.Block;
import net.minecraftforge.fml.common.registry.LanguageRegistry;
public final class Basic {
    public static void stage(Block block, String title) {
        LanguageRegistry.addName(block, title);
    }
}
```

Run the usual CLI with `analyze` then `port`, `--from forge@1.8.9`,
`--to forge@1.12.2`, `--experimental`, `--src`, `--route-rule-inputs` and
`--rule-report`; for Port add `--offline --no-resolve-deps --out` with a new
destination. The standalone report has two accepted edits in one file: the
import and the call. Compile the original class against 2318 and the Port
result against 2859 with the given runtime, using Java 8 and `-proc:none`.

For the linked proof follow the runtime's loader instructions but render
the two loader sources with `python3 proof/applied.py render old LoaderEntry.java`
and its `client` counterpart. Compile each test harness separately against
the respective compiled sample. Remap the target test harness only. Copy the
exact corresponding sample/Basic.class into its loader classpath unchanged.
The harness calls only Basic.stage; it must not call either naming API directly.

The additional observations cover a null getter result, a throwing getter
(the exact throwable must escape, with only one virtual read), and two block
identities sharing a localization key before and after a subsequent reload.
Validate existing outputs without relaunching:

    python3 proof/applied.py verify --old old/labels.obs --current client/labels.obs \
      --raw client-loader.log --runtime modporter-language-labels-1.0.0.jar

The independent direct-injection control and the linked proof intentionally
exercise different application artifacts. No screen, world or whole-mod
acceptance follows from these language-specific observations.
