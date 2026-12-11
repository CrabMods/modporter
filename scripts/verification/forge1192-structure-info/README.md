# Reviewed StructureBlockInfo component reads
`Forge 1.20.1 → Forge 1.19.2`

The modern native structure carrier is a record. In the legacy native
class, `pos`, `state`, and `nbt` are public final fields initialized by
the same constructor roles. The 1.20 accessor bodies directly return those
stored references. The closed source scope rewrites direct
`info.pos()/info.state()/info.nbt()` into corresponding legacy field reads
without duplicating receiver evaluation or copying NBT.

Only a fresh exact native carrier in a `final` root method local qualifies,
and all references to that local must be direct supported component reads.
The carrier itself cannot escape, be compared, be hashed, or be tested as
a record. Modern record equality is value-based; legacy reference equality
is not. Calls on nullable/external or otherwise unresolved carriers and
full processor lifecycle are deliberately not covered. This rule does not
rewrite engine dispatch, world generation, or authored placement logic.

Multiple Aether 1.5.2 and Twilight Forest 4.3.2508 processors use these
three native accessors. They motivate the API rule, but their external
processor parameters are not automatically admitted, and no full mod
compatibility is claimed. Rule detection contains no mod or content IDs.

## Optional normal input

Invoke the existing reviewed Forge route with `--experimental
--route-rule-inputs manifest.tsv`. The first manifest row is
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_STRUCTURE_INFO_COMPONENTS`.
Include every `file<TAB>sha256<TAB>relative-source-path` row from the fixed
static ForgeGradle source envelope, plus separate `staged<TAB>path`,
`modern-classpath<TAB>path`, and `target-classpath<TAB>path` lines.
Stage one source file with only the exact supported modern accessor
parentheses removed. Each ordered compiler TSV row has an artifact
SHA-256, a tab, and its absolute path.

The modern compiler path starts with the exact patched server record
projection `7bb214cbf9339a0fddf5447dbecf755cc1d3d0a850b685ad28e0b9a3d09f3f68`,
the already verified nominal projection
`1df103854457e2babff912775f3ed8ab6f9a871c87ee5746cafacb14476215f1`,
and state support `3352a3f95740cf567f6ce47bf6c322a712803f761607b0ee310acad8e54a954a`,
followed by dependency libraries without a duplicate role class. The
target begins with the official-named Forge 43.5.0 joined compiler
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

`python3 derive-structure-info-projections.py JDK_BIN FART FORGE_PATCHED
VANILLA_SRG MAPPINGS NOMINAL_PROJECTION MODERN_RUNTIME_TSV NEW_DIR` restores
both new compiler JARs from authenticated existing official inputs. The
runtime TSV starts with original vanilla SRG, followed by publisher Forge
and actual dependency libraries. The source-only producer verifies
publisher artifacts, derives just the intended declarations, and verifies
both exact outputs. It neither downloads nor redistributes vendor bytes.
The verified mapping is the existing SRG-to-official 1.20.1 table used by
the composed registry proofs.

## Native negative/positive witness

`StructureSlotTrace.java.in` is an independent no-world Java witness. For
modern production SRG substitute `POS_ACCESS=f_74675_()`,
`STATE_ACCESS=f_74676_()`, `NBT_ACCESS=f_74677_()`; compile and run with
the pinned Forge 47.3.0 patched archive first, then official vanilla SRG
and actual runtime dependencies. For legacy named substitute `pos`,
`state`, and `nbt` and use the actual target compiler classpath.
The 257 position and NBT alias/readback rows, with a null state component,
match at `f7f608e53c88759f50bb01ad30d358ff9ac2d81e183cd3e31bb6d364d715e6d4`.
The final equality row differs exactly as expected. Component descriptors
and emitted access order are separately verified by actual javac and
javap. No game/server, world, player, or live placement is involved.
