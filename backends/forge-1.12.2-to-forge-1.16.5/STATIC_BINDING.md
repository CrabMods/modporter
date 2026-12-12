# Static binding in the Forge 1.12.2 → 1.16.5 backend

* JavaParser gets platform declarations from the running JDK module image.
  The public lookup is restricted to `java.` and `javax.`. Nested types
  retain source notation. The private class-file pool has no application
  classpath fallback. Game declarations still come from authenticated SDKs
  and the selected source graph. This is symbol resolution, not proof that
  a host JDK method exists on Java 8: the target compiler gate still applies.
* The EventBus annotation pass reads the pinned old and new subscription
  classes as data. It checks member descriptors, retention, target, defaults,
  enum constants and their order. It never loads an EventBus type or runs an
  enum initializer. This does not port event payloads or registration.
* The internal config session accepts typed integer, boolean and string-array
  adapters. They directly read and write one approved public static non-final
  field. Before invoking either, the verifier checks the compiled methods for
  exact field, owner and descriptor equality. A getter with effects, a setter
  redirecting to a different slot, a computed conversion or a second storage
  owner is not an equivalent adapter. The caller supplies the already-trusted
  owner, class loader, local definition and the authorized key. This helper
  does not discover arbitrary owners, authenticate a hostile class loader or
  authorize generated GUI integration.
* The source analyzer can still compare a legacy author's resolved symbol
  with a name such as `java.lang.reflect.Field`. A symbol name in that
  comparison is not an instruction to load it or access a field.

`Forge1122ClassfileBoundaryTest` inspects the compiled backend's member
references, including nested and generated Kotlin classes. Keep this separate
from tests that execute or load the games themselves.

## Subscription source transaction

With the approved source ABI and `MODPORTER_FORGE1165_EVENTBUS_ABI` selected,
subscription import changes are one decision across the Java source root.
A wildcard, static priority import, type escape, inconsistent binding or stale
input must not relocate the other subscribers. If project resources are also
selected, the same undo scope covers the subscription edits and those resource
roles. Earlier source diagnostics stop that transaction. This is not a global
undo mechanism for other Java transformations, arbitrary concurrent mutations
or a process crash. A successful import decision is not proof of a working
event payload, listener registration or gameplay.

## Reachability of automatic listeners

Changing only the package of `SubscribeEvent` can compile while delivering no
events. In particular, a listener for a mod-bus event does not belong on the
target's default Forge bus. Legacy registry listeners stay with the dedicated
registration roles, including in dry runs. An annotation-only fallback must not
consume them when those roles cannot prove a complete migration.

For an explicit, single physical side on a directly annotated automatic owner,
the event metadata transaction also needs
`MODPORTER_FORGE1122_AUTOMATIC_SUBSCRIBER_TARGET_ABI` (the same exact named
36.2.42 input as the dedicated registry proof) and
`MODPORTER_FORGE1122_AUTOMATIC_SUBSCRIBER_DIST_API` (the 1.16.5 joined MCP
configuration's mergetool 1.0.9 distribution API). Both pins are checked again
before source installation. Unrelated universal JARs or self-selected hashes
cannot authorize a rewrite.

The old listeners must resolve to native events. For each target event the
class-file reader walks the superclass chain, checks for the mod-bus marker
and requires a single bus for the entire subscriber. The migration preserves
the mod-id expression and physical distribution, including the distinction
between a dedicated server and the logical server in an integrated client.
It does not reinterpret a sided API call or strip a class. Mixed buses,
additional side-stripping annotations, escaping side references, unresolved
target identities and unsupported owners are held. Only metadata is covered:
handler bodies, referenced APIs, mod-id declarations and actual event delivery
remain separate gates.
