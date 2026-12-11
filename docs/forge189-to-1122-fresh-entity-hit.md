# Fresh native entity-hit reference (Forge 1.8.9 → 1.12.2)

The optional `forge1122-typed-fresh-entity-hit-v1` route-rule inputs use
the pinned old Forge 2318/stable 22 and target Forge 2859 named compiler
authorities. Default behavior is unchanged and no runtime library is used.

The rule matches the stock one-argument `MovingObjectPosition(Entity)`
constructor only when the freshly allocated value is immediately used for
a read of its stock `entityHit` field. Target javac must bind the same role
on `RayTraceResult(Entity)`. The caller still evaluates the same entity
expression once. The stock constructor reads X, Y, Z in order and stores
that same entity. No hit object escapes through this profile.

This is not a raytracing, packet, hit-vector, entity lifetime or API
signature migration. Constructor references, other overloads or members,
field writes (including parenthesized writes), target owner shadows, and
escaping native hit objects remain outside this scope. The short Linux
comparison compiled original and untouched emitted callers on JDK 8 and
verified the null failure path and one evaluation without running a game.
