# Fabric 1.18.2 to 1.19.2

This experimental route migrates Yarn-mapped Fabric 1.18.2 projects to Fabric 1.19.2.
Its build, Java and resource passes share a proposed edit set. The last pass validates
the proposed Java and publishes edits only after every pass has accepted the project.

## Component ZIP usage and automatic SDK setup

- Run with `--experimental` from the extracted component ZIP:
  `./modporter port --src <mod> --out <out> --from fabric@1.18.2 --to fabric@1.19.2 --experimental`
- **Automatic SDK preparation**: on first run, the component ZIP downloads and caches
  the pinned public 1.18.2 and 1.19.2 Yarn Fabric development SDKs automatically under
  `MODPORTER_SDK_CACHE` (or the default user cache). No internal `sdk.json` or
  `sdk.lock` files are required.
- **Requirements**: Java 21 (CLI launcher), Python 3.11+ (ZIP SDK helper), and JDK 17
  (Loom SDK export and Gradle 8.10.2 mod builds).
- **Offline reuse**: after the cache is populated (or pre-warmed via
  `./modporter sdk --from fabric@1.18.2 --to fabric@1.19.2`), pass `--offline` to reuse
  the checksum-verified cache with zero network access.
- **Optional custom `--sdk-lock`**: supplying an explicit `--sdk-lock <file>` remains
  optional and continues to be strictly validated fail-closed.

## Java and resource safeguards

- A two-argument `StringIdentifiable.createCodec` may use the one-argument
  target only for a private, unexposed index of all enum values keyed by the
  same final string field as `asString()`. Other decoders require manual review.
- The resource pass removes a direct `close()` only when its receiver binds to
  the same declaration as the try resource. A nested declaration can shadow it.
- Mixin parameter removal requires paired method signatures. For an
  `@At("INVOKE")` redirect the selected instruction, receiver and arguments
  must agree in both SDKs. Only unused enclosing captures can be removed.
  An explicit selector follows the target descriptor even without captures.
- The final pass checks destination parents and planned paths before writing.
  It verifies replacements and recovery copies beside each destination.
  If installation or source removal fails, it reverses the moves and removes
  new paths. A failed restoration retains its recovery copy for inspection.
- Applied changes and accepted matches appear at publication. A veto keeps
  the original rule IDs and refusals, with zero applied changes. Report
  locations are relative to the project root.

## Minecraft requirements

`fabric.1182.fabric-mod-json` reads only `depends.minecraft`. Exact pins and
patch floors retain their operators. A nonempty array of supported pins stays
an array in the original order.

| Source requirement | Result |
| --- | --- |
| `1.18.2` or `=1.18.2` | `1.19.2` or `=1.19.2` |
| `~1.18.2` | `~1.19.2` |
| `1.18.x`, `1.18.*`, `~1.18` or `~1.18.x` | `~1.19` |
| `>=1.18.2 <1.19` | `>=1.19.2 <1.20` |
| `>=1.18.2`, `*` or `>=1.17 <1.20` | Unchanged |
| `>=1.17 <1.19` or an unresolved placeholder | Blocking refusal |

For the bounded form, the lower endpoint may omit the patch or use 0, 1 or 2.
The upper endpoint may end in `.0`. Unsupported 1.18 predicates, mixed migrated
and unchanged alternatives, and malformed requirements cause a refusal.
Each retained alternative must parse. At least one must admit 1.19.2 under
all of its space-separated predicates. Numeric releases support exact
versions, inequalities, major and minor floors, and trailing wildcards.
An array of only old intervals fails even if none mentions 1.18.

## Chat filtering

The 1.18.2 server chat handler accepts `TextStream.Message` in its filtering
callback. In 1.19.2 the filter returns a future of `FilteredMessage` and the
handler processes signed messages. A class rename cannot preserve those
semantics. The Java pass refuses references to the removed nested message
type under `fabric.1182.refusal.non-lossless`. The outer `TextStream` still
exists. A project-defined class with the same simple name is unrelated.
