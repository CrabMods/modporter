# Optional built-artifact handoff: Fabric source route

Bare `plan`, `port` and `chain` retain their source-only behavior and
receipts. On H2 `plan` or `port`, add `--require-h1-build` to require all
three of `--first-jar`, `--first-build-receipt`, and
`--trusted-first-build-receipt-sha256`. These are in addition to the existing
`--original`, `--src` (unchanged emitted H1 tree) and `--lock`. Evidence
without the explicit flag is refused. H2 remains unbuilt: it transforms the
replayed H1 **source**, not the H1 JAR. The JAR is checked for provenance and
supported structure. Neither command launches a build or runs a game.

The official `modporter port` command uses the same handoff options and
validator. Select `--from fabric@1.21.1 --to fabric@26.1.2 --experimental`,
use `--fabric-sdk-lock` in place of `--lock`, and add `--dry-run` to
validate evidence without writing output. The handoff options cannot be
used on the first hop, on another backend, or with the Yarn class preflight.

To issue a receipt, run the authentic configured H1 producer's `:remapJar`
outside this CLI and retain the complete task transcript. Retrieve the binding
using `handoff-binding --src H1_DIR --original ORIGINAL_DIR --lock LOCK`
on the same rule version. The command replays and validates exact H1 source
and prints `expected_first_build_source_binding`, which is not build evidence.
Once a trusted builder has actually verified which JAR the main task emitted,
that builder can issue this **external** receipt:

- `schema`: 1; `kind`: `modporter.fabric-built-handoff.v1`;
  `from`: `fabric@1.20.1`; `to`: `fabric@1.21.1`;
  `mod`: same manifest ID.
- Copy the exact five expected source binding fields into the receipt root:
  `source_tree_sha256`, `source_receipt_sha256`, `build_script_sha256`,
  `lock_sha256`, `route_fingerprint`.
- `archive`: exactly `name` (base name of the primary JAR), `bytes`
  (integer), `sha256` (lowercase hex of the produced bytes).
- `build`: exactly `exit_code: 0`, `archive_task: ":remapJar"`, and
  `log_sha256` (lowercase hex of the exact actual build transcript retained
  by the trusted builder).

Supply the receipt's digest from that independently trusted build,
**not** a digest you computed from an arbitrary received JSON envelope.
Digest trust is the caller's provenance boundary. The consumer does not
sign or cryptographically identify the builder or reinterpret the build log;
it verifies the specific receipt and actual JAR, replayed source, lock, and
code identity it was asked to trust. A JAR structure check rejects substituted
metadata, development/classifier archives and malformed entrypoint headers.
For supported author-owned language tables the primary archive must carry
exactly the locale paths and bytes projected from the replayed H1 resource
roots. Missing, changed, unreviewed, duplicate or nonportable locale paths in
that namespace fail admission. The source receipt already binds those path
and byte values; no separately supplied manifest is trusted. This checks
only the validated language tables, not byte identity for all resources.
The revised validator changes the route fingerprint; old external receipts
remain bound to the earlier validator. This does not prove class semantics,
remapping or runtime validation on its own.
The small current source grammar is intentionally restricted. No native
same-JAR runtime, GameTest or strict acceptance is inferred from this receipt.

A reviewed Gradle resource template may leave a sole literal `${version}`
in the **source** descriptor. Its exact `processResources` declaration binds
`version` to `mod_version + "+mc" + minecraft_version` for the root
`fabric.mod.json` only. In that case the archive comparison projects just
that field from the replayed target properties; it still compares the full
parsed descriptor and refuses the raw token, the prior game suffix, the
Gradle project/archive version, or any other metadata change. The
unexpanded source descriptor stays in the source replay digest; literal
descriptors continue using the previous comparison.
