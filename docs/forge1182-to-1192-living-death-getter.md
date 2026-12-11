# Explicit Forge 1.18.2 → 1.19.2 LivingDeath getter profile

This opt-in is off by default. It moves a directly bound call to
`LivingDeathEvent.getEntityLiving()` to the target covariant `getEntity(): LivingEntity`.
The event class, method descriptor, bus registration, annotation, priority, cancellation,
source payload and all other source bytes remain unchanged.

Select it for stock Forge-published callbacks on a native Forge-bus static subscriber.
The entire original graph and the composed target graph must attribute. The profile refuses
a manual caller, a reassigned/escaped event, a source-defined subtype, an unproved alias or a
pre-existing erased getter that could change Java overload selection. It does not certify
external custom event producers or subclasses, reflection or instrumentation. Selecting it
owns only this LivingDeath fallback; the old default policy (including the known
source-homonym weakness when this scope is not selected) and LivingDamage remain unchanged.

Use the same independent, ordered original and target TSV manifests described in the
[private EntityJoin reference](forge1182-to-1192-private-entity-join.md). Pass one quoted JVM
argument `-Dmodporter.forge1182.livingDeathGetterEvidence=<old SHA256><TAB><old TSV absolute path><TAB><target SHA256><TAB><target TSV absolute path>`,
with literal tabs, and use the usual experimental Forge route and structured rule report.
The published compile profile is pinned to the tested 40.1.0 and 43.5.0 binary owners,
not a whole named SDK. Compiler and proof evidence must cover the original source graph
and all actual dependencies; unsupported versions or missing real symbols are not substituted.

Linux dedicated stock probes separately exercised actual death publication with an identical
living entity and damage-source object, cancellation before native death, and priority/
receiveCanceled delivery on both verified versions. This is not a whole mod, GUI, save/reopen,
or authored Forge 40.3.10 runtime acceptance.
