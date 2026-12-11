# Multi-file reviewed registry-key cohorts

The existing explicit Forge 1.20.1 → 1.19.2 registry-key profiles can
approve one to eight changed Java files **of the same selected profile**.
This reuses the existing native roles and SDK pins, including exact
attribution to the original and projected native classes. It introduces
no new registry role and does not activate any profile by default.

The manifest still binds the entire original closed workspace and an
independently pre-staged complete Java workspace. Only approved edits
may change; unselected files must be identical and still participate in
the source and target compiles. Each side is attributed once across all
the proposed source locations, with the resulting proof partitioned and
checked by exact source path, source hash, native symbol, and generic type.
A late wrong role or incorrect stage causes rejection before an output
directory is copied.

Ordinary Port stages the replacement bytes for every changed file before
replacing them in its fresh output copy. Each file is replaced by an
atomic rename, not a whole-directory transaction. A later output I/O
failure can leave a partially written output copy; it is not accepted.
The original and independent pre-staged inputs are never edited.
This does not qualify dynamic callbacks, bootstrap, gameplay or a
whole input mod; it moves only verified source operations.

```sh
python3 verify-key-cohort.py <jdk17-bin> <normal-cli-classpath> <modern-tsv> <target-tsv> <new-output-dir>
```

The replay uses the existing authenticated noise-key role classpaths.
Two positive Port cases place noise, settings and density key factories
in three different Java files and compile them together with an
unchanged fourth dependent file. Both ordinary product trees receive
a separate target javac check. The replay also checks selected/default
Analyze and four before-copy failures, including a faulty final file
and a nine-edit request above the eight-file bound. No game is started.
