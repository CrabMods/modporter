# Explicit virtual World reads over fresh positions

This is an opt-in profile on the existing Forge 1.8.9 to 1.12.2 Analyze and
Port pipeline. It extends the exact 2.2.0 decoration route and uses the same
external catalog. It does not mutate the catalog or install any runtime.

1. Follow native-decoration-v22/README.md for the 14-line input file and
   external catalog. Keep the exact provider slot and shared 2.2.0 modules.
2. Build the additional component in ../runtime/blockread-v1.0.0. The expected
   SHA-256 is `99d6427808ae703a9631c20789be5e1961c650e4f3228cef35f35538a11b8780`.
3. Change only the first line of the input file to
   `forge1122-typed-incremental-world-read-v1`. Append two lines:

       forge1122-scoped-world-read-runtime/1
       /canonical/absolute/path/to/modporter-blockread-1.0.0.jar

4. Run the same Analyze and Port commands as for the decoration route with
   this new selector. Keep both the selector and all three dependency artifacts
   outside the source directory. Compile with all three modules and install a
   single copy of each standalone artifact on each side. The two early plugins
   require their own unmodified Forge 2859 game-class inputs.

The new source selection requires the attributed native World#getBlockState
slot, an exact private instance field, local or formal of type World, and
a direct source-defined integer-snapshot projection on a formal. The projection
must be the fresh constructor verified by the existing coordinate proof, not
merely a method of that name. The direct result must initialize a native state
local or return from a method of exactly that state type. No public extension
is rewritten. Only those two corresponding old/new calls are normalized in
the cross-file edge proof, after both concrete symbols, arguments, receivers,
ABI and exact source spans have been checked. Source-declared World subclasses
require a different contract. Method references, casts, computed receivers,
interposed calls, comments inside a selected expression and shadow helpers
are not a license to rewrite.

This targets behavior, not the number of javac errors. An ordinary call can
already compile after updating the position descriptor and still use the wrong
X/Z validation, getter order or target height override. See the runtime
README for the scoped entry and its limits. No automatic source-route label is
equivalent to runtime installation, world-generation parity or a complete mod.

## Replay scope

Set MODPORTER_FORGE189_WORLD_READ_INPUTS to the 16-line selector and
MODPORTER_FORGE189_DECORATION_CATALOG to the external catalog for
ForgeTypedWorldReadPassTest. The runtime proof/render.py creates sources for
the old ForgeBin and installed target, not replacement game binaries.
With no caller arguments it renders the base matrix. For the generated-only
test additionally specify the qualified source carrier and reader via
`--carrier` and `--reader`. The reader must offer a World constructor, one
state(carrier) local-initializer method and one other(World,carrier) direct
return. Compile it independently against the original and ordinary Port
outputs. Rebind the target test and callers with the pinned official SRG
mappings, using actual Forge loaders. The old observer and target observer
are loaded as mods for the pre-init ownership check.

The retained generated comparison has 1,210 rows with two fresh reads per
row. A real World subclass captures both requests, delegates to its parent
and deliberately changes the native height result. An independent verifier
in proof/verify-generated.py checks both observed files, including order,
counts and argument identity checks in the entry. This is separate from the
18,226-row base runtime matrix; the generated test does not repeat it.
