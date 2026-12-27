# Forge 1.8.9 to 1.7.10 backport review

**Experimental, component API 1 (PROTOCOL_V1).** Linux JVM compilation, JUnit,
packaged smoke, native mod matrix and runtime verification are pending. The
[route inventory](../pipelines/forge-1.8.9-to-forge-1.7.10.json) names the
direction-specific implementations. The [manifest](../../../backends/forge-1.8.9-to-forge-1.7.10/component.json)
drives settings inclusion and generation of the RulePackProvider service file.

## Reviewed relationships

| Source evidence in the 1.7.10 to 1.8.9 backend | Admitted reverse input | Limits |
| --- | --- | --- |
| `Forge1710To189WorldPositions.kt` constructs a BlockPos from three integer arguments | Direct World parameter with `isAirBlock`, `getTileEntity`, `markBlockForUpdate`, `setBlockToAir` or `getBlockState(...).getBlock()` | Only signed decimal int literals or int parameters. Standalone position locals snapshot all three values at declaration. Refuse floats, effects, aliases, captured receivers, overloads and escapes. |
| [forge.direction](forge.direction.json) and `Forge1710To189Directions.kt` | The six named EnumFacing constants and offset getters, directly or through one local | Restrict every use to the shared domain. Refuse values, ordinal, dynamic lookup, unproven owners and any escape. ForgeDirection also has UNKNOWN. |
| `Forge1710To189BlockMetadataPass.kt` stores a four-bit value. The World write bridge uses a block, metadata and flags. | `Blocks.wool.getStateFromMeta(n)` for a literal 0 through 15, an exact local block projection, the same block's metadata projection, or a three-argument World write | Wool dye metadata is the only reviewed encoding. Preserve explicit flags. Refuse arbitrary blocks, computed metadata, properties, inferred flags and splitting a live World state into two reads. |
| `fml-public-owners-1710-to-189.txt` lists `common.Mod` | Explicit import and one top-level @Mod with literal modid, optional name, version and exact [1.8.9] range | Rewrite the annotation owner and explicit Minecraft range. Refuse computed attributes, nested annotations and other FML owners. |
| `Forge1710To189GradleBuild.kt` and the pins in `scripts/legacy_forge_inputs.json` | One literal Groovy build, Forge 2318, stable_22 and ForgeGradle 2.1 snapshot or the reviewed timestamp | Emit Forge 1614, timestamped ForgeGradle 1.2 and its bundled mappings. A supplied official 2.7 or 2.14 binary wrapper is pinned to 2.14. Refuse other plugins, scripts, ambiguous declarations and unknown checksums. |
| Legacy resource layout | One literal mcmod.info array record when present, pack format 1 and existing flat block or item PNGs | Only mcversion changes in the record. Refuse duplicate keys, models and all blockstate descriptions, including single variants and multipart. Never guess an icon binding or discard a model. |

Only the direction type relationship fits the catalog's guarded rename.
The structural decisions above require the backend's own checks. Source
and target class files must expose the reviewed member descriptors. A
matching descriptor alone cannot establish gameplay equivalence.

## Refusal boundary and verification

The provider exposes one build-root pass. All planners run against the
original project. Preview and apply return zero changes on refusal, before
creating even a temporary file. Successful publication replaces files
individually with atomic moves and attempts rollback on I/O failure. This
does not guarantee recovery from a process or machine crash during publication.

The next Linux run should execute `:backend-forge-189-to-1710:test`, package
both distributions and run the [component smoke](../../../backends/forge-1.8.9-to-forge-1.7.10/validation/smoke_runner.py)
with the locked legacy inputs. Verify the native source, converted project
and any previous-hop output separately. Check world writes and persistence,
direction offsets, texture registration and diagnostic deltas before claiming
Strict acceptance. The smoke fixture alone cannot qualify a real-mod matrix.
