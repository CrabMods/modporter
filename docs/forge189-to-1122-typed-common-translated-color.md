# Forge 1.8.9 → 1.12.2: common translated text and formatting

Use `--route-rule-inputs FILE` with selector
`forge1122-typed-common-translated-color-union-v1` and the same exact old Forge 2318
and target Forge 2859 named compiler SDK inputs documented by the
[expanded common translation profile](forge189-to-1122-typed-common-expanded-translation.md).
It does not select any shared runtime or change the default pipeline.

Both native families must bind in the same Java unit. The existing closed
formatting-string and common-translation inspectors independently verify both
native owners and preserve every operation; the merged ranges are attributed
on the target as one staged unit before replacing the guarded source file.
There is no coercion, reordering, renaming of localization keys or new overload.
Enum identity crossing an expression boundary, unknown formatted values,
and partial or multi-file writes are not supported. This does not migrate GUI
rendering, translation assets, runtime locale, or chat delivery.
