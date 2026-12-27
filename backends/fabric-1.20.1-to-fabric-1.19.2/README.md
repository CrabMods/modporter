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
remapping options are outside this rule.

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
