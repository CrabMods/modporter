# Directional attachments with a water state

The opt-in `forge-native-java-waterlogged-attachment-v1` rule runs in the
ordinary experimental Forge 1.16.5 to 1.18.2 route. It does not change the
default rule set. Use a full JDK 17.

## Inputs

Pass an external UTF-8 marker to `--route-rule-inputs`. Write the profile
ID on line 1 followed by the eighteen absolute archive paths, one per line,
LF delimiters. The order is `Forge1165ConfigSlotIndex.archives`,
`Forge1165PlayerStateBindings.archiveSuffix`, then `Forge1165StatePackage.jars`.
These are the checksummed patched 36.2.31 physical client and server, named
40.3.0 target and their support libraries. Do not supply a second independent
named SDK. The route checks the marker and pins again during publication.

Use an isolated Java source set under `src/main/java`, one public top-level
block per file. The whole set is checked together. Resources, descriptors,
registry owners, subclasses and external callers must be migrated and verified
separately. A file that does not match blocks the set; the rule does not
remove unsupported files.

## Behavior

Each declaration extends the stock block and implements the stock water
interface. The constructor uses sand material. A six-entry private immutable
directional table stores explicit box shapes. The state definition holds
facing, a custom integer property with 2–16 values starting at zero, and the
water bit. The property name, defaults, geometry, declaration order and
placement attempts are kept. The first supported direction consumes one
bounded world-random draw. No supported face means no draw and no placement.

Support uses the opposite neighbor and its correct sturdy face. On support
loss the existing early air return takes priority. Otherwise a wet cell
schedules the normal water tick at the same position with the native delay.
The rule updates the queue API, not the tick priority, and retains the
author's fluid, shape, mirror and rotation logic.

### Why a type rename is insufficient

The old inherited drain cleared the water bit with update flags 3 and
returned water. The newer inherited pickup additionally checks survival
after the write and can destroy the block and request drops. The rule
generates a native pickup override instead: dry returns the empty stack;
wet clears the bit once with flags 3 and returns one new water bucket,
without an extra support read or destruction request.

Both legacy physical bindings must agree. The generated or replayed
source must resolve in the target compiler and satisfy the complete typed
contract, including the exact pickup method. Mixed generations, mutable
shape aliases, extra behavior, unexpected draws and incomplete bindings
are refused. Source comments outside changed spans are retained. No runtime
bridge or reflection is needed.

This verifies a block-level contract, not existing binary callers, world
generation, save compatibility, item interactions, rendering or the full
application. The route does not suppress inherited deprecation diagnostics.
