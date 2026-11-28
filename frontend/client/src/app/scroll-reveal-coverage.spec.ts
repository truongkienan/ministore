/**
 * Every user of `ftco-animate` must import `ScrollReveal` — TASK-206.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS, and it is the same reason `icon-css.spec.ts` does.
 * ---------------------------------------------------------------------------
 * `assets/scss/style.scss` declares `.ftco-animate { opacity: 0; visibility:
 * hidden }` and it compiles into the shipped bundle. The template revealed
 * those elements with jQuery Waypoints adding animate.css classes; Q-010
 * dropped jQuery and animate.css was never copied into this app — so for four
 * tasks NOTHING removed the hidden state and fourteen elements across nine
 * pages were invisible in production.
 *
 * `ScrollReveal` fixes that by attaching to the class. But a directive only
 * attaches where its component imports it, so the defect is one forgotten
 * `imports:` entry away from returning — on a page whose own spec would still
 * pass, because every one of them asserts text through jsdom and jsdom has no
 * concept of opacity.
 *
 * THAT IS EXACTLY WHAT MADE THIS INVISIBLE THE FIRST TIME, so the guard is
 * structural rather than behavioural: it reads the source and asserts the
 * pairing, in the same way `icon-css.spec.ts` asserts that no icon class is
 * used without a declaration, and `app.routes.spec.ts` that no route is
 * eagerly loaded.
 *
 * ---------------------------------------------------------------------------
 * WHAT IT CAN SEE.
 * ---------------------------------------------------------------------------
 * `import.meta.glob` over `.html` and `.ts` returns their full text — v11.41
 * probed this, and notes the one thing it CANNOT read: a `.css` import yields
 * an empty string under Angular's test builder. So the CSS cascade that makes
 * visible the default is not assertable here and was verified against the built
 * stylesheet instead; this spec owns the directive-to-markup pairing, which is
 * the half that drifts.
 *
 * PAIRING A TEMPLATE WITH ITS COMPONENT BY FILENAME, which is this app's own
 * convention: `cart-page.html` belongs to `cart-page.ts`, and
 * `templateUrl: './cart-page.html'` is checked rather than assumed. An inline
 * template in a `.ts` file is simpler still — the usage and the imports are in
 * one file.
 */

const sources = import.meta.glob(['./**/*.html', './**/*.ts', '!./**/*.spec.ts'], {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>;

/**
 * The class as an actual class, not as prose.
 *
 * Comments are stripped for the same reason `icon-css.spec.ts` strips them:
 * this very file's sibling comments discuss `ftco-animate` at length, and a
 * scanner that counted a mention as a usage would demand an import from any
 * file that merely explains the mechanism. TASK-206 learned that there, where
 * the word `icon-css` in a template comment failed two assertions.
 */
function withoutComments(text: string): string {
  return text.replace(/<!--[\s\S]*?-->/g, ' ').replace(/\/\*[\s\S]*?\*\//g, ' ');
}

/** Inside a class attribute, so `[class.ftco-animate]` would count too. */
const USAGE = /ftco-animate(?![\w-])/;

/**
 * The directive DECLARES the class as its selector, which is not a usage.
 *
 * Found by the first run of this spec, which reported
 * "scroll-reveal.ts uses ftco-animate but does not import ScrollReveal" — the
 * directive being asked to import itself. The same false-positive shape as the
 * comment case below, and excluded the same way: by what the file CONTAINS
 * rather than by its name, so renaming or moving the directive cannot silently
 * disable the exclusion and a second directive on the same class would be
 * recognised too.
 */
const DECLARES = /selector:\s*'\.ftco-animate'/;

function usesTheClass(text: string): boolean {
  const code = withoutComments(text);
  return !DECLARES.test(code) && USAGE.test(code);
}

/** `./pages/cart-page.html` to `./pages/cart-page.ts`. */
function componentFor(templatePath: string): string {
  return templatePath.replace(/\.html$/, '.ts');
}

describe('scroll-reveal coverage', () => {
  /**
   * THE ASSERTION THIS FILE IS FOR.
   *
   * Every file whose markup carries the class must have a component that
   * imports the directive. Named per failure, so a break says which page would
   * go invisible rather than just that a count changed.
   */
  it('gives every user of ftco-animate a component that imports ScrollReveal', () => {
    const unguarded: string[] = [];

    for (const [path, text] of Object.entries(sources)) {
      if (!usesTheClass(text)) {
        continue;
      }

      const componentPath = path.endsWith('.html') ? componentFor(path) : path;
      const component = sources[componentPath];

      if (component === undefined) {
        unguarded.push(`${path} has no component at ${componentPath}`);
        continue;
      }

      // The import statement AND the imports array — one without the other is
      // the shape that compiles and does nothing. An unused import is a lint
      // error, not a runtime one, so both are checked.
      const declared = /import \{[^}]*\bScrollReveal\b[^}]*\} from/.test(component);
      const registered = /imports: \[[^\]]*\bScrollReveal\b[^\]]*\]/.test(component);

      if (!declared || !registered) {
        unguarded.push(
          `${path} uses ftco-animate but ${componentPath} does not ` +
            `${declared ? 'register' : 'import'} ScrollReveal`,
        );
      }
    }

    expect(unguarded).toEqual([]);
  });

  /**
   * NOT VACUOUS. A glob that matched nothing, or a pattern that matched
   * nothing, would make the assertion above pass for every possible input —
   * which is the failure v11.41 recorded for an "every class is declared"
   * check that could not read any stylesheet.
   *
   * The count is asserted as a FLOOR rather than exactly, because adding a
   * section with a fade is ordinary work and should not fail a test. Ten is the
   * current number of files and comfortably above zero.
   */
  it('finds the files that use the class, so the check cannot pass vacuously', () => {
    const users = Object.entries(sources)
      .filter(([, text]) => usesTheClass(text))
      .map(([path]) => path);

    expect(Object.keys(sources).length).toBeGreaterThan(10);
    expect(users.length).toBeGreaterThanOrEqual(10);

    // The nine pages the defect affected, plus this task's own home page. If
    // one of these stops using the class the fade has been dropped from it,
    // which is a decision worth making deliberately.
    for (const expected of [
      './layout/site-footer.html',
      './pages/account-page.html',
      './pages/cart-page.html',
      './pages/checkout-page.html',
      './pages/home-page.html',
      './pages/order-detail-page.html',
      './pages/orders-page.html',
      './pages/product-page.html',
      './pages/shop-page.html',
      './pages/wishlist-page.html',
    ]) {
      expect(users, `${expected} no longer uses ftco-animate`).toContain(expected);
    }
  });

  /**
   * A MENTION IS NOT A USAGE, asserted so the comment-stripping cannot be
   * quietly removed. `ScrollReveal`'s own source discusses the class
   * throughout and imports nothing; if stripping stopped working, the
   * assertion above would demand that the directive import itself.
   */
  it('does not count a class named in a comment as a usage', () => {
    expect(usesTheClass('<!-- ftco-animate is the hook -->')).toBe(false);
    expect(usesTheClass('/* ftco-animate is the hook */')).toBe(false);
    expect(usesTheClass('<div class="ftco-animate">')).toBe(true);
  });

  /**
   * NOR A DECLARATION. The directive's own `selector: '.ftco-animate'` matched
   * on this spec's first run and asked the directive to import itself.
   */
  it('does not count the directive declaring the class as a usage', () => {
    expect(usesTheClass(`selector: '.ftco-animate',`)).toBe(false);
    expect(sources['./shared/scroll-reveal.ts']).toContain(`selector: '.ftco-animate'`);
  });
});
