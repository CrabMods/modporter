# Exact expanded common translation formatting

The optional forge1122-typed-common-expanded-translation-format-v1 profile
attributes the native common facades on both named SDKs. It supports the
expanded String/Object varargs overload when every formatting value has a
primitive or String source type, preserving the argument expressions,
boxing, evaluation order and native formatted lookup. It also migrates
ordinary common String lookups in the same closed unit when present.

Explicit array arguments, null literals, general Object arguments, method
references, and client I18n are held. No language asset, locale, formatting
pattern or registry state is rewritten. This does not establish correctness of
a resource pack or screen. Defaults and the plain lookup selector are unchanged.
