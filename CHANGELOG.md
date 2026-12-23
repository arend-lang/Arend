# Changelog

The changes in each release of the Arend language, the CLI, the IntelliJ Arend plugin and arend-lib. A release's section is the plugin's change notes on JetBrains Marketplace and the body of its GitHub release; see [RELEASING.md](RELEASING.md). Earlier releases are announced on [the Arend site](https://arend-lang.github.io/).

## Unreleased

### Language

- An `\axiom` can have an implementation, checked like a `\lemma`. Its users depend on the axiom itself, not on the axioms of its implementation, and the axioms of a definition are minimized: an implemented axiom is not listed if the other listed axioms imply it.

### Plugin

- A `\meta` in the `\where` block of a definition with parameters no longer takes them as external parameters, as in the CLI.
- Definitions are typechecked in parallel, and several checks can run at the same time: checking a module no longer waits until a check of the whole library is finished. Definitions needed by several checks are typechecked only once.

### CLI

- Replace the ANTLR parser with a hand-written one. arend-lib parses in about 0.4 s instead of 80 s and with a fifth of the memory, and syntax errors are reported at the offending token as `Unexpected '<token>', expected <what>`. The `parser` artifact no longer exists.
- `_` binders have no name: `(_ : T)` in `\data`, constructor, field, `\Pi` and `\Sigma` telescopes is a type parameter, and `_` parameters of a coclause written as `\lam` and of `\let` functions have no name.
- `--show-times` with `--double-check` also prints how long double-checking each definition took, and `--double-check` works for single definitions (`Module:definition`).
- Definitions are typechecked in parallel, which makes typechecking arend-lib about twice as fast. `--typecheck-threads <N>` sets the number of threads; the default is half of the available processors. When a whole library is typechecked, errors are printed as soon as they are found, and the progress line shows the number of errors and goals.
- `--double-check` checks definitions in parallel, which makes it about three times faster on arend-lib. `--double-check-threads <N>` sets the number of threads; the default is half of the available processors.
- Comparing expressions is faster if they contain different level variables, functions defined as calls of other functions, or unevaluated fields and projections.
- `--show-comparisons` prints the slowest comparisons of expressions and the subexpressions that caused them.
- `--double-check` is about twice as fast: subterms that occur several times in a definition are checked once, and instances are compared field by field without unfolding them.

### arend-lib

- `alem` is implemented using `achoice`, and `markovPrinciple` is an axiom implemented using `alem`.

## 1.13.0 - 2026-11-28

This release adds directed type theory to the language: covariant binders, the directed interval and directed paths, directed HITs and a hierarchy of `\Cat` universes; arend-lib develops ∞-category theory on top of it. The CLI gains a warm daemon and a lint option, metas gain attributes, and arend-lib grows substantially in analysis, integration theory, algebra and homotopy theory.

### Language

- Introduce directed type theory: the directed interval `DI`, directed paths `DPath` and `~>` with `idd` and `d@`, the fillers `fill2` and `fill3`, directed transport `coe+`, `iso+` and `iso+_coe+`, and the Rezk axiom `rezk` in the prelude.
- Introduce `\Cat` universes of categories, containing `\Type` and `\Cat`; `\Cat u` is a type again. Prelude definitions such as `Path`, `=`, `coe` and `isoCat` accept categories.
- Introduce variance of binders: binders are invariant by default, `:⁺`, `->⁺` and `\Sigma⁺` mark covariant parameters, fields and `\Sigma`-types, and variance is checked in `\Pi`- and `\Sigma`-types, fields, `\data` parameters, patterns, `\case` and `\let`. Goals show the variance of bindings.
- Add the release rule for `\Sigma`-types, resizing for categories (`Resize+`, `ResizeCat`), `GroupoidType`, and non-directed univalence for `\Cat`.
- Allow directed HITs, attaching directed cells strictly, recursive functions on directed HITs, matching with `idd`, and covariant pattern matching in `\case`.
- `\Pi`-types with path types in the codomain, and `DPath`, can live in a finite universe; sort inference is improved.
- Add attributes (`\attr`) for metas, which give definitions to metas such as `positivity` and `gcongr` with instance-like visibility.
- Remove the implicit coercion from `Nat` to `Fin`.
- Typechecking is faster (level substitution, comparison, type computation, superclasses, linarith).

### Plugin

- The import optimizer runs on the Arend server and traces references and instances exactly; fixed "unused import" analysis and optimizing imports with aliases.
- The plugin saves binary caches and can show `.arc` views of modules; a flag disables saving them, and another enables logging.
- The info panel renders every comment; `{-` always opens a comment, and unclosed comments are reported.
- Pretty-printed code breaks lines (including coclauses) and keeps trailing doc comments in place when reformatting.
- Fixed bugs in goal links in injected editors, structure view navigation, stale resolve after import, the impossible elimination quick fix, highlighting, the formatter, inlay positioning, folding, move refactoring, file templates, library upgrades, loading zip libraries, and read actions.

### CLI

- Added a daemon: `arend -d` starts it, and later commands are served from the warm daemon; `--no-daemon` bypasses it.
- Added a `--lint` option that reports unused `\import` and `\open` commands and unused names in them.
- Module names on the command line accept wildcards, and per-module typechecking behaves like the full library check.
- The double-checker displays progress; fixed `--show-sizes` and `--show-times`.
- `-ss`, `-fu`, `-ch` and `-sc` find definitions by their `\alias` and accept operator characters in names.
- Binary caches are loaded definition by definition, written atomically, and invalidated per definition; an unreadable `.arc` file is treated as absent.
- Warn when a library in the library directory shadows the one in the current directory; `--help` and `-v` exit with 0.
- The CLI jar contains only `Prelude.ard`.

### arend-lib

- ∞-categories: groupoids, opposites, full and non-full subcategories, adjunctions, Yoneda, homotopy categories, nerves, truncations, orthogonal factorization systems, initial and final functors, Quillen's theorem A, localizations, categories with weak equivalences, pullbacks and pushouts, (locally) cartesian closed categories, and stable categories.
- Fibrations: left, right, (locally) cocartesian and cartesian fibrations, straightening, left and right Kan extensions, fiberwise localizations and opposites, exponents of fibrations, and directed univalence.
- Simplicial types: the simplex category, simplicial nerves, complete Segal types, geometric realization, and the equivalence between categories and complete Segal types.
- Integration theory: truncated Riesz spaces, measure rings and integration spaces with their adjunction, tensor products and completions, Lebesgue integration, Haar integrals and their uniqueness, the Stone–Yosida theorem, full integration spaces and their functional calculus.
- Lᵖ spaces: L⁰, Lᵖ and L∞ with functional calculus, Hölder, Minkowski, Clarkson, Young and Chebyshev inequalities, duality, and L∞ as a C*-algebra; Hilbert spaces.
- Real analysis: derivatives of cover maps, the mean value theorem, the fundamental theorem of calculus, derivatives of exp and log, convex functions, real powers, topological groups, Urysohn functions, and local compactness.
- Algebra: Sylow theorems, Fermat's little theorem, Jordan canonical form, separable and perfect extensions, primitive elements, basics of Galois theory, a preliminary fundamental theorem of algebra, and ideals of rngs.
- Homotopy theory: n-connectedness, homotopy groups and long exact sequences, Freudenthal, the Hopf fibration, van Kampen, Whitehead, Eilenberg–MacLane spaces and covers.
- Tactics: the `positivity` and `gcongr` metas, `linarith` for ordered monoids and groups, and `simplify` clears denominators (`dfield_simp`).

## 1.12.0 - 2026-07-29

This release includes a major internal overhaul of the universe/level system, an opt-in binary caching mode for the CLI, and substantial additions to arend-lib, most notably in algebraic geometry and analysis.

### Language

- Introduce types not bounded by universe levels. The old explicit level-bound machinery (`\lp`, `\plevels`, default level parameters) has been removed; level polymorphism is now inferred automatically by the level solver.
- Introduce classes not bounded by universe levels, with a local override available when a definition needs to be pinned to a finite level.
- Prefix application of infix operators is now forbidden. Applying an infix operator to a single argument is instead interpreted as a right section.

### Plugin

- Updated IntelliJ platform support to 2025.3, then to 2026.2.
- Added basic Arend support for the JetBrains Educational plugin (course builder, project generator, and task checker).
- Fixed a UI freeze in Find Usages, formatter performance issues, and the Arend Messages panel.

### CLI

- Added an opt-in binary cache (`.arc`) serialization mode for faster incremental rechecking: pass `--serialize` to persist typechecked results, and `-r`/`--recompile` to ignore existing caches.
- Added console query tooling: `-ss` (symbol search), `-ps` (proof search, previously IDE-only), `-fu` (find usages), `-ch` (class hierarchy), and `-sc` (scope), all with `--json` output support.
- REPL improvements: Ctrl+J (multi-line input), Ctrl+C (clear line), Ctrl+D (quit), `-L` support, and module preloading.
- Added support for typechecking individual definitions from the CLI.

### arend-lib

- Introduce scheme sites, affine opens, affine schemes, and general schemes built from a scheme site.
- Construct Spec and Proj; prove Spec is a reflective embedding of CRing^op into scheme sites and check the sheaf condition for the structure sheaf on Spec R.
- Define locally ringed locales and construct a fully faithful functor and equivalence of morphisms between scheme sites and locally ringed locales; prove every scheme can be reconstructed from a scheme site.
- Refactor locales and sites, including dense sites and preorder sites; prove the category of ringed locales is univalent.
- Cauchy product of power series; make exp and log(1+x) into functions with full analytic properties; define sin and cos and prove cos π = -1.
- Make complex numbers a Banach algebra.
- Define Noetherian rings and prove products of Noetherian rings are Noetherian; define Bar-Noetherian rings, bar induction, and prove the fan theorem.
- Prove Hilbert's basis theorem for Bar-Noetherian rings.
- Define tensor products of modules and of algebras.
- Refactor Heyting algebras, complete lattices, and the localization of rings and monoids.
- Replace Equiv with QEquiv and IsEquiv throughout the library.
- Refactor the hierarchy of substructures and group representation theory.
- Add natarith/intarith tactics extending the linarith-style solver, including Nat div/mod support.
