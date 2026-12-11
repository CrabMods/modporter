# Forge 1.8.9 → 1.12.2: access-transformer field preflight

This is an explicit normal `analyze` selector, not a configuration
converter. Use a UTF-8 route input manifest with six lines:
1. `forge1122-typed-at-slot-preview-v1`
2. Canonical path to the pinned Forge 2318 MCP stable_22 named SDK.
3. Canonical path to the pinned Forge 2859 stock-layout client named SDK.
4. Canonical path to the ForgeGradle 2318 MCP-to-SRG field map.
5. Canonical path to the verified paired Forge 2859 MCP-to-SRG map.
6. Canonical project-relative `.cfg` file to review.

The check verifies that the two independent SDK and map inputs agree with
the recorded identities. It attributes the existing owner and declared
member from the compiler's symbol table, with no processors or project
source on the compiler classpath. Only `public Owner field_N_name` on
a matching private non-static mutable int field is accepted. Missing
members, moved owners, changed flags, methods, wildcard or finality
changes and repeated entries are held. An accepted observation says
nothing about other entries or the surrounding gameplay code.

An exact independent Forge 2859 pre-world test loads the single AT entry
from a JAR with an `FMLAT` manifest and paired `META-INF` file. The
same resource without the attribute leaves the real field private.
Both tests intentionally stop after the native preInit observation.
The check itself does not add manifests, change resources or write
classes, and its Port entry point refuses to write. No default rule is
changed.
