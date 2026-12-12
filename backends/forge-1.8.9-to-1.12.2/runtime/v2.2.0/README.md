# Forge 1.12.2 native decoration slots, shared runtime 2.2.0

This successor preserves the nine non-container ABI classes from 2.1.0
byte-for-byte. It adds one helper, two public access declarations and a
pre-initialization linkage check. Use exactly one version of the shared
runtime; it is not a drop-in replacement for consumers pinned to [2.1.0].

## Contract

In 2318, Decorate.type and DecorateBiomeEvent.pos are public final instance
fields. In 2859 both are private final and have overridable getters.
The two added AT entries widen visibility, globally, without changing
finality. The helper reads the original slots with GETFIELD on the evaluated
receiver, not an overridable getter. No class or member is discovered by the
helper at run time. Neither game classes nor temporary compilation views are
shipped. Absence of either visibility change prevents linkage in pre-init.

The contract is **an event read**, not an entire world generator. In particular:

* TREE is tested by enum identity, never by ordinal. New enum members have
  shifted the numeric positions.
* pos is the event origin, not Decorate.getPlacementPos(). The 2859 creator
  taking a ChunkPos stores that chunk's block origin at y=0. The direct
  BlockPos constructor retains its supplied origin.
* The old TerrainGen.decorate overload forwarding a BlockPos and its target
  counterpart are not generally equivalent: the target creates a ChunkPos
  first. All 32 unaligned control posts differed. This ABI cannot reconstruct
  coordinates already lost by an upstream producer and does not port it.
* Null event receivers fail. The target BlockPos constructor's behavior for
  a null position is not a claim of this read-only ABI.

## Offline build

Use Temurin 8u514-b01 and exact physical inputs. Both game SDKs, the prior
shared module, dependencies, added AT configuration and output are pinned.
The original Forge AccessTransformer prepares two temporary classes for javac.
A normalized class comparison checks that the only changes are the two
visibility masks. An instruction check rejects any game method call from the
new helper and verifies two direct field reads per slot, one in the probe
and one in the implementation.

    python3 build.py --java-home "$JAVA8_HOME" --old "$OLD_2318_NAMED" \
      --sdk "$SERVER_2859_NAMED" --asm "$ASM52" --guava "$GUAVA21" \
      --launchwrapper "$LAUNCHWRAPPER" --log4j "$LOG4J_API" \
      --base "$RUNTIME_210" --output forge1122-legacy-runtime-2.2.0.jar

SHA-256: 8620902fd55277cdfe1500788ab7a63b71a512904c1b272f4021c93dec03ce97.
Install the exact artifact as a standalone mod on each side before launch.
The consumer compile classpath uses the same JAR; an access-widened
Minecraft compile SDK is not needed for callers of this helper.

## Evidence

The 2318 development and installed 2859 server loaders registered observers
from a real mod's pre-init and reached AVAILABLE. The target independently
loaded the provider plugin and this shared module, discovering all 13 access
rules. No test manually registered an AT or supplied a replacement SDK at
game load. Removal of either additional field entry independently caused a
native IllegalAccessError before matrix evaluation.

For 266 coordinate triples, 16 legacy event kinds plus null, and three
construction paths (retained position, hostile override and chunk origin),
the event result and coordinates matched. Controls using overridable getters
or the placement position each differed on 4,522 rows. Additional rows
cover null event receivers and 32 native TERRAIN_GEN_BUS posts. Check the
two actual capture files without relaunching Forge:

    python3 proof/verify.py --old old/decoration.obs --target target/decoration.obs

The 13,600 expected lines are independent of the Java implementation.
This is not full game, client, save, graphics, or whole-project acceptance.
