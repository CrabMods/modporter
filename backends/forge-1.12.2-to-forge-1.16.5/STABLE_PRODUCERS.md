# Stable-39 producer declarations (opt-in)

This profile is a source contract, not a patched target SDK or a runtime bridge.
A producer must be proved against Forge 14.23.5.2860 / stable 39 on the source
side, then independently against both 1.16.5 MCP 20210309 stock projections.
It never changes the global Forge ABI allowlist.

## Reproducing the inputs

Use the unchanged repository test exporter
`src/test/resources/com/modporter/rules/forge189to1122/export-forge1122-named-sdk.js`
at commit `87f7ff8bcff206e884a833916802265669950ae6`, SHA-256
`e8d94c900d6d6f03a3a2d29ae5b3af3d95ecae595b9330126fcbb356fb7cab1b`.
The exporter is offline tooling, not code executed by the provider. Use the exact
1.12.2 client, Forge 2860 installer layout, and MCP stable 39 archive. In
particular, a differently named but numerically similar snapshot is not accepted.

| Source input | SHA-256 |
| --- | --- |
| Official 1.12.2 client | `8ada07da5ee77dad3527bd7278fbd05ee1fc8a597813b216a871a2d7d64cc64f` |
| Official 1.12.2 server (installer layout) | `fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e` |
| Forge 14.23.5.2860 installer | `ea7c33ba95e3993a98d0e9e38168c0759ec323a18675a71d938e1f3f70e6e8e7` |
| Embedded 2860 universal | `cd3fbf85d7ca744507fd6a37a41b90122d43e616a4f8962332b1b658655e8a64` |
| mcp_stable-39-1.12.zip | `13a31f28c11f8f395ffe7e8563ade459f5a0ee46493abbbde3ce6e9493ac4152` |

From the installed server directory with the original Forge manifest paths,
use a fresh output and Temurin 8u514-b01. Use the exact publisher dependencies
for `PATCHER_CP`, in order: asm-debug-all 5.2, launchwrapper 1.12, lzma 0.0.1,
commons-io 2.5, Log4j API/core 2.15.0, Guava 21.0, commons-lang3 3.5,
jopt-simple 5.0.3. Use absolute paths to these validated local files.

```sh
MODPORTER_FORGE1122_NAMED_SIDE=CLIENT \
MODPORTER_FORGE1122_UNIVERSAL="$FORGE_2860" \
MODPORTER_MINECRAFT1122_CLIENT="$CLIENT_1122" \
MODPORTER_MCP1122_SNAPSHOT="$STABLE_39" \
MODPORTER_FORGE1122_NAMED_EXPORT="$NAMED_2860" \
    "$JAVA8/bin/java" -Xmx580m -Dlog4j2.formatMsgNoLookups=true \
    -cp "$FORGE_2860:$PATCHER_CP" jdk.nashorn.tools.Shell "$EXPORTER"
```

Expected client export: 4,729 classes, SHA-256
`c1f251be000c014ac05e18c0ca6cf1382281171186ffd76907844aa4197eb53c`.
This is a compiler control, not a bootable game. Do not redistribute any of
the game binaries or projections. For target projection preparation only,
follow [STOCK_GEOMETRY.md](STOCK_GEOMETRY.md); do **not** enable the geometry
profile for this producer.

## Identity-copy serializers

Use these settings with normal experimental Analyze and Port. Keep the normal
route's existing 2859 ABI for its existing passes. It cannot replace the
stable-39 export for this role, even if one class matches.

```sh
export MODPORTER_FORGE1122_SOURCE_ABI="$NAMED_2859"
export MODPORTER_FORGE1122_STABLE39_CLIENT="$NAMED_2860"
export MODPORTER_FORGE1165_STOCK_MCP_CLIENT="$PROJECTION/client-stock.jar"
export MODPORTER_FORGE1165_STOCK_MCP_SERVER="$PROJECTION/server-stock.jar"
export MODPORTER_FORGE1122_STABLE_PRODUCERS=identity-serializer
```

`forge1122-1165.stable-identity-serializer` verifies a one-type-parameter
interface extending the native `DataSerializer<V>` and changes only the
import and inherited type to `IDataSerializer<V>`. It retains both authored
defaults, even though the target also supplies a key factory. The key must
be a fresh `DataParameter<V>` built with the original integer and exactly
`this`; copying must return the original argument, including null, without
conversion or defensive cloning. Comments, declarations, and bodies stay
byte-for-byte identical apart from the two typed spans.

A key's string representation changes on the target. The probe does not
equate it with the old inherited Object representation. Unverified local
consumers, other interfaces, registration and packet readers/writers are
outside this role. Unsupported overrides, mixed preimages, an unresolved
target peer or changed inputs hold the coordinated Java/resource transaction.
The typed proof uses the whole bounded main Java source graph, Java 8 APIs
and disabled annotation processors. It does not load application classes.

External callers, mutable-object policy, serializer ordering, registry
identity, packet layouts, save compatibility, and patched Forge deployment
require additional proofs. The independent 36.2.34 observations are not
the requested 36.2.42 named release.

## Simple rock and pillar constructors

Use the same pins above and select `simple-rock`, or the exact combination
`identity-serializer,simple-rock` to project both roles before the two target
compilers check the complete graph. These are explicit opt-ins, not default
rewrites. Standard project language and stock blockstate roles may share
the transaction. One failed peer prevents all of their changes.

`forge1122-1165.stable-simple-rock` accepts an entire concrete declaration
directly extending `Block` or `BlockRotatedPillar`. Its only member must be a
public no-argument constructor. In order, the authored calls must select
rock material, stone sound, hardness and then resistance. Float arguments
must be direct nonnegative finite literals. Reordering the setters, dropping
a comment inside the replaced span or inheriting an unrelated setter is not
permitted. The target retains rock and stone sound and requires a tool.

The old setter multiplies its argument by three and overwrites the floor
established by the hardness setter. The observable getter divides by five.
Preserve both float roundings and reject intermediate overflow. For example
`0.7F` gives `0.42F`, whereas multiplying by `0.6F` changes the low bit.
The old rotated pillar's **constructor** selects X. This differs both from
the new constructor's Y and from old metadata zero's Y. The generated
constructor explicitly restores X; it does not reinterpret metadata zero.

This proof covers constructor state, not distribution, harvesting events,
registration, item forms, external subclasses, placement callbacks or save
upgrades. Unverified in-project consumers, constructor references and
incomplete source graphs are held. No game binaries are embedded or loaded.

## Full-width signed coordinate frames

Add `full-width-position` after any selected earlier profiles. For example
`identity-serializer,simple-rock,full-width-position` activates all three.
Only for this role, add these separate inputs from the two original game
library manifests:

* `MODPORTER_FORGE1122_STABLE_SOURCE_NETTY`: netty-all 4.1.9.Final,
  SHA-256 `fd5ad66cdd0a496d281b26c699f4511da7c3f95083659ebb7bae22dab876581a`.
* `MODPORTER_FORGE1165_STOCK_TARGET_NETTY`: netty-all 4.1.25.Final,
  SHA-256 `972642d0037706485747d34ce50fd67a15f0ed3d8a781882d683824c9977bc86`.

These are independent controls for the stock profile, not replacements
for the existing Forge named or legacy shared-runtime inputs. The pinned
Netty API precedes any bundled copies in the dedicated distribution.

`forge1122-1165.stable-full-width-position` requires a complete pair of
static packet routines. Each writes or reads all three X/Y/Z components
as separate signed Java ints, in order, using the same borrowed ByteBuf.
A five-byte cap is the full VarInt width. Use the target PacketBuffer's
native VarInt operations over that same buffer; do not translate this to
a packed position long or ZigZag, truncate a component, or retain/release
the borrowed input. An optional paired UUID codec must retain both long
halves in their original order. Both source and target compilers prove
the method descriptors and symbol identities. No registry, channel or
unreviewed caller is part of this scope. Smaller or dynamic caps, strings
and shorts still need their separate wire contracts.

## Finite enum direction maps

Select `direction-map` on its own or append it after the other selected
roles. For all four, use the literal ordered setting
`identity-serializer,simple-rock,full-width-position,direction-map`.
The Netty inputs are necessary only if the position profile is enabled.

`forge1122-1165.stable-direction-map` proves both native enum owners and
their six constants. Only the explicit import and the type of the static
mapping method's direction parameter change. The selector must be that
parameter, not an ordinal, callback, or computed value. A local map can
also switch directly on `this`. Each arm must return one of the original
local enum constants or null, including an explicit default. The proof
compares all six outcomes and each local mapping independently; it does
not assume that the two enums use the same order or even the same names.
Null is still dispatched by the original switch. Stateful constants,
fall-through, data tables and callers with unverified descriptors are held.

## Canonical coordinate transforms

Select `vector-transform` on its own or append it after any previously selected
stable-39 profiles. It does not require Netty on its own. This covers a complete
stateless numeric producer with typed static transforms. The graph must close
over a direct double-vector allocation and a yaw calculation. It can also
use integral vectors, a stateless selector enum, and a paired three-double
compound codec with the same keys and corresponding axes. A helper receiving
all three evaluated values preserves left-to-right evaluation and canonicalizes
zero exactly at old double-vector creation. Native yaw is still virtual: a null
result remains null. A returned vector without a negative zero retains its
identity rather than being needlessly copied.

Older `Vec3d` normalizes negative zero on construction. `Vector3d` does not.
Blindly translating the import or applying a single correction to an eventual
NBT serialization is insufficient. Keep the original float trigonometry,
arithmetic grouping, narrowing points, integer floor, and the order of the
author's operations. No additional normalization of the vector's length or
the author's choice of rotation matrix is implied. The .2859 snapshot does
not even expose the stable-39 spelling `length()` and may not replace that input.

`forge1122-1165.stable-vector-transform` concerns native values in the old
constructor image, numerical content and the paired tag values. It is not a
proof of external ABI consumers, raw boxed tag identity, independently modified
subclasses, mutable state, unverified method references or a world save upgrade.
Only the two precisely checked private helpers may be present on the projected
side. Rebinding their native symbols or changing their source holds the project.

Raw NaN bits are not a reproducibility contract. A controlled JVM mode
can compare the entire trace bit for bit; a default optimizing JVM may select
different NaN signs or payloads for the same expression, including when only
the compilation mode changes on the original class. Do not canonicalize
the observations to conceal a raw comparison failure. Non-NaN differences
(including a signed zero) do not qualify for this distinction. A consumer
requiring NaN payload identity needs a separate, stronger proof.

## Native tag collectors

Add `tag-collector` last. This role needs the two separate transport inputs
listed above, plus `MODPORTER_FORGE1165_STOCK_LOG_API` SHA-256
`ab9cadc80e234580e3f3c8c18644314fccd4b3cd3f7085d4e934866cb561b95d`.
The last artifact is the Log4j API 2.17.0 compiler control (publisher metadata
for 1.18.2). It is intentionally identified separately from the 1.16.5
stock manifest. Both logging descriptors are independently checked against
the target server. No log implementation or game JAR is embedded.

`forge1122-1165.stable-tag-collector` covers the native list collector and
an optional paired byte-array collector. Preserve supplier freshness,
identity finish, the original flags, the returned accumulator and the
ordered merge. Replacing append with a normal List.add is wrong: it throws
for End and mismatched elements, where the legacy implementation warned
and left the contents unchanged. Preserve the two warnings and do not read
the tag ID an extra time. A bound method reference also checks its receiver
even for an empty traversal; a naive lambda does not. Merging a nonempty
list into itself must append exactly its first element and fail fast rather
than keep iterating the growing destination. The optional byte-array
finisher separately preserves a copied prefix versus a full-capacity
backing array and the combiner's consumption of the right buffer.

Authored tag implementations, foreign callbacks in the list lifecycle,
open consumers, changed ordering and altered compatibility methods are
outside the proof. The diagnostics and merge contract are for native
built-in tags and collector-supplied lists, not arbitrary concurrent
modification or externally injected implementations.


## Equipment callback interfaces

Select `equipment-callback` alone or after the preceding profiles.
`forge1122-1165.stable-equipment-callback` verifies a complete public
interface declaring only plain abstract void notifications. Parameters,
in order, must be a native living entity, an item stack and a native
equipment slot. It preserves method names and order and rebinds the
two changed binary owners in every descriptor. No numeric slot remaps
are performed: within-group index, inventory slot index and enum ordinal
are three different concepts. The roles must resolve to the native type
hierarchy and the ordered six-label enum on each independently checked side.

Inherited contracts, overloads, external annotations, bodies, consumers
in the source graph and local implementations require a wider proof.
This is not a binary patch for an already compiled mod or a claim about
equipping items in a running world. Consumers outside the closed graph
must be migrated in concert before integration.

## Bounded attribution lifetime

All selected profiles share javac's parsed and attributed Java units only within
the same preview or apply transaction. The compiler key includes ordered pinned
binary paths, role side, ordered source paths and exact immutable source text.
The normal input readers and binary digest checks remain in force. The source
compiler and the two candidate-side compilers are separate; a second invocation
does not reuse an in-memory graph. All file managers close before any installation.

Each rule still validates its own imports, declarations, consumers, evidence and
ABI. A selected declaration in one role is still an unverified consumer for a
different role. No javac decision, accepted edit or test result is shared across
producers. Changes to the source graph, class path, side or proof boundaries
fail the original checks rather than reading a prior result.

### Opaque persistence callbacks

Select `opaque-tag-callbacks` in `MODPORTER_FORGE1122_STABLE_PRODUCERS` with the source, stock client/server
and Netty pins above. Only integral frames may share this producer profile. When the same source tree
contains a verified common translation forwarder it may additionally use that forwarder's stock-client
and stock-server checks, but not dependency remapping, another source root or arbitrary Java writers.

The callback receives a native compound, or an abstract tag for a predicate. The producer changes
the parameter declaration and import, **not** a payload. It follows project-declared marker interfaces
transitively. A supported generic delegate binds an original value, one key and two typed interfaces,
either separately or from a combined codec. The only permitted read assigns the callback's return;
the only permitted write forwards the original value, native object and key. There is no replacement
buffer, tag allocation, route via a string name, catch clause or compatibility shim.

One transaction checks the source and both projected compiler graphs. An earlier compound writer
must not change a single declaration before that transaction, even when the transaction ultimately
refuses. An implicit receiver outside the declaration inventory holds the graph. Stored native tags,
payload mutations, arbitrary implementations, untracked callers and changed dispatch do not qualify.
This bounded source proof neither rewrites external binaries nor establishes a complete transport,
persistent world or loader deployment.

### Integral persistence and packet frames

Select `integral-tag-frames`, or `opaque-tag-callbacks,integral-tag-frames` to prove both families
in the same transaction. The ordering shown is required. Use the source, stock client/server and
Netty pins described above, and set `MODPORTER_FORGE1122_STOCK_GUAVA` to the publisher's Guava
21.0 (SHA-256 `972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480`).
Do not set that Guava pin for opaque callbacks alone.

A concrete codec owns one integral value. Its source-declared contract supplies four operations:
read and write a native compound under the caller's key, and read and write a packet. Attribute
all four independently. A boolean, byte, short or int tag keeps its native width. An int may be
fixed-width **or** a VarInt on the wire. An unsigned byte in an int field requires a symmetric
eight-bit mask and cast on the tag side and an unsigned read paired with a byte write on the wire.
Only the compound type and corresponding native selectors are rebound. Keep the existing presence
guard (or its absence), field assignment, packet calls, range policy and dirty-state logic intact.

The source graph must close over its contracts and helper types. Unsupported payloads, omitted
channels, differently keyed guards, narrowing, extra side effects in a transfer, hidden consumers
and unresolved dependencies hold the transaction before changes to source or resources. A codec
proof does not authorize external binary consumers, packet registration, scheduling, live network
transport or a world upgrade.

### Byte and integer array frames

The same `integral-tag-frames` ownership check also accepts single-field primitive array codecs.
A byte array packet uses the native length-prefixed byte methods; its explicit null branch writes
a fixed-width zero. An int array packet carries a VarInt **count** followed by fixed-width ints.
The count getter must return zero on null and otherwise the same field's length. The reader must
allocate that count before filling the field, in order, through a zero-based unit-step loop.

The tag operations retain the original array reference. A discarded getter result must remain
discarded; an assigned reference must still be assigned. Do not copy a payload, replace the
null marker with an empty packet, fold field access into a different accessor, or substitute
a VarInt-array helper. Only declarations and tag selectors change. The existing packet format,
error handling, null state, and partial assignment on a failed read are not normalized. This
is not permission to accept untrusted packet sizes; transport policy stays with the application.

### Optional UUID frames

An integral frame may also carry a nullable UUID as an ordered pair of longs in a fresh child
compound. This is **not** a native UUID tag. Attribute both keys on both callbacks; they must be
different, and their most/least-significant ordering must agree with reconstruction. The source
publisher's imported `Constants.NBT.TAG_COMPOUND` is resolved as a public static final compile-time
int equal to 10. Rebind only that typed guard and drop the now-unused import. The target compiler
must resolve the original key and the two-argument `contains` test against the native compound.

Absent and wrong-kind reads clear the field. An absent write leaves any existing child untouched.
On the wire a boolean always comes first; only the true branch sends the immutable UUID. Replacing
this custom payload with either generation's convenience UUID method changes the schema. Preserve
the existing getter calls, null behavior and dirty notifications. Other optional object, container
or self-referential tag graphs are outside this proof.

### Closed integral codecs require fixed native receivers

The opt-in `integral-tag-frames` profile validates source subclasses of the native
compound and packet classes across the entire attributed Java graph. This includes
member, local and anonymous declarations, even in a file with no reference to the
selected codec. A subclass can override a single-byte read to advance the packet by
two bytes, invalidating the fixed-width proof. The profile rejects such a graph
before committing Java or resource changes. An unrelated class with a method of
the same name is not a subclass. Visiting a declaration for this check does not
authorize it as a producer; the allowed declarations remain top-level.

### One inherited state cell with several signed widths

A public abstract owner in the opt-in `integral-tag-frames` profile may keep an
uninitialized protected `int` plus an optional private `int` snapshot. Each public
static direct implementation must inherit that same field and implement all four
bound callbacks. It may not shadow the field or introduce helper methods or extra
initialization. A missing, duplicate or unbound callback blocks the whole project.

Widths are proved separately for each implementation. A signed byte, short or int
read must agree with its write on both the tag and packet sides. In particular,
`writeByte`, `writeShort` and `writeInt` can all take an `int`; the argument
descriptor alone cannot distinguish them. The original explicit narrowing cast
on a narrow tag write, the key, and the live field are preserved. Unsigned reads,
VarInts and extra cursor operations do not qualify. The migration does not rewrite
factory thresholds, scalar helpers, snapshot comparisons, dirty tracking or bit
arithmetic, even when the author's existing arithmetic narrows a value.

This extends the typed Java source proof only. The separate resource transaction,
provider opt-in, classpath pins and native receiver checks are unchanged.

### Direction sets in byte-width frames

Use `integral-tag-frames,direction-bitsets` or
`opaque-tag-callbacks,integral-tag-frames,direction-bitsets` as the exact
`MODPORTER_FORGE1122_STABLE_PRODUCERS` value. Retain the documented stable-39
source, both stock MCP controls, Guava and both Netty pins. Additionally set
`MODPORTER_FORGE1165_DIRECTION_AT_CLIENT` and
`MODPORTER_FORGE1165_DIRECTION_AT_SERVER` to the two stock controls with the
[shared direction access](SHARED_DIRECTION.md) transformation. Do not enable a
second geometry writer. The unsuffixed producer profiles do not grant access.

A closed carrier keeps one private, initially empty enum set. Reads clear and
refill that same set through a six-bit iterator. Writes set one bit per original
ordinal. Only a signed byte on both native media, a live read-only view and bound
source mutation contracts qualify. A wider sibling iterator remains unchanged,
including its out-of-range failures. Replacing the shared table with a clone or
a wrapping lookup, or replacing the set on each read, changes what other code
can observe.

The existing shared access-transformer writer and Java/resource transaction
install the field directive together with typed source edits. Every direction
table and command interface needs a verified consumer. Unknown native subclasses,
orphan contracts, mismatched widths or resource conflicts hold the transaction.
The compile controls are not a named Forge distribution, nor do they establish
runtime installation of that directive, protocol registration or world-load
acceptance.

### Observed codec groups

The existing `integral-tag-frames` profile can also rebind the declared tag
parameters on an abstract dispatcher. Its direct listener must consume the exact
`Set<C>` where `C` owns all four proven native callbacks. A declaration without
verified concrete codecs cannot authorize a migration. Any direct supplier is a
single no-argument contract returning this dispatcher.

The only supported delivery is one enhanced loop over the original collection
of listeners. Each occurrence receives the same live set once, in order. A copy,
read-only wrapper, duplicate invocation, filter, interception of failures or
parallel traversal blocks the transaction. The compiler checks the source and
both target bindings. Checked packet failures and optional nested failure
constructors keep their original labels and causes. No listener body, concrete
dispatch implementation, transport registration or network scheduling is
generated. This is not a proof of an external implementation or a complete
protocol.

### Stateless observer forwarding

A direct listener implementation may relay the changed set to an independent
source base class. The only supported adapter has an implicit constructor,
no fields or sibling methods, and one exact overriding method. That method must
pass the original set, once and unconditionally, to the inherited public
`void` operation accepting exactly `Iterable<?>`. Resolution must agree on both
targets. The receiver's source is compared byte-for-byte and is still subject
to the unselected-consumer check.

This extends the closed input graph, not the number of source edits. Neither
the adapter nor its downstream algorithm is regenerated. Copies, wrappers,
alternate receivers, erased/raw parameters, narrower overloads, intercepted
exceptions and unknown callers remain outside the profile. This does not
authorize a concrete network dispatcher, runtime registration or UI migration.

### Independently owned byte images

The integral-frame profile also recognizes a standalone owner with one private
byte array. It requires three independent read/write pairs, not an inferred
conversion between formats:

* A compound borrows the array on write. Its reader clones the native value
  under the same literal key.
* A packet transfers the whole array using the native byte-array operations.
* DataInput/DataOutput use an unchanged pair of source-bound length operations.
  The writer passes the actual array length; the reader assigns the new array
  **before** reading it fully, including on a short read.

Only the compound import, the two compound parameter types and the setter
selector change. The projection checks the rest of the owner and the original
prefix helper against both target compilations. It does not assume a particular
length encoding, recompute bit order or change malformed-input policy. Aliased
reads, copied writes, slices, a new bound, external access to the owner, extra
state, overloads and source subclasses require a separate proof.

### Array records in saved data

The opt-in integral-frame scope can also bind the two direct
`WorldSavedData` overrides on an owner whose header is followed by an array
of fixed-shape nested records. It changes the native overrides to `read` and
`write`. Similarly named source methods on the nested class are **not**
overrides and keep their names.

* The tag reader obtains a compound list (kind 10) at the same literal key used
  on write. Each index yields a fresh record. Writing makes one distinct compound
  per record, appends it in order, installs the list and returns the input tag.
* The packet counts records with one VarInt. Its byte columns are raw transfers
  into existing arrays, not length-prefixed values. Tag reads and writes retain
  the underlying arrays without cloning them or restoring a default length.
* Allocation precedes decoding. Only fully read records enter the destination
  array. This preserves visible state and cursor progress on a short read.

The earlier compound/list boundary can defer only the exact file carrying both
native overrides and both tag imports after a read-only proof by the actual
registered transaction. The final writer checks the graph again. An unrelated
list, a different count or key, a changed dispatch, an external consumer, or an
unproved subclass still blocks the transaction. Only literal boolean overrides
on constant sentinel instances are admitted. No global mapping of arbitrary
list operations, storage managers, save locations or schemas is implied.

### Live string fields in paired tag and packet callbacks

Append `,string-frames` as the last component of the integral-frame profile,
after `,direction-bitsets` if present. Keep both stock MCP controls, the
stable-39 source, Guava and both Netty versions pinned as above. Set
`MODPORTER_FORGE1165_STRING_AT` to the **compiler overlay** described below.
None of the existing profiles grants this access.

The same private String field must be read and written directly by all four
source-declared callbacks. The string reader keeps the explicit
`Short.MAX_VALUE` limit and the packet writer keeps the original overload.
There is no replacement of text by a component, no trimming and no conversion
of null to an empty value. Native compound writes allocate a new string tag.
The target's regular string factory pools empty text and loses the original
reference; it also changes the null diagnostic. The generated receiver check
precedes allocation so that a null receiver still wins when both inputs are
null. Only direct, unevaluated identifiers are eligible for this rewrite.

The access declaration in `src/main/resources/META-INF/accesstransformer.cfg`
contains the following line, after the direction line when that profile is
also selected:

```text
public net.minecraft.nbt.StringNBT <init>(Ljava/lang/String;)V
```

Configure this exact resource as the ForgeGradle access transformer as well.
An existing different declaration is not merged. A missed source binding, an
unproved target constructor, a missing or mismatched control, or drift of
the installed declaration blocks the project transaction.

#### Reproducing the compiler overlay

This is a compiler input, **not** a game library or a distributable patch.
Generate it locally; do not put it in the migrated resources or jar.

1. Check that both stock MCP jars contain the same
   `net/minecraft/nbt/StringNBT.class`, SHA-256
   `310235f3303ffa5c8bfe14ba759925e18471c1230f1c6b8246322f17cb43221a`.
   With Forge Access Transformers 3.0.1, run
   `net.minecraftforge.accesstransformer.TransformerProcessor` against
   the complete stock client using a file containing just the constructor
   line above. The access transformer jar SHA-256 is
   `dcbbf5490aa2eb434870e7ebbd1eaa251a1e1c58e95f73cf01acb030d2a0be63`.
2. Verify that the only changed file is the class above and that it now
   hashes to `6e7f96e4e5e63f6a73734a6cca09fb5ca005dd5273fd8a0570d08f794bc78c62`.
   Copy those exact bytes into a single-entry stored ZIP with the same path,
   no manifest or directory records, timestamp 1980-01-01 00:00:00 and Unix
   regular-file mode 0644. For example, with Python's standard library:

   ```python
   from hashlib import sha256
   from zipfile import ZipFile, ZipInfo

   member = "net/minecraft/nbt/StringNBT.class"
   with ZipFile("accessed-client.jar") as jar:
       value = jar.read(member)
   assert sha256(value).hexdigest() == "6e7f96e4e5e63f6a73734a6cca09fb5ca005dd5273fd8a0570d08f794bc78c62"
   with ZipFile("string-at.jar", "x") as jar:
       entry = ZipInfo(member, (1980, 1, 1, 0, 0, 0))
       entry.create_system = 3
       entry.external_attr = 0o100644 << 16
       jar.writestr(entry, value)
   ```

3. The overlay SHA-256 must be
   `f8023079655a7ac5dbaa3a2b9e98982d85b834064435170d236a2dd22de79133`.
   Both complete target inputs are still required. Attribution checks the
   pinned overlay before each original stock jar or its selected direction
   projection. It is not used on the source side.

The guarantee covers live write/read identity, wire bytes and the bound
callbacks, not tag-copy identity or interning across a disk round trip.
The target may return the same immutable tag from `copy()` and pool empty
strings when reopening data. The Netty versions also differ in the text of
some bounds failures on truncated payloads. Code relying on those details,
external consumers, custom compound subclasses, runtime access installation
and world deployment need separate verification.

## Opaque source API callbacks

Choose `MODPORTER_FORGE1122_STABLE_PRODUCERS=callback-descriptors` alone,
using the standard source, stable-39 and both stock MCP controls above. Also
supply `MODPORTER_FORGE1122_API_ANNOTATIONS` pointing at the unmodified
`com.google.code.findbugs:jsr305:3.0.2` JAR, SHA-256
`766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7`.
This is a compiler input only. The selected project still owns its dependency
declarations. No access transformer or runtime shim is needed for these types.

The unit of migration is a closed source API, not a method name. Every selected
public interface must contain only distinct, non-overloaded abstract callbacks
and optionally its own stateless label enums. Use explicit imports. Old player, server player,
living base, dye, block state, facing and hand become `PlayerEntity`,
`ServerPlayerEntity`, `LivingEntity`, `DyeColor`, `BlockState`, `Direction`
and `Hand` respectively. Each interface needs a migrating slot, and each method
must use one unless it is a separate no-argument primitive boolean query.
Primitive slots, world, position, stack, the plain `Object` return, local
label order and an exact `List<ItemStack>` are retained. The caller still
owns its list: no copy, replacement, filtering or wrapper is generated.
Keep argument-free `@Nonnull` on reference parameters or stack results. The exact selection reserves
player declaration aliases for this transaction; actual coordinate reads still
go through their own checks. Both target projections must re-establish the
same ordered type roles, labels and annotations before installation.

This changes JVM descriptors. It does not provide binary compatibility. Caller
or implementer source in the graph, bodies, inheritance, unverified annotations,
other generic or array slots, native shadows and mixed generations are refused.
External users must be audited and rebuilt separately; this does not migrate a
registration site, an implementation or a saved representation. In particular,
block state is no longer an interface and dye label spelling is not stable
(`SILVER` versus `LIGHT_GRAY`). No code that interprets those values is moved.

### Optional client highlight carrier

A callback API may include an opaque selection predicate. In addition to the
descriptor profile's normal inputs, set both of the following compiler pins.
These are not replacements for the two stock SDK projections.

* `MODPORTER_FORGE1122_API_HIGHLIGHT_FORGE`:
  `net.minecraftforge:forge:1.16.5-36.2.34:universal`,
  SHA-256 `56d2b1501c74638f07162904e61b6bdd5312f27a3ad1f1f72d40b3818ce08ed7`.
* `MODPORTER_FORGE1122_API_HIGHLIGHT_BUS`:
  `net.minecraftforge:eventbus:4.0.0`,
  SHA-256 `8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e`.

Supply neither pin when the role is absent. The complete declaration must have
one direct abstract method returning primitive boolean, with unannotated
`World`, `BlockPos`, `DrawBlockHighlightEvent` parameters in order. Names are
not fixed. Only the event import and its type slot become `DrawHighlightEvent`.
This is the shared event base, not the block-only or entity-only subclass.
Both original and projected declarations have to resolve to native, cancelable
events on their respective buses.

The carrier is opaque. The rule never migrates listeners, dispatch, hit
selection, cancellation behavior, rendering or a client implementation.
Verifying the declaration against a stock server projection with the supplied
compiler dependencies does not certify runtime side safety. Do not install a
client-only listener on a dedicated server. Rebuild callers against the new
descriptor and audit the event subtype and side at each real dispatch site.

### Optional physical-client block-selection dispatch

`MODPORTER_FORGE1122_STABLE_PRODUCERS=client-selection-dispatch` is a
separate mode. It does not extend the opaque carrier mode. Use the ordinary
Analyze and Port commands on a closed callback graph containing one matching
event listener. Supply both highlight pins above and the same
`MODPORTER_FORGE1122_SOURCE_ABI`, `MODPORTER_FORGE1122_STABLE39_CLIENT`,
`MODPORTER_FORGE1122_API_ANNOTATIONS`, `MODPORTER_FORGE1165_STOCK_MCP_CLIENT`
and `MODPORTER_FORGE1165_STOCK_MCP_SERVER` inputs as for descriptors.

Stable-39 exposes `RayTraceResult$Type` with a stale `InnerClasses` short
name. From the repository root, point `MCP_CONFIG` at the original
`de.oceanlabs.mcp:mcp_config:1.12.2-20200226.224830@zip` archive (SHA-256
`e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42`).

```sh
python3 scripts/prepare_forge1122_hit_names.py \
  "$MODPORTER_FORGE1122_STABLE39_CLIENT" "$MCP_CONFIG" "$PWD/hit-names.jar"
export MODPORTER_FORGE1122_DISPATCH_NESTED_NAMES="$PWD/hit-names.jar"
export MODPORTER_FORGE1122_STABLE_PRODUCERS=client-selection-dispatch
```

The script verifies the mapping rows and both original classes. It creates
a new two-class compiler view, never overwrites an existing file and does
not edit the SDK. Only the nested simple name is projected; all instructions,
descriptors, flags and binary names stay intact. The required view SHA-256 is
`8eb4db4fb770399279234195fb91b2c6b3bbc6f21e8b8feb9127910671faa053`.
This is not an official distribution. Never add it to the runtime classpath,
package it in a mod, or ship it to other users.

The transaction covers the predicate, its passive listener and the admitted
companion declarations. The listener must have a single instance subscriber
using the default event policy. It reads the target once, tests for a block,
looks up that position in the view player's world, calls the matching
predicate on the block, then forwards the boolean to `setCanceled`.
Re-attribution checks the actual method owners, arguments, receiver identity
and order. Static handlers, additional effects, registration, dynamic class
discovery, incompatible imports and unverified escaped references are not
included.

The target checks both `instanceof BlockRayTraceResult` and
`getType() == RayTraceResult.Type.BLOCK`: a miss can be represented by
a block-hit object. It reads the event's own camera entity once; it will not
substitute the local singleton or invoke the callback for a non-player camera.
The contract is deliberately about an already delivered native player-view
block hit. It makes no assertion that the two renderers emit events on the
same frames or under identical water and material conditions.

All Java files remain in the output. The complete graph must validate on
the client SDK. Only the non-listener graph can be compiled against a
stock dedicated SDK without client classes. Recheck the finished mod's
physical-side isolation separately: never load or register the listener on
a dedicated server. Camera initialization, listener registration, a live
world block callback, render output and whole-mod acceptance require
independent runtime evidence.

## Closed signed-axis enums

Use the ordinary experimental Forge 1.12.2 to Forge 1.16.5 Analyze or Port
entry with `MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309-signed-axis`.
This opt-in uses exactly the geometry pass's pinned
`MODPORTER_FORGE1122_SOURCE_ABI` (2859),
`MODPORTER_FORGE1165_STOCK_MCP_CLIENT`,
`MODPORTER_FORGE1165_STOCK_MCP_SERVER` and
`MODPORTER_FORGE1122_STOCK_GUAVA` (21.0). No direction access inputs,
additional Java writers or user-supplied binaries are part of this mode.
It does not enable the other geometry shapes implicitly.

`forge1122-1165.stock-signed-axis` requires a complete set of six local
enum constants in bijection with the engine directions. Each binds a label,
a native constant and the three integer components of that constant.
The rule edits the native type and offset calls, not local names or enum
order. A decoder must invert every binding by native name. If present,
a negation table and a cross-product table must agree with all signed
vectors in the **local declaration order**, including null for collinear
pairs. The original arrays, aliasing, index expressions, method dispatch,
switch defaults, and failure paths stay in the source.

The source graph is attributed as a unit and the staged graph is checked
separately against both target sides. Replay also checks the mapped graph;
a mixture of unmapped and mapped owners is refused. Unverified consumers,
dynamic lookups in companions, and unproved table shapes do not authorize
partial edits. The 2860 stable-39 offset spellings are not a 2859 source
control. This is not a rule for an arbitrary vector class, the engine's
shared direction array, or its downstream frames, models or world behavior.

## Direction-pair cache with a signed basis

`MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309-signed-frame-at` takes the signed-axis
inputs and also requires both `MODPORTER_FORGE1165_DIRECTION_AT_CLIENT` and
`MODPORTER_FORGE1165_DIRECTION_AT_SERVER` from the shared-direction contract.
It is a separate opt-in mode, not an extension to the default graph.
Do not combine it with another Java writer or a custom access transformer.

A private two-key table caches the frame of each perpendicular ordered pair. Two
enhanced loops read the **shared** indexed array; a fresh `values()` array is not
equivalent. The pass checks the native field, the descriptor of the axis getter,
the exact loop variables and keys, and each direction read from the constructor.
Two direct lookups must bind the very same signed enum proved in this compilation.
The six final fields must retain the inputs, their native opposites, and the two
ordered cross products. An opaque additional consumer, a detached basis, swapped
keys, an evaluated qualifier or a stale table reference blocks the transaction.

The Java rewrite changes the direction type and its offset getters in the basis
and changes loop iterables from `EnumFacing.VALUES` to `Direction.BY_INDEX` in
the cache. The shared access declaration is
`public net.minecraft.util.Direction field_82609_l`. An already-mapped graph
must already have that exact declaration. Source and resource checks are coupled;
neither can commit alone. Authenticated transformed JARs are **compiler inputs**,
not replacements for a user's SDK, and a JAR without the access rule cannot be
used to compile the mapped table.

Read back the geometry independently. Check every pair of six directions plus null,
including repeated lookup identity. Use a second process that changes `BY_INDEX[0]`
to `BY_INDEX[1]` (the equivalent `VALUES` entries on the source side) before
cache initialization, then restores it. This distinguishes a live
iteration (16 cached keys) from an implicit fresh array (24). The probe must restore
the shared array on every exit from the mutation scope. These are scoped Java
and SDK checks, not a loaded Forge world, a client test, or whole-project acceptance.

## Signed rotation groups

Two opt-in profiles extend the signed-axis contract. Neither is a fallback:

* `MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309-signed-rotation` requires a
  signed basis and a serialized rotation enum, without the shared cache. Do not
  configure the transformed JARs. No resource is needed or added.
* `mcp-20210309-signed-rotation-at` also requires the coupled frame cache and both
  authenticated compiler inputs from the preceding section. Only the cache uses
  the shared field, not the rotation enum's two fresh `values()` arrays.

Use the same old and target stock compiler inputs and Guava pin as for signed
axes. In addition, point the following variables at regular files:

| Variable | Required API | SHA-256 |
|---|---|---|
| `MODPORTER_FORGE1122_STOCK_TROVE` | Trove 3.0.3 | `3c8616203d61a12a7e3487e8b34f3c198c2b5ba9e90da0c7ea32d99cd4958012` |
| `MODPORTER_FORGE1122_STOCK_VECMATH` | Vecmath 1.5.2 | `09adf7955baa6bddf57a4bdbf9a91cf690261314969b59a18085ece1e05eccf9` |

These are external dependencies. Keep both on the actual compiler and runtime
classpaths. This source pass does not install them, add build dependencies, or
assert that either library is in a standard 1.16.5 game.

Each enum member must reference two distinct, perpendicular axes from the same
proved six-direction declaration. All 24 ordered pairs must occur exactly once.
The constructor derives the third axis by the checked cross product. East, up
and south map to those three directions, respectively. The two private arrays
use the original native ordinals. A direct write and its opposite must install
the forward and inverse entries together. All six cardinal accessors must read
the forward permutation. The pass neither derives new rotation algebra nor
replaces the authored lookup tables, coordinate transforms or matrix logic.

The old serializer has one abstract getter, `getName()`. The mapped interface
requires `getString()`. Keep the original public getter and its cached value;
the new override forwards to it. The pass refuses conflicting methods, opaque
uses of the direction tables, and unverified consumers. Check the old graph
and both sides of the new graph as one transaction. A mapped rerun must still
prove the bridge, coordinate bindings and any required access declaration.

For independent acceptance, invoke both getter paths and compare the signed
basis, inverse lookups, cardinal vectors, opposite rotations, integer overflow,
IEEE-754 coordinates and both matrix copies. Check the centered and block-corner
transforms separately. An SDK consumer test does not establish Forge loading,
rendering, network or world behavior of a complete mod.

### Bidirectional face projections

Use `MODPORTER_FORGE1122_STOCK_GEOMETRY=mcp-20210309-planar-at` only for the
closed projection contract. Supply the same old, stock client, stock server,
Guava and two direction-access class paths as the shared direction profile.
Do not enable the primitive-map or vector-matrix libraries from the rotation
profile. The default pipeline does not infer this contract from names.

The producer owns two typed face maps, a local matrix class, a builder and
a coordinate triple. Both conversion methods must accept one native face
and three doubles. Each needs a complete six-case switch with a throwing
default. Keep the author's matrix arithmetic, map sharing, case order and
evaluation order. Only direct, unaliased use of the stock direction table
during builder initialization is supported. Releasing this code requires the
direction access transformer; do not replace the shared array with an enum copy.

The original vector constructor canonicalizes negative zero. The target
constructor does not. For that single construction, preserve the old behavior
by turning each already evaluated component into `v == 0.0D ? 0.0D : v`.
Only three separately proved local double values qualify; no call, array
index or field is evaluated twice. NaNs and nonzero values are not clamped.

This proves a source transformation, not a graphics run. The rule does not
migrate renderer registration, texture data, client state, or the calling mod.
