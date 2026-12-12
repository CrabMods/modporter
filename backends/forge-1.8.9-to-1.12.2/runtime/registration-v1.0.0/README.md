# Closed, fresh registration support for Forge 2859

The module provides typed constructor operations for independently proven,
fresh registrations in the active pre-initialization container. It is not an
emulator for arbitrary Class objects. It performs no runtime reflection,
class-name lookup, discovery, dynamic constructor selection or game patching.

## Contract

* Evaluate the caller's arguments before the operation. Reject a missing
  name with the original exception and message before constructing an item.
  The implicit default is a plain ItemBlock. A null class means **block only**.
* Construct the selected item before the first registry write. The six stock
  2318 public (Block) constructors are independent direct operations. The
  legacy ItemSnow subtype flag must be restored; metadata remains identity.
  A custom factory is only a binding point for a proven, direct, nonthrowing
  original constructor with that descriptor; it does not accept a Class token.
* Derive the namespace from the live active mod or a nonempty explicit prefix
  using the old last-colon and locale semantics. Require an injective 2859
  registry projection; never silently replace a key under case folding.
  Preserve original spellings for this write cohort. Neither the default AIR
  key nor the modern AIR item substitutes for an absent original association.
* The operator must establish identity, freshness, an unchanged active owner,
  non-reentrant pre-init writes, no competing writes or substitutions, and
  matching downstream name consumers. Raw 2859 keys are lowercase. Use the
  original registry snapshots for legacy data reads. A mixed-case projection
  does not migrate a saved world or an asset path by itself.
* Existing registry names, dynamic class inputs, throwing factories, constructor
  side effects outside the proven contract, varargs and later registration are
  not admitted by this runtime contract. A true 2318 throwing constructor is
  wrapped by the legacy loader; directly invoking that constructor is observably
  different. Never substitute another item or turn off the affected call.
  The final registry checks detect violated assumptions, not a rollback
  transaction against arbitrary third-party callbacks.

## Build

Run `python3 build-local.py` with `--java-home` pointing at Temurin 8u514-b01,
`--old` the 2318 stable-22 named SDK, `--named` the installed 2859 client named SDK,
`--minecraft` the original 1.12.2 server, `--asm` the original asm-debug-all 5.2,
`--mcp` the 20171003-1.12 mapping ZIP and `--output` a new path. It checks input
pins, role signatures and one reversible binding of Item.setHasSubtypes to
func_77627_a. The runtime contains only its anchor, direct operations and
factory interface. Expected SHA-256:

    c9cb857a3349ab3759ab35788c7fbc8f746252a3ba94f2e90cdab66d9ab18981

Use the exact runtime as a compiler input and a single mod on both sides.
Do not use a named-only helper as a production artifact.

## Independent registration probe

Run `python3 proof/render.py old left` and `python3 proof/render.py current right`.
Use the [existing physical server loader](../biome-v1.0.0) with fresh game
directories and separate compile outputs. Compile each LoaderEntry and Delegate
with their corresponding SDK, and the current one with the pinned bridge.
Compile Controller separately, package only it in lookupfixture.jar, and put
that mod in each side's mods directory. Put the exact bridge only in the
target mods directory, never on the launcher bootstrap classpath. The current
harness binds its factory only after real mod discovery. Early construction
in the test entry's static initializer failed with a missing factory class.

Use the target-only proof/loader.srg map with the verified test-consumer
mapper; it includes the inherited descriptor on the test item override.
No hand-written game implementations are involved. Run each with
`--tweakClass check.boot.Delegate`, capturing loader output and the four
phase observations. Concatenate PREINITIALIZATION, INITIALIZATION,
POSTINITIALIZATION and AVAILABLE .obs files in that order, then check:

    python3 proof/verify.py --old left.obs --bridge right.obs \
        --raw right-loader.log --runtime modporter-block-registration-1.0.0.jar

The fixture performs 11 pre-init writes and checks 144 records across four
real loader phases. A target-only collision control must fail before writing.
This is a dedicated loading test of selected registration semantics, not
an unrestricted registration API, a CLI output or full-mod acceptance.
