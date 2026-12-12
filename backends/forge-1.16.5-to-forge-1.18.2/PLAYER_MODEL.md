# Player event payloads and typed integer state, Forge 1.16.5 to 1.18.2

Select `forge-native-java-player-model-v1` in a UTF-8 marker for the ordinary
experimental Analyze and Port commands. Use `--route-rule-inputs` and the
same ordered [15 JARs](CONFIG_SLOT_INDEX.md) as the stock configuration index,
followed by two more absolute paths: EventBus 4.0.0, then EventBus 5.0.3.
The profile checks the file digests and uses the appropriate bus in each
source and target javac task. Set `modporter.playerState.marker` to the same
file for the focused tests. Other profiles and default routing are unchanged.

This is a closed Java source rebuild, either on its own or together with
the [equipment readers](CONFIG_SLOT_LOADOUT.md). It accepts only named
declarations in the actual graph. It never edits external binaries,
registers listeners, or invents a content ID.

* Direct Forge events retain the event superclass, original cancelability,
  optional deprecation and complete direct payload contract. A player
  reference is final. Every field has a constructor assignment and a getter;
  each mutable field has a direct setter. Keep ordinary public calls and
  listener-visible identity. Do not replace a Forge event with a plain DTO.
* Contracts may refer to the stock player, slot enum, primitive state,
  or extend the existing Forge energy interface. A concrete state method
  must override a unique in-graph contract. Preserve virtual calls, including
  any setter dispatch during construction, the point at which integer
  arithmetic wraps and the exact `clamp(int,int,int)` operation. Retain
  argument order and native behavior even for inverted bounds.
* A class derived from Forge's concrete `EnergyStorage` does **not** have
  the same contract: the target adds a serialization interface and NBT
  methods. Reject the graph rather than silently acquiring a storage format.
  Also reject event hooks, foreign owners, subscribers, alternate math,
  unclassified code, mixed generations and resource peers. Verify the
  entire graph before and after writing, including on an already migrated
  tree.

A source-graph pass is not evidence for external ABI compatibility, actual
capability attachment, capability persistence, packets, UI, or full-mod
behavior. Event dispatch has to be checked in a transformed Forge runtime:
the untransformed event base alone is not a cancelability oracle.
