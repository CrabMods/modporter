# Client pack metadata, Forge 1.12.2 → 1.16.5

On the experimental Analyze/Port route set `MODPORTER_FORGE1122_PACK_METADATA=closed`
to bind `src/main/resources/pack.mcmeta` to the client resource readers selected
for that module. It is off by default. Select the relevant companion roles:

- `MODPORTER_FORGE1122_LANGUAGE_RESOURCES=closed`: retain the complete original
  translation set and add the checked JSON successors.
- `MODPORTER_FORGE1122_BLOCKSTATE_VARIANTS=closed`: require the closed stock
  selector and model-location grammar.
- `MODPORTER_FORGE1122_STOCK_MODEL_TEXTURES=closed`: prove stock sprite
  successors under the supplied Programmer Art overlay. Mod-owned resource IDs
  are retained, not redirected to the stock atlas. When the metadata role is
  selected, every directly referenced local texture must also be present as a
  supported PNG (with its companion metadata when animated). Local-only models count even without a stock rewrite.

The pinned named Forge 14.23.5.2859 client ABI and two unmodified client
archives are distinct inputs (`MODPORTER_FORGE1122_SOURCE_ABI`,
`MODPORTER_FORGE1122_BLOCKSTATE_LEGACY_CLIENT` and
`MODPORTER_FORGE1122_BLOCKSTATE_TARGET_CLIENT`). Stock model analysis also
uses `MODPORTER_FORGE1122_STOCK_PROGRAMMER_ART`. It does not copy or enable
a resource pack. Stock artwork without that overlay may be different.

Item files under `assets/<namespace>/models/item/` are read in place, not
counted as edits. The metadata role accepts direct references to independently
owned local block models. A stock block parent instead requires identical
unparented geometry and texture bindings verified against both clients and
Programmer Art. Stock generated templates and their ancestors are compared
through the built-in generator; only the target generated root may add
`gui_light: front`. The model must name contiguous `layer0` … `layer4` slots
starting at zero, with direct local sprite IDs. The client readers retain
the original ID (including the folder name). Literal display triples are
bounded and retained; this does not verify lighting or rendered pixels.

A missing or foreign layer, an unowned parent, a predicate, item inheritance
outside the verified stock template chain, explicit frame sequences and custom loaders
require review. A late edit to an item or sprite rolls back the linked edits
without replacing the external change. Header-only selection does not grant
authority to migrate unowned block models.

A namespace with a `sounds.json` catalog owns its local `sounds/` bank.
The reader accepts direct, explicitly namespaced file choices (a string or
a name-only object). It preserves their order and repetitions, validates
each reference, and counts retained but unlisted files separately. A literal
legacy `category` label is retained, not interpreted as a mixer setting.
Foreign and unqualified samples, custom attributes, streaming or event
indirection require a separate role. Neither the catalog nor any sample
is modified.

The read-only Vorbis guard checks a single physical stream, page sequence,
flags, checksums, packet header order, channel and rate bounds, and sample
positions. In particular, a stream with no positive sample position before
its final page needs independent review: the two stock decoders can disagree
on how much of its tail belongs to the clip. This is not a general proof
of decoder agreement. The guard does not decode audio, validate every codec
packet, certify PCM identity, or test audible playback. A missing or changed
file, an unowned bank or a held timeline blocks the whole linked transaction,
not just the changed sound. Maximum catalog size 256 KiB, per-file size 1 MiB,
encoded bank cohort 16 MiB.

The source reader expects format 3. The target reader classifies 3 as too old
and 6 as compatible. Only that one digit can change. Whitespace, line endings,
literal description and optional literal `_comment` stay byte-identical. A
format-6 header still needs the same verification. Additional fields, duplicate
keys, escaped values, structured descriptions and build templates are held.

The format describes the resource root, not merely files changed this run.
Reject unclaimed resources, links, missing local dependencies or unsupported
sprites. Recheck membership, unchanged resource inputs and expected replacements
inside the same undo scope as subscription and resource writers. Sprite checks
cover the PNG container, CRCs, bounds and scanlines, not every ancillary
attribute, client-side decoding or rendering. Frames must be square,
noninterlaced, power-of-two side at most 512, RGB8, RGBA8 or indexed8 with a
full 256-color palette. Consecutive IDAT chunks form one bounded stream.

A single frame has no animation companion. A vertical strip of 2–256 frames
requires a neighboring `.png.mcmeta` declaring only a positive integral
`animation.frametime`. Neither file is modified. Loose companions, custom
dimensions, explicit frame lists, interpolation or late changes are held.
Decoded scanlines are limited to 64 MiB per transaction; the encoded sprite
and metadata cohort is limited to 16 MiB. Never discard files to satisfy
that subset. A real pack with additional content requires
additional readers before its header can be migrated.

This does not prove generated resources, data packs, other source sets, mod
registration, archive loading, texture baking, full gameplay or visual parity.
