# Configured armor materials on both physical sides

Select `forge-native-java-configured-armor-materials-v1` on the existing
experimental Forge 1.16.5 → 1.18.2 route. Use JDK 17, ordinary Analyze or
Port, and the [23-line input marker](DEFERRED_SOUND_EVENTS.md#inputs) via
`--route-rule-inputs`, with this profile on the first line. Verify the
original owner binary before use. The digest checks its identity, not the
trustworthiness of its publisher. This profile is opt-in.

## Scope

Supply three complete Java units under `src/main/java`:

* A stock Forge configuration. Its builder and nested constructors are
  checked with the existing configuration declaration proof. The public
  configuration root owns the final sections for each material. A section
  supplies the durability and enchantability inputs, a four-element integer
  protection default, toughness, and knockback resistance.
* A concrete implementation of the eight legacy material operations. Use
  the two-argument constructor delegating with the empty ingredient and
  the explicit-ingredient constructor. The latter forms a name from the
  original mod's constant namespace, a colon and the string argument,
  then stores the configuration and ingredient. The stored fields are
  private and final. Only direct stock slot indices, the four-entry
  durability array, native getters, the generic equip sound and the
  original double-to-float conversion are accepted.
* A holder with a nested public static class of distinct named instances.
  Each field must directly construct the declared material using a literal
  key and a distinct final section from the checked configuration.

The rule does not synthesize a client module or a runtime shim. It keeps
the existing method bodies, live configuration reads, repair ingredient
identity and catalog order. The configuration follows the existing stock
comment conversion. An unrelated string list is not required for armor.

## The physical-side difference

Legacy client code uses `@OnlyIn(Dist.CLIENT)` on `getName()`. The pinned
legacy server interface does not declare that method. On the target,
`ArmorMaterial` requires it on **both** sides. Leaving the annotation in
place can compile and then fail with `AbstractMethodError` after the
distribution cleaner strips the implementation.

First the complete source must compile and bind on the legacy client.
Only for a separately checked in-memory server binding, mask exactly the
verified source-retained `@Override` token on this one method. Verify its
absence from the legacy server interface and recheck the same concrete
method, fields, configuration and catalog there. No other diagnostics
are ignored. The output retains `@Override` and the method. The client
marker is removed only for the proved final string read. Client calls,
additional effects or another return expression reject the project.

Javac then checks the emitted three-unit graph against the target. The
catalog is read again before publication, even when it needs no edits.
The ordinary checked writer rolls back its own changes if an input
changes during publication.

## Limits

Rebuild and validate external consumers separately. The contract covers
stock non-null slots and valid configurations with four integer defense
entries. It does not validate custom client models, texture assets,
armor item registration, equipment attribute refresh, world persistence,
mod loading as a complete project, or behavior for invalid config files.
