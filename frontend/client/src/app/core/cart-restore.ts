import { EnvironmentProviders, inject, provideAppInitializer } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { CartService } from './cart.service';
import { SessionStore } from './session.store';

/**
 * Populates the header badge before the first render — TASK-126.
 *
 * THIS IS HALF OF "survive a page reload", AND THE HALF THAT DID NOT WORK.
 * The cart itself already survives: a guest's lives in Redis under the token
 * in localStorage, and a signed-in shopper's is keyed by their subject. What
 * did NOT survive is the badge — `CartService.latest` is an in-memory signal,
 * so after F5 the header read "[0]" over a cart with six items in it. Nothing
 * errored; the number was just wrong until something happened to call load().
 *
 * NOT AWAITED, UNLIKE THE SESSION RESTORE, and the difference is deliberate.
 * TASK-122's session restore returns its promise because requests that go out
 * before it finishes would be unauthenticated and silently return anonymous
 * content. Nothing here depends on the cart: the badge is a number in a
 * corner, and blocking first paint on it would trade a visible shop for a
 * correct ornament. It arrives a tick later and the signal updates the badge
 * when it does.
 *
 * IT RUNS AFTER THE SESSION RESTORE because app.config.ts lists it second, and
 * that ordering matters: a signed-in shopper's cart needs the access token
 * authInterceptor attaches, and TASK-122's initializer is what puts it in
 * memory. Reversed, the request would go out unauthenticated and load the
 * GUEST cart — which for a shopper with both is the wrong one, and wrong
 * quietly.
 *
 * FAILURE IS SWALLOWED. A cart that will not load is not a reason to refuse to
 * start a shop; the badge stays at zero and the cart page reports it properly
 * when the shopper actually goes there.
 */
export function provideCartRestore(): EnvironmentProviders {
  return provideAppInitializer(() => {
    const cart = inject(CartService);
    const session = inject(SessionStore);

    /*
     * NOTHING TO RESTORE, SO NOTHING IS ASKED — and this condition was added
     * because the test suite noticed the cost. A first-time visitor has
     * neither a guest token nor a session, so there is no cart in existence
     * anywhere and `load()` can only return an empty one. That is a wasted
     * round trip on the cold start of every such visit, which is most of them.
     *
     * The server survives it either way — "a guest with no token gets an empty
     * cart and NO token. Minting on a read would hand one to every crawler" —
     * but being harmless is not the same as being worth doing.
     */
    if (cart.guestToken() === null && !session.isSignedIn()) {
      return;
    }

    void firstValueFrom(cart.load()).catch(() => undefined);
  });
}
