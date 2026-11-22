import { EnvironmentProviders, inject, provideAppInitializer } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { AuthService } from './auth.service';

/**
 * Re-establishes the session before the first render — TASK-122.
 *
 * THIS IS THE COUNTERPART OF HOLDING THE ACCESS TOKEN IN MEMORY. A reload
 * drops it by design (session.store.ts explains why), while the refresh token
 * survives in localStorage, so something must exchange one for the other
 * before the first request goes out.
 *
 * AWAITED, NOT FIRED AND FORGOTTEN. An initializer that returns nothing lets
 * bootstrap continue immediately, and the first requests then race the
 * refresh: whichever component loads fastest sends an unauthenticated call.
 * Returning the promise makes Angular wait.
 *
 * THE WAIT IS ALREADY COVERED. index.html holds the template's #ftco-loader
 * inside <app-root>, which the browser paints immediately and Angular replaces
 * on bootstrap (v11.29) — so the pause this introduces shows the loader the
 * template already had, rather than a blank page.
 *
 * THE LAZY ALTERNATIVE IS WRONG ON A STOREFRONT, which is worth writing down
 * because it is the obvious design and it works on the dashboard. Letting the
 * first 401 drive the refresh is fine when every endpoint needs a token. Most
 * of this application's catalog endpoints are PUBLIC: an unauthenticated
 * request returns 200 with anonymous content rather than 401, so a signed-in
 * shopper would see an empty cart, a missing wishlist, and no error anywhere.
 * Nothing throws, nothing logs, nothing looks broken.
 *
 * IT NEVER REDIRECTS AND NEVER REJECTS. AuthService.restore() resolves false
 * when there is no token or the token is dead, and false means "carry on as a
 * visitor" — anonymous browsing is the product, not a failure state. A
 * rejected initializer would abort bootstrap and leave the loader on screen
 * for ever.
 */
export function provideSessionRestore(): EnvironmentProviders {
  return provideAppInitializer(async () => {
    const auth = inject(AuthService);

    try {
      await firstValueFrom(auth.restore());
    } catch {
      /*
       * restore() already catches HTTP failures and resolves false, so this is
       * belt-and-braces against anything else — a malformed response, say.
       * Bootstrap must not be blocked by a failed session restore.
       */
    }
  });
}
