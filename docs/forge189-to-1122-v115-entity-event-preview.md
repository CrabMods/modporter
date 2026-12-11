# Forge 1.8.9 to 1.12.2: nonvirtual entity event observation

Use ordinary Analyze with `--route-rule-inputs` and the pinned compiler
input file documented in the [armor cohort](forge189-to-1122-incremental-armor-index.md),
replacing line one with `forge1122-typed-v115-entity-event-preview-v1`.
This profile is read-only: ordinary Port refuses before changing sources,
dependency metadata, or a runtime. It does not implicitly select the older
standalone entity-event writer.

The compiler reports exact old attributed reads of the stock public final
`EntityEvent.entity` and `LivingEvent.entityLiving` declarations. Each
is an unresolved observation, not an accepted rewrite. Authored fields,
`EntityJoinWorldEvent.world`, and GUI event slots are not selected. No
replacement with a virtual getter is offered.

An optional normal `--port-catalog` explicitly selects the exact immutable
`com.modporter:forge1122-legacy-runtime:1.15.0` dependency. Analyze validates
artifact and receipt hashes via the existing catalog and checks the native
entity slot class; artifact identity alone does not prove installation.

## Requirements for a future writable Gradle route

1. Use the ordinary compiler/launcher on a verified Gradle installation.
   Record the actual resolved target Forge SDK, runtime compile dependency,
   source unit inventory, and runtime load plan from that build. Do not
   source a Gradle script during migration or pass an unregistered local jar
   through a temporary compiler overlay.
2. Require one physical runtime of the exact catalog digest on the target
   loader path. Treat the standalone jar as a declared dependency, not as
   an extra copy embedded into each migrated mod. The target FML metadata
   must declare `required-after:modporter_legacy_runtime_1122@[1.15.0]`.
3. Stage the native `@Mod.EventHandler` pre-initialization ABI assertion
   alongside the exact field rewrites. Match the existing authored callback
   and preserve its body and order. Refuse ambiguous hosts, dynamic
   dependencies, duplicate runtimes, or any mismatch of the runtime ABI
   token and pinned owner or descriptor.
4. Verify the staged target on the actual Gradle compilation inputs,
   preserve independently blocked diagnostics, and do not publish partial
   dependency/source edits as a buildable candidate. Normalize relative
   paths and hash bytes so equivalent Linux/Windows installs can use the same
   admission checks; no shell or platform-specific loader path is assumed.

No part of that writable or installation route is implemented by this
observation profile.
