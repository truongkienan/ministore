/**
 * The icon classes this app may use — TASK-133.
 *
 * WHY THIS EXISTS. TASK-133 trimmed `icomoon.css` from 1631 declarations to 10
 * and `ionicons.min.css` from 698 to 9, and deleted `flaticon.css` outright.
 * Every stylesheet in angular.json's `styles` array is concatenated into ONE
 * global styles.css that counts in full against the initial budget, and CSS is
 * not tree-shaken, so the unused 2310 declarations were 125 kB shipped on every
 * page load.
 *
 * That saving introduced exactly one hazard: **a class that is used and not
 * declared renders a BLANK BOX, with nothing logged.** Same silent failure
 * v11.28 recorded for a `@font-face` pointing at a dropped file, and the same
 * shape as nearly every defect this project has found — a mechanism that runs,
 * throws nothing, and does nothing. The saving is only safe if the property is
 * asserted rather than remembered.
 *
 * ---------------------------------------------------------------------------
 * WHAT THIS CAN AND CANNOT SEE, because the first draft got it wrong.
 * ---------------------------------------------------------------------------
 * The intended test was "every referenced class is declared in the CSS", read
 * via Vite's `?raw`. **Under Angular's test builder a `.css` import yields an
 * EMPTY STRING** — probed both `?raw` and `?inline`, both length 0, while the
 * same glob over `.html` and `.ts` returns their full text. Angular's CSS
 * plugin treats stylesheet imports as side effects, so there is no way to read
 * the declarations from a spec. (`icomoon.css`'s own header records the related
 * limitation: vitest here has no filesystem, which is why TASK-119 verified its
 * `url()` paths with a build-time probe.)
 *
 * So the invariant is split, and both halves are enforced:
 *
 *   - THIS SPEC owns usage: the set of classes referenced by templates and
 *     components must equal ALLOWED, below. A new `class="icon-star"` fails
 *     here, which is the case that actually happens.
 *   - THE TRIM SCRIPT owns the CSS: it derives the same set by scanning src/,
 *     refuses to write a stylesheet missing any of them, and re-checks every
 *     `url()` against the shipped font files. Its run is recorded in the
 *     Change Log, as TASK-119's probe was.
 *
 * EQUALITY, NOT CONTAINMENT, and that is deliberate: a class dropped from the
 * last template that used it also fails, telling you the declaration is now
 * dead weight. A subset check would let the stylesheet quietly refill.
 */

/**
 * Every template and every component file.
 *
 * BOTH EXTENSIONS ARE NEEDED, and globbing only `.html` would have been a real
 * hole: `top-bar.ts` and `product-card.ts` hold inline templates carrying five
 * of the nineteen classes between them.
 *
 * Specs are excluded. This file named `flaticon-award` in prose while the class
 * did not exist, and a spec that mentions a class must not thereby demand it —
 * TASK-206 has since restored all four, so the exclusion now matters for the
 * two that are still dropped, `flaticon-box` and `flaticon-salad`.
 */
const sources = import.meta.glob(['./**/*.html', './**/*.ts', '!./**/*.spec.ts'], {
  query: '?raw',
  import: 'default',
  eager: true,
});

/**
 * `(?<![$\w-])` is load-bearing, and a guard proved it. Scanning without it put
 * ELEVEN phantom classes into the used set — Bootstrap's form-validation
 * partials declare `$icon-size`, `$icon-valid-color`, `$icon-padding-right` and
 * more — and the only reason that surfaced is that the trim script refused a
 * set it could not satisfy. `.scss` is not scanned here at all, having been
 * checked first for icon classes used as SELECTORS: there are none.
 *
 * `flaticon-` IS INCLUDED THOUGH NOTHING USES IT, and that is the point. Its
 * stylesheet and fonts are gone, so a reference to one is undeclared by
 * definition — and `app.spec.ts` records that flaticon's four glyphs belong to
 * "the home and about page content", which **does not exist**: `/` still
 * serves TASK-121's placeholder, the route's `plannedIn: 'TASK-124'` names the
 * task that built the SHOP page, and nothing in Phase 12 builds a landing page.
 * The template's `index.html` and `about.html` use `flaticon-award`,
 * `flaticon-customer-service`, `flaticon-diet` and `flaticon-shipped`. Whoever
 * builds those pages would have got four blank boxes; now they get this test.
 */
const CLASS_PATTERN = /(?<![$\w-])(?:icon|ion|flaticon)-[a-z0-9_-]+/g;

/**
 * Comments are stripped before scanning — TASK-206, and it cost a failing run
 * to learn why.
 *
 * That task's template carries the comment "`icon-css.spec.ts` fails if a class
 * is used without being declared", explaining this very guard. The scanner read
 * `icon-css` out of it as a USED CLASS, and both assertions below failed
 * demanding a declaration for a file name.
 *
 * A class inside `<!-- -->` or a block comment is not rendered, so it is not a
 * usage, and stripping is strictly more correct than matching it. The failure
 * direction was at least the safe one — a loud spurious failure rather than a
 * missed usage — but it is still a false alarm waiting for the next person who
 * writes about an icon rather than using one.
 *
 * HTML comments and block comments only. `//` is deliberately left alone: in a
 * `.ts` file it would need line-by-line handling, and in CSS-ish prose it
 * appears inside URLs — for little benefit, since the class pattern needs a
 * hyphen and a lowercase word, which a dropped `// TODO: icon-star` would still
 * catch as a real-looking usage worth a second look.
 */
function withoutComments(text: string): string {
  return text.replace(/<!--[\s\S]*?-->/g, ' ').replace(/\/\*[\s\S]*?\*\//g, ' ');
}

/**
 * The nineteen declared in the trimmed stylesheets, and the complete list of
 * what may be used without adding a declaration first.
 */
const ALLOWED = [
  // TASK-206 restored flaticon for these four, and only these four. The home
  // page's service blurbs are the template's only users of the family.
  'flaticon-award',
  'flaticon-customer-service',
  'flaticon-diet',
  'flaticon-shipped',
  'icon-envelope',
  'icon-facebook',
  'icon-heart',
  'icon-instagram',
  'icon-map-marker',
  'icon-paper-plane',
  'icon-phone',
  'icon-phone2',
  'icon-shopping_cart',
  'icon-twitter',
  'ion-ios-add',
  'ion-ios-arrow-down',
  'ion-ios-arrow-up',
  'ion-ios-cart',
  'ion-ios-close',
  'ion-ios-heart',
  'ion-ios-menu',
  'ion-ios-remove',
  'ion-ios-search',
] as const;

function referenced(): Map<string, string[]> {
  const where = new Map<string, string[]>();
  for (const [path, text] of Object.entries(sources)) {
    for (const name of withoutComments(text).match(CLASS_PATTERN) ?? []) {
      where.set(name, [...(where.get(name) ?? []), path.replace('./', '')]);
    }
  }
  return where;
}

describe('icon CSS', () => {
  it('uses no icon class the trimmed stylesheets do not declare', () => {
    const extra = [...referenced()]
      .filter(([name]) => !(ALLOWED as readonly string[]).includes(name))
      .map(([name, paths]) => `${name} (used in ${paths.join(', ')})`);

    /*
     * IF THIS FAILS, ADD THE DECLARATION — do not remove the usage and do not
     * just extend ALLOWED. Three steps:
     *   1. copy the rule from the template's original stylesheet under
     *      `template/client/vegefoods_template/css/`, left untouched by
     *      TASK-133 precisely so the full set stays available;
     *   2. add the name to ALLOWED above;
     *   3. for a whole missing FAMILY — `flaticon-` — also copy its
     *      `@font-face` and font files and add the stylesheet to
     *      angular.json's `styles`.
     * Extending ALLOWED alone turns a failing test into a blank box.
     */
    expect(extra).toEqual([]);
  });

  it('declares nothing it has stopped using', () => {
    const names = new Set(referenced().keys());
    const orphaned = ALLOWED.filter((name) => !names.has(name));

    /*
     * THE OTHER DIRECTION, and worth testing because the stylesheet cannot
     * shrink by itself. A glyph dropped from the last template that used it
     * leaves a declaration nobody needs, which is how 2310 of them accumulated
     * in the first place.
     */
    expect(orphaned).toEqual([]);
  });

  it('reads something, so an empty glob cannot pass vacuously', () => {
    /*
     * BOTH TESTS ABOVE PASS TRIVIALLY IF THE GLOB MATCHES NOTHING, which is how
     * a guard quietly stops guarding — a moved directory or a changed pattern,
     * and it still goes green. This is what makes them mean anything. It is
     * also not hypothetical here: the first draft of this spec globbed `.css`
     * as well and got a map of EMPTY STRINGS, which would have made an
     * "every class is declared" assertion pass for every possible input.
     */
    expect(Object.keys(sources).length).toBeGreaterThan(10);
    expect(referenced().size).toBe(ALLOWED.length);
    for (const text of Object.values(sources)) {
      expect(typeof text).toBe('string');
    }
    expect(Object.values(sources).some((t) => t.length > 0)).toBe(true);
  });

  it('finds the inline-template components, not just the .html files', () => {
    const paths = [...referenced().values()].flat();

    /*
     * The hole the first draft would have had. Five of the nineteen live in
     * TypeScript, so a `.html`-only glob would have declared them unused and
     * the second test would have demanded their declarations be deleted.
     */
    expect(paths.some((p) => p.endsWith('layout/top-bar.ts'))).toBe(true);
    expect(paths.some((p) => p.endsWith('shared/product-card.ts'))).toBe(true);
    expect(paths.some((p) => p.endsWith('.html'))).toBe(true);
  });
});
