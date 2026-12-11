# Atomic typed Items and Entity world fields

The explicit forge1122-typed-items-entity-world-field-union-v1 profile attributes
two native owners together through the pinned named SDKs used by their individual
profiles. The original static Item object lookup and the mutable Entity World field
keep their exact declaring owners and types. The edit changes only the selected
field spelling; receiver and argument evaluation, writes and short-circuit logic
are not reordered or replaced.

The profile writes at most one closed Java unit. It is not a Gradle, gameplay,
registry, event, reflection, or loading-lifecycle migration, and it does not
run another runtime or legacy name fallback. Default and existing profile
selection are unchanged.
