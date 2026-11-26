/**
 * The one `import.meta.glob` signature `icon-css.spec.ts` needs — TASK-133.
 *
 * WHY DECLARED HERE RATHER THAN PULLED IN. Vite ships these types at
 * `node_modules/vite/client.d.ts`, but **`vite` is a transitive package**: it
 * arrives under vitest and `@angular/build` and appears nowhere in
 * package.json. Referencing `vite/client` from a tsconfig would make
 * compilation depend on npm's hoisting layout, and adding vite as a direct
 * dependency to type a single spec would spend Q-010's "eight dependencies,
 * all Angular or rxjs" on nothing at all. One local declaration costs less and
 * states exactly what is relied on.
 *
 * WHY A `.d.ts` RATHER THAN A CAST AT THE CALL SITE. `import.meta.glob` is a
 * BUILD-TIME TRANSFORM, not a runtime API — Vite rewrites the call into a map
 * of static imports, and `import.meta.glob` does not exist when the code runs.
 * The transform matches the call syntactically, so the call must stay literally
 * `import.meta.glob(...)`: assigning it to a variable or wrapping it in a
 * `as` cast risks the rewrite not happening, and the failure mode is a runtime
 * "glob is not a function" rather than a type error. Augmenting the interface
 * leaves the call untouched.
 *
 * ONLY `.html` AND `.ts` CAN BE READ THIS WAY. Under Angular's test builder a
 * `.css` import yields an EMPTY STRING — probed with both `?raw` and `?inline`,
 * both length 0 — because Angular's CSS plugin treats stylesheet imports as
 * side effects. `icon-css.spec.ts` is shaped around that.
 *
 * NARROWED TO THE EAGER RAW FORM on purpose. Vite's real signature has many
 * overloads returning lazy loaders, promises or module namespaces; declaring
 * only the one shape in use means a call that drifts from it fails to compile
 * instead of returning something that is not a string map.
 */
interface ImportMeta {
  readonly glob: (
    pattern: string | readonly string[],
    options: { readonly query: '?raw'; readonly import: 'default'; readonly eager: true },
  ) => Record<string, string>;
}
