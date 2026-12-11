# Opt-in exact integer clamp

Select `forge1122-typed-native-math-int-clamp-v1` for Forge 1.8.9→1.12.2.
Its three-line `--route-rule-inputs` manifest contains the selector and the pinned
old Forge 2318 and staged Forge 2859 named SDK paths. The default and existing
float/sqrt profiles are unchanged.

Both compilers verify native `MathHelper.clamp_int(int,int,int):int` →
`MathHelper.clamp(int,int,int):int` with exactly int argument expressions. Qualified
and ordinarily imported stock names are supported. No cast is inserted, no bound
is swapped, and no expression is reordered. Old valid byte/short/char conversions,
unclosed MathHelper uses, and projects with multiple edited files are held.
A native Java 8 differential checks signed bounds, inverted bounds, integer extrema
and three argument side effects. This does not migrate inventory/GUI behavior.
