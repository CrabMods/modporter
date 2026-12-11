# Forge 1.8.9 to 1.12.2: typed vanilla Items fields

The optional `forge1122-typed-item-fields-v1` input selects the compiler-bound Items pass in the experimental Forge-to-Forge route. It does not change unselected routes. In the selected profile this pass replaces, rather than runs alongside, the historical lexical Items pass.

Use a UTF-8 route inputs file with exactly three lines: the profile ID, the absolute path to the old named SDK, and the absolute path to the target named SDK. Supply it with `--route-rule-inputs`. The two local named compiler archives and their exact digests are the same as in [the typed Blocks setup](forge189-to-1122-typed-blocks.md). These are compile-only inputs, not runtime artifacts, and are not distributed as part of this rule.

The catalogue has 185 pairs. It matches the stock field's SRG ID, declared public static final type, and exact initializer registry key in both SDKs. The mapping inputs are MCP stable 22 `mcp-srg.srg` (SHA-256 `a8486671a5e85153773eaac313f8babd1913b41524b45e92d42e6cf019e658eb`) and snapshot 20171003 `snapshot-20171003-to-srg.tsrg` (SHA-256 `ce0236398c345807f5edecca4e5364ec7dff796df06fc7b2a46710f8b6e3f650`). The runtime API proof is limited to stock-initialized registry references: no promise is made about replaced registries, stack counts, metadata, serialization or gameplay. The Enchanted Book changes its native declared type; Potion carries cross-version metadata changes. Both are intentionally held.

The pass accepts a single physical eligible Java source. Compiler attribution must bind the old expression and staged result to their exact pinned binary owners and descriptors. Static imports, shadows, unknown fields and incomplete builds are not inferred; supported already-target source is a no-op. It does not emit classes or supply a shared runtime. The tests use the two environment variables documented for typed Blocks; report test assumption skips separately from pinned validation.

