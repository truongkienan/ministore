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
   * localStorage, NOT sessionStorage, and under the key TASK-138 reserved.
   * The customer refresh token lives thirty days precisely so a shopper is not
   * asked for a password weekly; sessionStorage dies with the tab and would
   * reduce that to one session.
   */
  it('persists the refresh token under the reserved client key', () => {
    store.writeRefreshToken('a-refresh-token');

    expect(store.readRefreshToken()).toBe('a-refresh-token');
    expect(localStorage.getItem('ministore.client.session')).toContain('a-refresh-token');
    expect(sessionStorage.length).toBe(0);
  });

  /** The dashboard's key must never be touched from here. */
  it('never writes the dashboard’s key', () => {
    store.setAccessToken('t', 900);
    store.writeRefreshToken('r');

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

      expect(store.readRefreshToken()).toBeNull();
    });

    it('survives JSON of the wrong shape', () => {
      localStorage.setItem('ministore.client.session', JSON.stringify({ nope: 1 }));

      expect(store.readRefreshToken()).toBeNull();
    });

    it('rejects an empty token rather than returning it', () => {
      localStorage.setItem('ministore.client.session', JSON.stringify({ refreshToken: '' }));

      expect(store.readRefreshToken()).toBeNull();
    });
  });

  it('clears both halves on sign-out', () => {
    store.setAccessToken('t', 900);
    store.writeRefreshToken('r');

    store.clear();

    expect(store.accessToken()).toBeNull();
    expect(store.readRefreshToken()).toBeNull();
    expect(localStorage.getItem('ministore.client.session')).toBeNull();
  });
});
