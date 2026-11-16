import { TestBed } from '@angular/core/testing';
import { CLIENT_SESSION_KEY, DashboardSession, SessionStore } from './session.store';

/**
 * That the dashboard session lives under its own key and nowhere else —
 * TASK-138, and this is the task's third clause made checkable.
 *
 * WHAT THESE CANNOT SHOW is the scenario the clause guards against. The two
 * apps share an origin only in production, behind one NGINX hostname; in
 * development they sit on ports 4200 and 4201 and their storage is separate
 * whatever either of them is called. So there is no test here that two apps
 * coexist — what is testable is that this one writes ONE specific key and
 * leaves everything else untouched, which is the part a later change could
 * break without anyone noticing.
 */
describe('SessionStore', () => {
  let store: SessionStore;

  const session: DashboardSession = {
    accessToken: 'header.payload.signature',
    refreshToken: 'refresh-abc',
    expiresAt: Date.now() + 900_000,
    mustChangePassword: false,
  };

  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    store = TestBed.inject(SessionStore);
  });

  afterEach(() => {
    sessionStorage.clear();
    localStorage.clear();
  });

  it('round-trips a session', () => {
    store.write(session);
    expect(store.read()).toEqual(session);
  });

  /**
   * THE ASSERTION THE TASK ASKS FOR. Writing a second key, or renaming this
   * one to something the client app might also pick, is the regression.
   */
  it('writes exactly one key, and it is the dashboard key', () => {
    store.write(session);

    expect(sessionStorage.length).toBe(1);
    expect(sessionStorage.key(0)).toBe('ministore.dashboard.session');
  });

  /** The counterpart name is reserved, not used. Nothing here may write it. */
  it('never touches the key reserved for the client app', () => {
    store.write(session);

    expect(sessionStorage.getItem(CLIENT_SESSION_KEY)).toBeNull();
    expect(localStorage.getItem(CLIENT_SESSION_KEY)).toBeNull();
  });

  /**
   * sessionStorage, not localStorage — the choice recorded in the file.
   * Asserting the store it does NOT use is what catches a one-word change.
   */
  it('keeps nothing in localStorage', () => {
    store.write(session);

    expect(localStorage.length).toBe(0);
  });

  it('reads null when signed out', () => {
    expect(store.read()).toBeNull();
    expect(store.isValid()).toBe(false);
  });

  it('clears the session', () => {
    store.write(session);
    store.clear();

    expect(store.read()).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  /**
   * A malformed stored value must sign the user out, not break the app.
   *
   * The alternative is an application that cannot start until the user clears
   * their browser storage by hand — and they have no way to know that is what
   * is wrong.
   */
  it('treats an unparseable stored value as signed out', () => {
    sessionStorage.setItem('ministore.dashboard.session', 'not json at all');

    expect(store.read()).toBeNull();
  });

  it('treats a stored value missing its token as signed out', () => {
    sessionStorage.setItem('ministore.dashboard.session', JSON.stringify({ expiresAt: 1 }));

    expect(store.read()).toBeNull();
  });

  it('reports an expired session as invalid while still reading it', () => {
    store.write({ ...session, expiresAt: Date.now() - 1_000 });

    // read() still returns it: AuthService.restore needs to see the expiry to
    // decide to clear it. isValid is what callers ask before trusting it.
    expect(store.read()).not.toBeNull();
    expect(store.isValid()).toBe(false);
  });

  it('preserves the null refresh token of a password-change session', () => {
    store.write({ ...session, refreshToken: null, mustChangePassword: true });

    const read = store.read();
    expect(read?.refreshToken).toBeNull();
    expect(read?.mustChangePassword).toBe(true);
  });
});
