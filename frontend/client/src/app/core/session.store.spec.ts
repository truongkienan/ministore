import { TestBed } from '@angular/core/testing';
import { SessionStore } from './session.store';

/**
 * The storage split — TASK-122.
 *
 * docs/authentication.md requires the access token to be held in memory only.
 * These tests are what make that checkable rather than asserted in a comment,
 * and the first one is the whole point of the file: the access token must not
 * appear anywhere in either web store, under any key.
 */
describe('SessionStore', () => {
  let store: SessionStore;

  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();
    TestBed.configureTestingModule({});
    store = TestBed.inject(SessionStore);
  });

  afterEach(() => {
    localStorage.clear();
    sessionStorage.clear();
  });

  /**
   * THE ASSERTION docs/authentication.md:124 ASKS FOR. Scanning every key in
   * both stores rather than checking one expected key: the requirement is that
   * the token is nowhere, not that it is absent from the place we remembered
   * to look.
   */
  it('holds the access token in memory and in neither web store', () => {
    store.setAccessToken('secret-access-token', 900);

    expect(store.accessToken()).toBe('secret-access-token');

    for (const web of [localStorage, sessionStorage]) {
      for (let i = 0; i < web.length; i += 1) {
        expect(web.getItem(web.key(i)!)).not.toContain('secret-access-token');
      }
    }
  });

  /**
   * THE STORE HOLDS NO REFRESH TOKEN AT ALL ANY MORE — TASK-209, and this test
   * is the inversion of the one it replaces.
   *
   * It used to assert that `localStorage` CONTAINED the token, under the key
   * TASK-138 reserved, with a comment explaining why thirty days ruled out
   * `sessionStorage`. All of that reasoning was about where to keep a
   * credential the client should never have had: the token is now an HttpOnly
   * cookie, so the question is settled rather than answered.
   *
   * What remains under the key is the literal string `true` — a hint that a
   * session existed, which `restore()` uses to avoid posting /refresh for every
   * anonymous visitor. Asserted as an EXACT value, so a future change that puts
   * anything token-shaped back under this key fails here.
   */
  it('stores a session hint and no credential', () => {
    store.setAccessToken('an-access-token', 900);
    store.rememberSession();

    expect(store.hasSession()).toBe(true);

    const stored = localStorage.getItem('ministore.client.session');
    expect(stored).toBe('true');
    expect(stored).not.toContain('an-access-token');

    // The access token is in memory only, which never changed.
    expect(sessionStorage.length).toBe(0);
  });

  /**
   * AN UPGRADING SHOPPER ARRIVES WITH THE OLD JSON UNDER THIS KEY, and must not
   * be treated as signed in on the strength of a token nothing can use any
   * more — the server reads the cookie now, and there is no cookie.
   *
   * `hasSession()` compares with `=== 'true'`, so the stale object reads as no
   * session: one sign-in, and the value is overwritten. A truthiness check
   * would have returned true here and sent them into a refresh that cannot
   * succeed.
   */
  it('treats a leftover refresh-token object as no session', () => {
    localStorage.setItem(
      'ministore.client.session',
      JSON.stringify({ refreshToken: 'a-token-from-before-task-209' }),
    );

    expect(store.hasSession()).toBe(false);
  });

  /** The dashboard's key must never be touched from here. */
  it('never writes the dashboard’s key', () => {
    store.setAccessToken('t', 900);
    store.rememberSession();

    expect(localStorage.getItem('ministore.dashboard.session')).toBeNull();
    expect(sessionStorage.getItem('ministore.dashboard.session')).toBeNull();
  });

  describe('isSignedIn', () => {
    it('is false with no token', () => {
      expect(store.isSignedIn()).toBe(false);
    });

    it('is true while the token is live', () => {
      store.setAccessToken('t', 900);
      expect(store.isSignedIn()).toBe(true);
    });

    /**
     * EXPIRY, NOT MERE PRESENCE. A token held past its fifteen minutes is not
     * a session: treating it as one means every request 401s while the page
     * still claims the shopper is signed in.
     */
    it('is false once the token has expired', () => {
      store.setAccessToken('t', -1);
      expect(store.isSignedIn()).toBe(false);
    });
  });

  describe('reading a damaged stored value', () => {
    /**
     * Treated as signed out rather than thrown. The alternative is an
     * application that cannot start until the shopper clears their own browser
     * storage, which they have no way of knowing to do.
     */
    it('survives a value that is not JSON', () => {
      localStorage.setItem('ministore.client.session', 'not json at all');

      expect(store.hasSession()).toBe(false);
    });

    it('survives JSON of the wrong shape', () => {
      localStorage.setItem('ministore.client.session', JSON.stringify({ nope: 1 }));

      expect(store.hasSession()).toBe(false);
    });

    it('rejects an empty token rather than returning it', () => {
      localStorage.setItem('ministore.client.session', JSON.stringify({ refreshToken: '' }));

      expect(store.hasSession()).toBe(false);
    });
  });

  it('clears both halves on sign-out', () => {
    store.setAccessToken('t', 900);
    store.rememberSession();

    store.clear();

    expect(store.accessToken()).toBeNull();
    expect(store.hasSession()).toBe(false);
    expect(localStorage.getItem('ministore.client.session')).toBeNull();
  });
});
