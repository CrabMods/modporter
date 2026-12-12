# Forge break-speed subscriber and equipment state

The route is opt-in. Use the ordinary experimental Forge 1.16.5 to Forge
1.18.2 path with a route-rule-inputs file. Its first line is
`forge-native-java-break-speed-v1`. The next eighteen lines are the
same ordered, pinned compiler inputs as in
[the active state package](ACTIVE_STATE_PACKAGE.md). Append exactly:

1. The qualified name of a separately compiled legacy annotation owner.
2. An absolute canonical path ending in that owner's package and class
   file name, outside the project.
3. Lower-case SHA-256 of that Java 8 class file.

The file is a caller-supplied compiler input. Its digest guards selected
bytes, not origin or ownership of the product. Supply the real artifact
from the original build. Only that one class is added to the old compiler,
not a surrounding archive, a directory of dependencies, or the target
classpath. No class is loaded or initialized by the migration rule.

## Eligibility

All active-state package checks remain in force, including the registered
config owner, refresh, record parser and index, equipped reader, pack
metadata and exact translations. This profile additionally requires a
typed player equipment total, its per-stack producer, and one top-level
Forge break-speed subscriber. The legacy class supplies the subscribed
mod ID as a public static final String constant. The declaration, legacy
Mod annotation, active owner and descriptor must agree. The actual
javac-attributed annotation constant is written as a string literal,
just as it is emitted into the compiled annotation. This is not entry
point migration or permission to remove any application class.

The subscriber uses the default side set, Forge bus, priority and
cancellation behavior. It reads a live enable flag, obtains the event's
player, checks water, totals the bound equipment record, tests the water
tag at eye height, reads Aqua Affinity from the head stack, applies
separate base and per-level live configuration values, and handles the
off-ground factor. In particular, keep the preceding listener's **new**
speed, not the event's original speed. Preserve the exact compound
assignment narrowing points; multiplying in only float or postponing
rounding is not equivalent.

The live flag must be the actual BooleanValue defined on the same
builder by a literal key and a boolean default, not a nullable field,
a borrowed flag, or a second builder. A direct, unlabelled flag or
double rate is admitted only if its exact declaration is read here.
An unconsumed direct definition cannot authorize an unrelated setting.

In the subscriber only proven import and type spans and the constant
reference change.
No replacement event, fabricated player, loadout filter, compatibility
runtime or extra subscriber is generated. A different callback, an
additional effect, an unresolved role, a mismatched producer, mixed
generations, or a changed dependency must leave the source and pack
unchanged. The final gate rechecks the owner file as well as Java,
metadata, translations and SDKs before releasing rollback copies.
This is rollback on detected failure, not process-crash atomicity.

## Validation scope

Use `modporter.equippedPackage.marker` with the complete eighteen-input
active-state marker for `Forge1165BreakSpeedTest`. The test compiles its
own distinct legacy constant producer against the real old Forge API and
checks a different subscriber and loadout, preview and replay, refused
events, refused authorities and a concurrent producer edit. It changes
neither previous profiles nor previously published tests.

For native checks, use the original legacy runtime class and the exact
emitted target class. Scan the actual classes and let FML subscribe the
handler. Exercise the public Forge factory with preceding and trailing
listeners, cancellation, independently varied water, eye and ground
conditions, live inventory, enchantment tags, configuration reloads and
raw floating-point results. In-memory player states do not by themselves
establish world physics, a full client or server session, or acceptance
of the enclosing application.
