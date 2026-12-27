# Fabric 1.18.2 to 1.19.2

This experimental route requires named Yarn SDKs for both versions. Its build,
Java and resource passes share a proposed edit set. The last pass validates the
proposed Java and publishes edits only after every pass has accepted the project.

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
  It stages files and restores prior files and newly created directories in
  reverse order if publication fails.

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
| `>=1.18.2`, `*` or a Gradle version placeholder | Unchanged |

For the bounded form, the lower endpoint may omit the patch or use 0, 1 or 2.
The upper endpoint may end in `.0`. Unsupported 1.18 predicates, mixed migrated
and unchanged alternatives, and malformed requirements cause a refusal.

## Chat filtering

The 1.18.2 server chat handler accepts `TextStream.Message` in its filtering
callback. In 1.19.2 the filter returns a future of `FilteredMessage` and the
handler processes signed messages. A class rename cannot preserve those
semantics. The Java pass refuses references to the removed nested message
type under `fabric.1182.refusal.non-lossless`. The outer `TextStream` still
exists. A project-defined class with the same simple name is unrelated.
