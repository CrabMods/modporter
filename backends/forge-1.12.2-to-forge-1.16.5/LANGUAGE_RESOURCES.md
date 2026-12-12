# Forge 1.12.2 → 1.16.5 language resources

## Regular Analyze and Port

Set `MODPORTER_FORGE1122_LANGUAGE_RESOURCES=closed` to include language
resources in the normal pipeline, without selecting a stage or an input file.
Set `MODPORTER_FORGE1122_SOURCE_ABI` to the authenticated named Forge 2859
SDK. The pass checks the original Forge and Minecraft reader classes in
addition to the normal SDK check.

```sh
export MODPORTER_FORGE1122_SOURCE_ABI=/absolute/path/to/named-forge-2859.jar
export MODPORTER_FORGE1122_LANGUAGE_RESOURCES=closed
modporter analyze --experimental --from forge@1.12.2 --to forge@1.16.5 \
  --src source --rule-report language-analysis.json
modporter port --experimental --offline --from forge@1.12.2 --to forge@1.16.5 \
  --src source --out migrated --rule-report language-apply.json
```

This checks all legacy language directories in the selected module's
`src/main/resources/assets` tree as **one transaction**. The total limit
is 256 locales and 8 MiB of source data across the module. Each missing
JSON file goes next to its original in the migrated project. A byte-identical
existing JSON is left in place; a different one blocks all language writes.
A namespace containing only JSON is not migrated. If an earlier rule reports
an error, a refusal or a skipped source shape, the language pass does not
write. When [stock blockstate migration](BLOCKSTATE_VARIANTS.md) is also
enabled, the two roles share this write boundary: all inputs are checked
before either writes, then checked again before committing. Rollback
preserves pre-existing files and reports a conflict instead of removing a
generated translation whose contents another writer subsequently changed.
The initial project copy and unrelated passes are outside the transaction.
With the variable unset, the language rule does not participate.

## Explicit standalone resource stages

Use `legacy-lang-group` to stage every locale in **one namespace**. Select any
one of its `.lang` files as the anchor. The input project and the report parent
must exist. Choose an unused output directory and report file outside the project.

```sh
modporter port --experimental --offline --from forge@1.12.2 --to forge@1.16.5 \
  --src source --stage legacy-lang-group \
  --stage-input source/src/main/resources/assets/demo/lang/en_us.lang \
  --out translated --rule-report language-report.json
```

Use canonical paths without `.` or `..` components.
Add `--dry-run` to preview without writing resources. Use a different report
path when applying after preview. The result contains only
`src/main/resources/assets/demo/lang/*.json` under the new destination.
The author files stay in place. One accepted rule match covers the complete
directory; the change count is the number of locales emitted.

* Keep the directory closed: lowercase locale names, ordinary UTF-8 files,
  no existing JSON, links, nested folders or other entries. The limits are
  256 locales, 2 MiB per file and 8 MiB in the group. A refusal in one locale
  prevents the group from being staged. Membership and original bytes are
  checked before and after writing. Cleanup only targets entries created by
  this invocation.
* Stock syntax splits at the first equals sign. It keeps literal escape
  characters, whitespace, empty values and the last value of duplicate keys.
  Numeric placeholders are stored unchanged; the target reader normalizes them.
* Forge `#PARSE_ESCAPES` uses UTF-8 Java Properties syntax for the **whole**
  file. The stage holds ambiguous continuations where Java 8 and the host
  Java reader can differ, invalid Unicode, and values such as `%04d` or
  `%.2f` that the target reader would change but old Forge would not.
* For one stock file only, select `legacy-lang-resource` instead. Enhanced
  syntax requires the explicit group stage. Neither stage runs by default.

Review resource-pack ordering, generated source roots, custom loaders, renamed
translation keys and in-game reload independently. The stage tests the resource
format; it does not promise that Java call sites use the same keys.
