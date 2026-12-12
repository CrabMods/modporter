# Yarn list geometry: intermediate H1 Java projection

For a **trusted client-only source snapshot** this pass prepares actual edits
in the same private source tree format as the [Yarn passes](YARN_H1.md).
It does not evaluate a build script or run a server. In particular, it
does **not** convert release metadata, infer that a remote build script is
inert or accept local library overrides as the effective project graph.
No public API, source export, proof of a full UI, or hop-two handoff is
granted by this pass.

From the checkout, using a trusted JDK 21 and separately held inputs:

```sh
python3 -B scripts/fabric_yarn_list.py --src "$SOURCE" --lock "$LOCK" \
  --profile "$PROFILE" --trusted-profile-sha256 "$PIN"
python3 -B scripts/fabric_tests/native_yarn_list.py --src "$SOURCE" --lock "$LOCK" \
  --profile "$PROFILE" --trusted-profile-sha256 "$PIN"
```

The first command emits only the intermediate report. The second also
runs SDK-backed positive and negative controls with unrelated packages,
shadowed names and mutated Java declarations. Neither publishes or writes
a project. The internal `fabric.yarn_list.stage` returns the tree to the
next pass, not a second-hop input.

## Inputs and ownership

The input schema is 1, kind `fabric-yarn-list-inputs.v1`. It has only
`schema`, `kind`, `source_tree_sha256` (the existing canonical tree
digest), `sdk_lock_sha256`, `mappings` and `inputs`. The mapping pair
uses the exact v2 archives for 1.20.1+build.2 and 1.21.1+build.3
indexed by game version. The five `inputs` roles follow the existing
Yarn classpath contract: pinned `tools`, one each of `old_api` and
`new_api`, plus `access_libraries` and `libraries` respectively.
Every jar record is an absolute `path` and a lowercase `sha256`.
The dedicated SDK lock must select the same target loader.

Use the operator-reviewed named client aggregates (exact SHA-256 in
`NAMED`) for these five API modules only: base, resource-loader-v0,
screen-api-v1, key-binding-api-v1 and lifecycle-events-v1. They are
attribution inputs, not game distributions: client classes plus the
named module classes, with the corresponding original version.json.
The source uses Fabric API 0.83.1+1.20.1 and Loader 0.14.21; the target
0.116.7+1.21.1 and Loader 0.18.4. Each classpath places compile-only
Quilt Loader 0.17.7 last. A second independent attribution puts Quilt
first. Its 78 source and 75 target overlaps with the exact Fabric Loader
are verified, **not** removed. Both outputs, diagnostics and every binding
must agree. This is not a claim of runtime equivalence across loaders.
The rule identity is separate from existing approved artifact producers.

## Proven and unproven effects

* Exact SDK class bodies, mapping members, source attribution and
  re-attributed target owners are required. A different symbol with the
  same spelling is not evidence. Unsupported constructors, hierarchy,
  bounds writes, custom getters or collisions cannot use these proofs.
* The exterior constructor remains intact. Only reads of already evaluated
  parameters are rearranged: the old full-screen height is not the
  viewport; `bottom - top` is the target height. Old left/right/top/bottom
  reads become inherited X/right/Y/bottom queries. The old left setter
  stored left and left + width; now X is set and right is derived.
* Preserve custom scrollbar methods and dispatch through a new override.
  The legacy three-double wheel method stays callable. For a proven
  ordered pane dispatcher, the four-double entry invokes it once using
  the vertical delta. Both versions of the native mouse handler supply
  that delta. List scrolling in the target ignores horizontal motion.
* Valid literal or constant identifiers keep namespace, path and throwing
  behavior. A narrowly guarded zero-argument String getter plus literal
  suffix is never evaluated twice, uses the **throwing** factory, and
  requires prior static identifier initialization in the receiver. It does
  not use the old nullable factory. Other dynamic inputs stay unresolved.
* All inherited row hit targets remain a review point, **even if javac is
  green**: the newer entry lookup omits the old scrollbar guard. Button,
  focus, render order, asset availability, optional compatibility,
  publication and the actual build are separate obligations. No shader,
  click target, graphics resource, fallback, or project callback may be
  discarded to make this stage pass.

## List-render QUADS, not global method replacement

Only a directly bound list override on an initialized client render path
can use the self-contained transaction rule. It requires one ordinary local
builder acquired from the singleton tessellator. Every use of both locals
must be accounted for, including references captured in nested classes and
lambdas. An escaping builder and the callee that receives it are held for
joint review. No signature is shortened and no pre-existing callback,
shader transition or entire method is elided.

* Keep the original branch and loop positions. The replacement starts
  each batch with `builder = tessellator.begin(mode, format)` and ends it
  with `BufferRenderer.drawWithGlobalProgram(builder.end())`. The latter
  is the operation performed by the old `Tessellator.draw()`; the target
  allocates a fresh builder per transaction, not on empty paths.
* Verify the paired SDK class bodies and mapping declarations. Require
  complete groups of four contiguous vertices and only the exact QUADS
  modes and formats. No unrelated calls, control transfers or other statements
  may split the transaction. The target finalizes the preceding vertex
  at the next begin-vertex and the last at end; attributes are complete
  before removing the old per-vertex terminator.
* POSITION requires a matrix local from the supplied draw context's
  native stack. The native matrix operations evaluate the same XYZ
  expression for ordinary GUI matrices on the reviewed JOML 1.10.5
  implementation. Do not infer this for an arbitrary caller-supplied
  matrix. The source XYZ float results were widened to double and then
  stored as floats. POSITION_COLOR and POSITION_TEXTURE_COLOR require
  integer XY, positive literal zero depth, literal byte-range channels
  and, when applicable, float UV expressions. No lossy general rewrite
  of a double coordinate to float.
* The input libraries must contain the reviewed matrix class snapshot
  (see `JOML`); the reported rule digest binds this checker separately.
  Verify each retained target call, the mode and format, and both halves
  of the closing draw/end call. A hidden builder escape or partial group
  cannot be justified by an otherwise successful target compilation.
* This covers local geometry, not rendering on a foreign thread, nested
  third-party hooks, shader selection, arbitrary texture availability,
  external builder identity, a GPU result or the runtime acceptance gate.

For a separate, explicitly reviewed whole-tree pass that can pair a
caller-owned transaction with a public callback and native access flags,
see [Yarn client UI projection](YARN_UI.md). This pass alone does not
authorize any of those changes.
