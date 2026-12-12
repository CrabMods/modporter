# Forge 1.18.2 to 1.19.2: guarded data-generator scheduling

The normal experimental route's `forge-data-provider-enabled` pass handles
an additional closed native shape. A direct DataGenerator parameter or an
unreassigned top-level DataGenerator local initialized from the supplied
GatherDataEvent can be used only after the original source itself proves
that exact object's runtime class. Supported forms are:

```java
if (g.getClass() != DataGenerator.class) return;
if (event.includeServer()) g.addProvider(server);
if (event.includeClient()) g.addProvider(client);
```

or a statement in the true arm of an existing
`if (g.getClass() == DataGenerator.class)`. Nested side guards and
consecutive scheduling calls are preserved. The rule inserts only the
literal `true, ` at the original argument position; it does not lift a
condition, build a provider on another side, or invent a guard. A repeated
`event.getGenerator()` cannot prove identity, and neither an unrelated
guard nor a field read before a same-named local is declared can do so.
An assignment to the parameter, a generator or event binding that is not
stable, an ambiguous or authored owner in main/generated Java, or a
higher-order capture makes a schedule ineligible. The separate typed
provider lifecycle review is still diagnostic only.

On 40.3.0 addProvider(DataProvider) appends once to the scheduled list.
On 43.5.0 addProvider(true, DataProvider) appends once to the runnable
list and once to the provider view's backing list. The registration call
does not ask for provider names on either side. During run(), the newer
HashCache consumes the full provider list earlier. No equivalence for
data-provider names, complete execution, cache invalidation, merged
generators or mod-level output is inferred here.

The old and new two-file input and output each compiled with JDK 17
-Werror against their genuine APIs. Four ordered sites were held before
this extension and are now reported individually as registered accepted
matches. Guard, side, comment and CRLF boundaries were byte-checked.
Five negative CLI inputs (open, wrong branch, mutable binding, unrelated
nested test and generated Unicode-spelled owner) produced no edits.

The route tests also retain the newer contracts for public OreFeature
descriptors (held, not silently broken), a pre-evaluation armor fallback,
and a null-aware direct-Java registry notification. Those are separate
existing safety decisions, not additional successful migrations.


## Observable provider names

An exact generator is not sufficient if the project owns a provider
whose name getter has observable behavior. During the main/generated
Java owner inventory the route now tracks explicit provider ancestry,
including inherited and anonymous definitions. A zero-argument instance
getName other than an unsynchronized direct string-literal return can
make a file ineligible. When such a risk is visible on an old provider
call, both the GatherDataEvent import and the scheduling group stay
unchanged. An alias or factory cannot hide a potentially affected
authored provider. An independent fresh provider with a known unaffected
source type need not be blocked by a different unused class.

This is a refusal guard, not a source-level proof of arbitrary third-party
provider behavior. It does not synthesize a wrapper, change the name,
insert a reflective lookup or remove callbacks. Matching a fresh
generation on one route says nothing about cache reuse, external
providers, name collisions or long-term world behavior.

A native 40.3.0 / 43.5.0 GAME-layer data-generation comparison through
a static MOD-bus subscriber exercised two language providers and a shaped
recipe provider. All, server-only and client-only runs retained 7/3/5
ordered observations and 4/2/2 parsed JSON documents, respectively.
Only one of the four all-mode files matched byte-for-byte; the other three
changed Unicode escaping or object-key order. In a separate negative,
a getter incremented a counter and returned a stable per-language name.
Before generating each translation the old version had read it twice and
the target three times. Two generated values changed even though both
games exited normally. The route now holds this group and its event import.
The client-only data-generation option is not a graphical-client test.
