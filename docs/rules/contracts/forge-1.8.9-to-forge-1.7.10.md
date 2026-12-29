# Forge 1.8.9 to 1.7.10 backport review

**Experimental, component API 1 (PROTOCOL_V1).**
The [route inventory](../pipelines/forge-1.8.9-to-forge-1.7.10.json) names the
direction-specific implementations. The [manifest](../../../backends/forge-1.8.9-to-forge-1.7.10/component.json)
drives settings inclusion and generation of the RulePackProvider service file.

## Reviewed relationships

| Source evidence in the 1.7.10 to 1.8.9 backend | Admitted reverse input | Limits |
| --- | --- | --- |
| `Forge1710To189WorldPositions.kt` constructs a BlockPos from three integer arguments | Direct World parameter with `isAirBlock`, `getTileEntity`, `markBlockForUpdate`, `setBlockToAir` or `getBlockState(...).getBlock()` | Only signed decimal int literals or int parameters. Standalone position locals snapshot all three values at declaration. Refuse floats, effects, aliases, captured receivers, overloads and escapes. |
| [forge.direction](forge.direction.json) and `Forge1710To189Directions.kt` | The six named EnumFacing constants and offset getters, directly or through one local | Restrict every use to the shared domain. Refuse values, ordinal, dynamic lookup, unproven owners and any escape. ForgeDirection also has UNKNOWN. |
| `Forge1710To189BlockMetadataPass.kt` stores a four-bit value. The World write bridge uses a block, metadata and flags. | `Blocks.wool.getStateFromMeta(n)` for a literal 0 through 15, an exact local block projection, the same block's metadata projection, or a three-argument World write | Wool dye metadata is the only reviewed encoding. Preserve explicit flags. Refuse arbitrary blocks, computed metadata, properties, inferred flags and splitting a live World state into two reads. |
| `fml-public-owners-1710-to-189.txt` lists `common.Mod` | Explicit import and one top-level @Mod with literal or class-local `public static final String` modid/name/version, exact `[1.8.9]` range, and optional `clientSideOnly = true` on reviewed client listeners | Rewrite the annotation owner, explicit Minecraft range, and `clientSideOnly = true` to `acceptableRemoteVersions = "*"` paired with `event.getSide() != Side.CLIENT` guards and `@SideOnly(Side.CLIENT)` stripping on client fields/methods. Refuse computed attributes, `clientSideOnly = false`, and other FML owners. |
| FML initialization, event subscription, key/tick/overlay and client UI owners in the same inventory | A standalone mod class registers itself once at initialization, with FML-only (`KeyInputEvent`) or side-isolated dual-bus (`KeyInputEvent`, `TickEvent.ClientTickEvent`, `RenderGameOverlayEvent.Post`) subscribers and typed `Minecraft.fontRendererObj` uses | Route FML-only registration to `FMLCommonHandler.instance().bus()`, split reviewed dual-bus registrations across both buses, and retarget proven `Minecraft` receiver `.fontRendererObj` to `.fontRenderer` (requiring integer coordinates for `drawStringWithShadow`). Refuse float coordinates, unproven receivers, client-field initializers, inherited subscribers, nested types, and unproven SDK descriptors. |
| [Client player](minecraft.forge1710.client-player.json) | A direct local initialized from `Minecraft.getMinecraft().thePlayer` in that listener | Require the client field descriptor on each SDK. Retarget its declared type to EntityClientPlayerMP. Only null checks, creative mode tests and literal chat sends are reviewed. Preserve the message bytes. Server support for commands is outside this rule. |
| `Forge1710To189GradleBuild.kt` and the pins in `scripts/legacy_forge_inputs.json` | One literal Groovy build, Forge 2318, stable_22 and ForgeGradle 2.1 snapshot or the reviewed timestamp | Emit Forge 1614, timestamped ForgeGradle 1.2 and its bundled mappings. A supplied official 2.7 or 2.14 binary wrapper is pinned to 2.14. Refuse other plugins, scripts, ambiguous declarations and unknown checksums. |
| Legacy resource layout | One mcmod.info array record when present, pack format 1 and existing flat block or item PNGs | Retarget literal mcversion or preserve its proven Gradle expansion. Refuse duplicate keys, models and all blockstate descriptions, including single variants and multipart. Never guess an icon binding or discard a model. |

The shared Gradle DSL parser supplies block ownership, statement spans and
syntax diagnostics. The backend checks literal values, plugin order and
declaration uniqueness before applying any edits. It reparses the rendered
script and rejects parameterized closures, interpolated strings and unreviewed statements.

Keep Java 8 assignments (strictly after `apply plugin: 'net.minecraftforge.gradle.forge'`
regardless of quoting), UTF-8 compilation and named HTTPS Forge repositories
in their original scopes. Drop `minecraft.makeObfSourceJar = false` (refuse `true`)
because ForgeGradle 1.2 does not generate obfuscated source jars. A Maven name
never establishes its URL. Accept the standard resource task only with both
declared inputs and two ordered copy specifications over the main resources
(either `project.minecraft.version` or paired literal `'1.8.9'` retargeted to `'1.7.10'`).
The first expands version and mcversion in mcmod.info. The second excludes that
file. Reject extra filters, changed owners, custom template expressions and
inconsistent compatibility settings.

Parentheses around a receiver do not change its binding. Look up the
declaration at each use before classifying a World or Block operation.
A World call with a computed position, including a spawn point, cannot
use the integer expansion. Capture wool metadata in a nonconstant local
so Java still evaluates string concatenation at runtime.

Ordinary files under a namespace's `sounds/` directory pass through.
Namespace-level manifests such as `sounds.json` remain outside the reviewed
resource layout and block the migration.

Only the direction type relationship fits the catalog's guarded rename.
The structural decisions above require the backend's own checks. Source
and target class files must expose the reviewed member descriptors.
Both direction owners must be enums. The target offsets must be public
final instance fields of type `int`. A
matching descriptor alone cannot establish gameplay equivalence.

## Refusal boundary and verification

The provider exposes one build-root pass. All planners run against the
original project. Preview and apply return zero changes on refusal, before
creating even a temporary file. Report failed reads by relative input or
logical SDK archive, without copying exception details into reports.
Publication verifies file identity and bytes immediately before each move
and checks the captured occupant again. Hard links install staged files
only at vacant paths. Rollback withdraws only unchanged transaction files.
A competing edit is preserved and the error identifies the recovery journal.
This requires file keys, atomic moves and hard links on one filesystem.
A process or machine crash can still interrupt publication.

Primitive listener state survives client stripping. Only uninitialized fields
and primitive literals with optional numeric signs are admitted. A reference
to a client API in such an initializer blocks conversion.

Run `:backend-forge-189-to-1710:test`, `:shadowJar` and `:componentZip`, then
run the [component smoke](../../../backends/forge-1.8.9-to-forge-1.7.10/validation/smoke_runner.py)
with the component ZIP. It prepares the JDK 8 SDK pair automatically on
first use. An explicit `--sdk-lock` is optional for development. The runner checks supplemental 1.7.10 library
coordinates against Forge 1614's `dev.json` and verifies each JAR by SHA-256
before the offline build. The smoke compiles the source fixture, checks
the converted Java and builds the target binary. In a separate fixture a
multipart blockstate must block both preview and in-place application. The
CLI must report the offending asset and zero edits. The check compares
paths, file digests and modification times after each invocation.

Verify native sources, converted projects and any previous-hop outputs
separately. Check world writes and persistence,
direction offsets, texture registration and diagnostic deltas before claiming
Strict acceptance. The smoke fixture alone cannot qualify a real-mod matrix.
