# Direct item construction with an unresolved client model key

This **incremental** profile only migrates the registration sites. It
does **not** migrate the client method or permit deploying the result.
Use [the direct factory inputs](typed-direct-item-factories.md), replacing
only the first line of the 14-line manifest by
`forge1122-typed-incremental-item-factory-client-boundary-v1`.

A declaration can combine a safe public nonthrowing ItemBlock constructor
and a completely different client problem. For example, a method can call

```java
ModelLoader.setCustomModelResourceLocation(this, i,
    new ModelResourceLocation(variants[i], "inventory"));
```

The array might come from another object or be changed after construction.
A lower-case archive does not prove a lower-case argument. On 2318 a
mutated `author:Changed` is observed as `author:Changed#inventory` in
`ModelLoader.onRegisterItems`, whereas the import-only 2859 control gives
`author:changed#inventory`. An independent Turkish-locale example also
changes the domain: `AuthorID:path` becomes `authorıd:path` on 2318 but
`authorid:path` on 2859. Do not promote a compile-only rename.

## Additional conditions

* The previous standalone contract is not weakened. This separate profile
  requires an actual source-owned item with the unresolved callback.
  Its additional direct interfaces must be public, top-level, non-generic,
  unannotated source contracts. Only abstract instance methods are allowed;
  no fields, static or default methods, parent interfaces, or nested types.
* Bind a public instance method with no parameters and void return type
  to a source interface method. Both must be marked with the true Forge
  `@SideOnly(Side.CLIENT)`. Bind the old explicit import, the native
  two-String constructor, the exact static ModelLoader descriptor, the
  current receiver, the same integer local used as the metadata and array
  subscript, a local String array, and the literal inventory variant.
* Require the entire constructor owner source to be unchanged. Check
  exactly the same import and allocation diagnostics on 2859 before and
  after staging: file, code, position, range and full diagnostic message.
  No additional target errors may remain. An in-memory diagnostic control
  must fully attribute after relocating the import. Never emit that control.
  Normal factory binding checks and constructor overload proofs still apply.

Run ordinary Analyze and Port with both `--report` and `--rule-report`.
The counts cover **only selected registrations**. Read the detailed
“Unresolved client model key left unchanged” note for the source file and
location. Compile the entire result separately; it is intentionally not a
successful build. Resolving the remaining key requires proving the actual
producer domain or preserving all observable values without alias collapse.

For real loader checks, register each controlled test item under its own
verified name before invoking the callback. The Forge delegates compare
by registry name. Two unnamed items can share a slot even when their Java
identities differ. Read through the public ItemModelMesher registration
callback, including a mutation control. This proves key dispatch only,
not resource loading, rendered output or a graphical client.
