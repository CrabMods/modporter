# Common translation forwarders (1.12.2 to 1.16.5)

On ordinary experimental Analyze/Port opt in with
`MODPORTER_FORGE1122_COMMON_TRANSLATION=stock-mcp-20210309`. The default
route is unchanged. Supply canonical absolute paths to the three original
artifacts:

| Variable | Required artifact |
| --- | --- |
| `MODPORTER_FORGE1122_SOURCE_ABI` | Named 14.23.5.2859 client export, SHA-256 `af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d` |
| `MODPORTER_FORGE1122_BLOCKSTATE_TARGET_CLIENT` | Original 1.16.5 client, SHA-256 `00b5ebbc33e95ea88c1ab80601599c9827e9aa861d93ccc2cfcbbfd996e86263` |
| `MODPORTER_FORGE1165_COMMON_LANGUAGE_SERVER` | Original 1.16.5 server, SHA-256 `58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6` |

This is a **stock common API** profile, not an alternate Forge SDK.
The backend reads both stock class files without loading them. The emitted
names are specifically MCPConfig 1.16.5-20210115.111550 (SHA-256
`80216a0f4ae79d81a5e11ceccaa97582a1f6a2cf079b7703b88a99a26547b342`)
and MCP snapshot 20210309-1.16.5 (SHA-256
`10f594cba619b5380e78886adfa9c5dc453106abb7ab0f19db9ee320b3cd57e7`).
Both distributions expose `ly.a()` and `ly.a(String)`. The first maps to
`LanguageMap.getInstance()`; the second is `func_230503_a_` and has no
additional name in that snapshot. Neither another mappings channel nor
patched Forge linkage is certified by this profile. Existing rules that
require an exact named Forge SDK still require their own pins.

The unit must be a single Java 8 forwarding class with one explicit
`net.minecraft.util.text.translation.I18n` import. Each public static
String method returns a direct native `translateToLocal(String)` or
`translateToLocalFormatted(String, Object...)` call with the method's
original parameters in order. The wrapper and parameter names need not
match the called API. Class and descriptor attribution, import ownership,
surrounding declarations, direct arguments and complete source membership
are checked. An additional legacy use, altered argument, custom parent,
wildcard import, source shadow, generated-name collision, noncanonical
token span or binary dependency requires separate review.

Selecting the client-only translation facade on a common path breaks a
dedicated server. Instead each call reads the current common map. It holds
that instance's monitor across lookup and formatting, handles null keys,
passes the original argument array to Java's default-locale formatter and
catches only `IllegalFormatException` **after** lookup. The class's public
surface, comments outside replaced tokens and line endings are retained.
This contract compares equal dictionary inputs. It does not guarantee
unchanged built-in keys, mod pack order, reload races, a customized
dictionary implementation or equivalent translations from other packs.

For legacy resource files select `MODPORTER_FORGE1122_LANGUAGE_RESOURCES=closed`
separately. The shared Java graph and selected resource roles use one undo
scope. Subscription annotations and translations may own different files,
not the same file. A changed read-only peer during a late resource check
invalidates all staged edits. As elsewhere, rollback will not overwrite a
concurrent editor's work. This mechanism is not crash recovery.

## Separate consumer and producer source sets

Run the producer first. To check an unchanged downstream Java caller using
the same profile, supply both of these existing-format manifest paths:

* `MODPORTER_FORGE1122_SOURCE_DEPENDENCIES`: the original producer Java root.
* `MODPORTER_FORGE1165_TRANSLATION_SOURCES`: its separately migrated Java root.

Each manifest has one `SHA-256<TAB>absolute-Java-root` entry. Both files
must be canonical. As for other source dependencies, the hash covers the
UTF-8 lines `relative/path.java<TAB>lowercase-file-sha256<LF>`, sorted by
relative path. The two source sets and the caller's project must be disjoint.
Do not use a binary file or a target SDK in either slot.

The rule recomputes the producer's exact transformation from the original
sources. The target must have precisely the corresponding Java membership
and bytes, including every untouched peer. Self-pinning a different target
is insufficient. The full JDK compiler then attributes the caller and
original producer using immutable in-memory sources, the original named
ABI, Java 8 platform signatures, no implicit source search and no annotation
processing. Neither project classes nor processors are loaded or run.
Allow up to 512 files and 8 MiB per source set, 1 MiB per file.

At least one real, type-qualified invocation must bind to a projected public
forwarder through an ordinary explicit import. Static imports, wildcard
imports of that package, evaluated receivers, method references, unrelated
or shadow owners and simultaneous Java changes require review. A read-only
binding is reported as an acceptance with **zero Java edits**. It does not
copy either dependency. Changing an external tree or its manifest during
resource installation invalidates the transaction. This is a source-linkage
check, not a substitute for compiling the target producer and caller or for
loading the intended resource packs.
