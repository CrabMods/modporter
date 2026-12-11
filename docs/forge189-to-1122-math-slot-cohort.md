# Forge 1.8.9 to 1.12.2: primitive math and slot coordinates

Use the same opt-in pinned compiler input file as the
[primitive math profile](forge189-to-1122-partial-primitive-math.md)
but select `forge1122-typed-primitive-math-slot-cohort-v1` on line one.
The older selector and default pipeline are unchanged.

The additional scope imports the existing two stock `Slot` field definitions.
It changes only the exact selected names at qualified stock public mutable
integer reads or simple writes. The original receiver and other expressions are
unaltered and the staged compilation must bind each new spelling to the same
declaring native owner, receiver type and read/write role. Bare inherited access,
compound writes, subclass-typed receivers and unknown declarations do not
authorize substitutions. Other inventory methods and slot sentinel semantics
remain out of scope.

Each edited file is replaced atomically after its guard, not as a multi-file
transaction. Existing unrelated safety diagnostics still run. This does not
certify the target build, inventory lifecycle, rendering or network behavior.
