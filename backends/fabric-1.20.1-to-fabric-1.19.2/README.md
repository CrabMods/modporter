# Fabric 1.20.1 to 1.19.2

## Intermediary method selectors

An injector can name a method by its Fabric Intermediary ID even when the
project builds against Yarn. The target annotation processor needs a selector
in the target development namespace. For example, an ID shared by two Yarn
maps can name `update()V` in the source and `step()V` in the target.

`fabric.b1201.mixin-intermediary-inject` handles a bare `method_<digits>`
string in the `method` member of a Sponge `@Inject`. It requires a single
class literal in `@Mixin(Owner.class)`, an instance handler returning
`void` with only `CallbackInfo`, and a direct Minecraft owner. Explicit
remapping options are outside this rule. The only reviewed injection
point is a single Sponge `@At("HEAD")` on a method with code in both
SDKs. A slice, shift, ordinal, extra point or unproven count blocks the
rewrite. Explicit `require`, `expect` and `allow` must each be the literal
`1`. Without an explicit requirement the declared configs must permit
one injection.

Both Tiny v2 maps must identify the same Intermediary owner and method,
the same named owner and the exact descriptor `()V`. The corresponding
named declarations must be concrete instance methods in the two primary
Minecraft SDKs. A raw ID that also names a declared method is ambiguous.
The rule writes the target Yarn name with its descriptor. It leaves other
strings and injection point targets alone. The target validation pass still
checks the resulting selector before any staged files are written.

The join is directional. A named target selector alone cannot establish that
the source used an Intermediary ID. No reverse route is implied.

## Explicit Mixin reference maps

Loom can produce a valid reference map under a different name from the
resource requested by a Mixin configuration. The Java build then succeeds
but the loader cannot resolve the named selector at startup.

`fabric.b1201.loom-refmap` binds the annotation processor output to the
literal resource declared by one main Mixin configuration in a Groovy
Loom build. It preserves the configuration itself. The rule rejects
computed paths, multiple configurations, split source sets, an existing
resource at that path and conflicting manual configuration. With no
explicit reference map, Loom retains ownership of the generated name.

## Sound events and identifier paths

In 1.20.1, a field on `SoundEvents` can hold a registry reference. The
corresponding 1.19.2 field can already hold the sound itself. Calling
`.value()` on that field then fails at compile time.

`fabric.b1201.sound-entry-value` removes a zero-argument `.value()` only
for a resolved static access on `net.minecraft.sound.SoundEvents`. Both
Yarn maps must uniquely agree on the owner, field ID and field name. The
primary game jars must declare public static final fields with the exact
types `RegistryEntry.Reference<SoundEvent>` and `SoundEvent`, respectively.
A conflicting mapping or missing generic signature blocks the conversion.
Unrelated methods called `value` are left alone.

`fabric.b1201.identifier-prefix` reconstructs the namespace and prepends
a string literal to the existing path. It checks the source method and
the target getters and two-string constructor in the paired SDKs. Reading
the receiver twice is safe only for the supported local variable or method
parameter. Fields, computed receivers and nonliteral prefixes are refused.
Neither rule infers how a 1.19.2 expression was originally written.

## Publication and reports

Build and Java passes stage edits in memory. On apply, the validation pass
reports their original rule IDs and counts only after committing the whole
project. Accepted matches still describe individual checks. A veto discards
every staged edit. Dry runs report proposed edits without publishing them.
Both reports use project-relative locations and omit private diagnostics.

Publication prepares verified sibling files and original copies before
installation. A failed install rolls back the journal in reverse order,
including new files and directories. If recovery fails, consult the private
process log for the retained backup. A cleanup failure after commit produces
a warning. This protects against I/O failures during the run, without
claiming crash recovery or synchronization with concurrent project writers.

## Target Yarn evidence

The SDK lock must bind exactly one target Yarn archive named
`yarn-1.19.2+build.<number>-v2.jar`. Its Tiny v2 map must contain class mappings
from intermediary to named. The same build supplies Gradle properties and
literal coordinates. Missing, ambiguous or malformed evidence blocks conversion.

## Source roots and pending publication checks

Additional Java and resource roots must be literal top-level additions to
`sourceSets.main.java.srcDirs` or `sourceSets.main.resources.srcDirs` using
`+=`. Unproven directory declarations block conversion before publication.

Shared journal adoption is **pending** until `shared-journal-v1` passes Linux
JVM tests. Open issues cover parent directory identity (J-01), publication
and recovery collisions (J-02), Windows file identity (J-03), rollback
diagnostic isolation (J-04) and final input freshness (J-05). Use an isolated
project copy with no concurrent writers. Route checks do not certify those
guarantees or Windows compatibility.
