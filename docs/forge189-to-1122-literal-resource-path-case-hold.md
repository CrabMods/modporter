# Literal resource path spelling (Forge 1.8.9 → 1.12.2)

The stock ResourceLocation constructors have the same public Java signatures in
both versions. Forge 2318 retains the spelling of the path; Forge 2859 lowercases
it with Locale.ROOT. Two distinct names can therefore become equal keys. This
check flags an explicit legacy native construction with an ASCII path literal
containing an uppercase character, for either the combined or two-string
constructor. It requires an explicit native import or a fully qualified type
and does not report known source shadows or unrelated types.

Ordinary Analyze and Port diagnose the site without rewriting Java or touching
resource files. An asset rename is not generally safe: another resource or a
runtime consumer can still expect the old path, and multiple names can collide.
This is not proof that any deployed resource pack has or lacks a particular entry.
The namespace-only locale transition, Unicode paths, inferred strings, subclass
construction and runtime lookups do not receive this specific diagnostic.
