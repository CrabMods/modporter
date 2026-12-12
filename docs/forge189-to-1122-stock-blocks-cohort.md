# Stock block field cohort: Forge 1.8.9 to 1.12.2

The opt-in `forge1122-typed-stock-blocks-items-world-v2` profile covers 191 exact
`net.minecraft.init.Blocks` field selections, plus the existing
[Items and Entity.worldObj contracts](forge189-to-1122-typed-items-entity-world-union.md).
No mod identifier, package, filename or caller name selects a rule. The earlier
profiles and the default route are unchanged.

## What is proved

The two pinned compilers agree on the static field owner, public/static/final
modifiers, exact JVM descriptor, SRG identity and registry key for 191 of 198
old block fields. The registry key comes from the literal passed to
`getRegisteredBlock` in each native class initializer. For example,
`oak_fence` and `OAK_FENCE` use the key `fence`, not `oak_fence`.

The other seven old fields are doors. Their declared type changes from
`Block` to `BlockDoor`. A call to overloaded `pick(Block)` / `pick(BlockDoor)`
can silently select a different overload despite compiling successfully. This
profile refuses those accesses and writes nothing, even if that unit also
contains safe selections. It does not guess an uppercase name for any field.

The shared compiler planner attributes all source units with the old compiler
archive and all staged units with the target archive before committing. It
checks that every field still resolves to the verified binary declaration at
the expected span. Only an explicit type qualifier can select a static field.
Static imports, project-defined native owners, shadowed or evaluated qualifiers,
failed compilation and multiple edited units cannot authorize an edit.

This is a field-binding guarantee, not proof of downstream overloads for
unrelated API changes, block-state equivalence, registry overrides, saved worlds
or gameplay. Neither server nor client game startup is required for these tests.

## Reproduce

Follow the [typed Blocks recipe](forge189-to-1122-typed-blocks.md) for the
`2318/stable_22` and `2859` **server** named compiler archives. Do not substitute
a client archive or the separate joined compiler. Create a three-line UTF-8 file:

```text
forge1122-typed-stock-blocks-items-world-v2
/absolute/path/to/forgeBin-1.8.9-11.15.1.2318-1.8.9.jar
/absolute/path/to/forge2859-SERVER-named.jar
```

Use ordinary `analyze` or `port` with `--experimental --from forge@1.8.9
--to forge@1.12.2 --src <project> --route-rule-inputs <manifest>
--rule-report <report.json>`. For Port, provide a fresh `--out <directory>`.
The shared bounded Java-only write gate still applies. A match count is a
number of source sites; one atomically edited file is one change.

Set `MODPORTER_FORGE189_NAMED_SDK` and `MODPORTER_FORGE1122_NAMED_SDK` to the
two absolute paths above. With the official MCP files from the recipe and
JDK 17 on PATH, verify the entire production table independently, then run the
focused tests:

```sh
python3 scripts/audit-forge189-stock-blocks.py \
  --old "$MODPORTER_FORGE189_NAMED_SDK" \
  --target "$MODPORTER_FORGE1122_NAMED_SDK" \
  --stable /path/to/stable/22/srgs/mcp-srg.srg \
  --config /path/to/mcp_config-1.12.2-20200226.224830.zip \
  --snapshot /path/to/mcp_snapshot-20171003-1.12.zip
./gradlew test --tests com.modporter.rules.forge189to1122.ForgeTypedStockBlocksCohortPassTest
```

The audit checks all five input hashes, reads native class declarations and
initializers without loading the game, and compares the derived rows and
refusals with production. The expected rows SHA-256 is
`b2acbbecd3baacc78642ce1598978b08ff98097388dba4e45aa303b7f617382e`.
Without the external compilers, only the non-native JUnit checks run.
