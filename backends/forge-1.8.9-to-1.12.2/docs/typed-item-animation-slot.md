# Forge 1.8.9 ItemStack raw animation countdown

Explicit source-only selector: `forge1122-typed-item-animation-slot-v1` (three-line
`--route-rule-inputs` file: selector, canonical old named compiler JAR, canonical
target named compiler JAR). This profile does not change default routing or
install a compatibility runtime. The target input is the Forge 2859 staged MCP
compiler authority used by the adjacent typed rules, not an SRG launch JAR.
The old input is the ForgeGradle named 1.8.9 Forge 2318 stable-22 ForgeBin.
The backend pins and checks both archive digests before attribution.

Old stock `ItemStack` is final with a mutable public `animationsToGo:I`.
The exact target is also final; its public `getAnimationsToGo()I` and
`setAnimationsToGo(I)V` read and write the same private int slot without
validation, cache mutation, or other side effects. The rule verifies the
compiler-declared stock owner and exact primitive signatures in both
cohorts. It only changes a raw read or a standalone simple assignment
with an exact int RHS; both retain the authored receiver and evaluation
order. Compound and increment forms, a consumed assignment, boxed or
converted RHS, open Java source scope, and alternate authority are held.
Gradle topology may be analyzed when closed; it cannot authorize writes.
Only one Java unit can be written through the physical atomic path.

The check is not a stack-count conversion. Old raw `stackSize` and
target count accessors differ because target reads consult the empty
state and writes refresh it. This profile neither changes that field nor
migrates animation ticks, renderer behavior, inventory topology or stack
construction. A mixed unsupported file is not partially accepted if
staged target attribution fails.

Independent probes retained a source fragment from Battlegear's
`BattlegearInGameGUI` (primitive read/float subtraction) and InfiniteInvo's
`BigInventoryPlayer` (two array-indexed stores). Only the affected
fragments are represented, not an entire render or inventory object.
Both normal outputs compiled with Java 8 on the target compiler input.
Native old/target CPU traces matched, including raw negative/zero/extreme
ints, a null read, a null setter receiver whose RHS runs before the
exception, and an out-of-bounds receiver that fails before the RHS.
Neither fragment proves whole-mod, client rendering, or Strict acceptance.

