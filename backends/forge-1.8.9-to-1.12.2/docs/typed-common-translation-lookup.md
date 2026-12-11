# Exact common translation lookup, Forge 1.8.9 to Forge 1.12.2

The existing common `StatCollector` facade pass has an optional compiler-bound
entry point for files containing fully qualified or explicitly static-imported
`translateToLocal(String)` calls. The normal default pipe and its single-type
import behavior are unchanged. The selector is
`forge1122-typed-common-translation-lookup-v1`; pass the selector, physical old
Forge 2318 named stable-22 JAR, and physical target Forge 2859 staged MCP
compiler authority on three lines through `--route-rule-inputs`. Both archives
are pinned, and the old and generated complete Java cohort are attributed.
Gradle is Analyze-only and at most one Java unit can be written.

The target is `net.minecraft.util.text.translation.I18n`, not the separate
client resource `net.minecraft.client.resources.I18n`. The rule leaves the key
expression untouched, preserves unrelated client and author calls, and only
removes imports consumed by the verified lookup. Unsupported overloads,
evaluated receivers, method references, wildcard static imports and alternate
authority are held. Already attributed target source is a no-op. The selector
cannot silently drop a selected compatibility runtime.

The old and target native lookups with equivalent loaded maps preserve
case-sensitive hits, missing-key fallback (the original key), null behavior,
input evaluation and the observed parser's duplicate/Unicode/numeric format
behavior. The old bundled stock path is `en_US.lang`; the target official
server loads `en_us.lang`. This source rule edits neither filenames nor locale
keys or client loading. It does not promise equivalent translations when the
loader supplies different resources or locale overlays.

Ordinary Analyze/Port and target Java 8 compilation exercised scoped author
expressions from Battlegear's `gui.done` and InfiniteInvo's unlock-slot label,
respelt in the two supported additional forms. Native compare used genuine
Forge LaunchWrapper bootstrap, source and target stock language resources,
and the exact original InfiniteInvo English file explicitly injected on both
sides. It is a lookup-scope check, not an original whole-mod or client/Strict
acceptance run.

