import { decodeJwtPayload, permissionsIn, usernameIn } from './jwt';
import { tokenWith } from './test-tokens';

/**
 * That the perms claim comes out of a real token — TASK-138.
 *
 * THESE TOKENS HAVE NO VALID SIGNATURE AND THAT IS THE POINT: this code reads
 * payloads, it does not verify them, and a test that fed it only properly
 * signed tokens would imply a check that does not exist. docs/authentication.md
 * holds the real guarantee — the two domains use separate signing key pairs, so
 * a customer token fails verification at a dashboard SERVICE before any claim
 * is examined.
 */
describe('jwt', () => {
  it('reads the claims TokenService puts in an internal access token', () => {
    const token = tokenWith({
      sub: '9f1c2e7a-0000-0000-0000-000000000001',
      username: 'admin',
      roles: ['ADMIN'],
      perms: ['order:read', 'product:read'],
      typ: 'access',
      exp: 1790000900,
    });

    expect(decodeJwtPayload(token)).toEqual({
      sub: '9f1c2e7a-0000-0000-0000-000000000001',
      username: 'admin',
      roles: ['ADMIN'],
      perms: ['order:read', 'product:read'],
      typ: 'access',
      exp: 1790000900,
    });
  });

  it('extracts the permission codes', () => {
    const token = tokenWith({ perms: ['inventory:read', 'inventory:update'] });

    expect(permissionsIn(token)).toEqual(['inventory:read', 'inventory:update']);
  });

  /**
   * EMPTY IS A REAL ANSWER, NOT A FAILURE, and this is the token every
   * bootstrap administrator holds at their first login.
   * TokenService.issuePasswordChangeToken mints it with no roles and no perms
   * by design. A caller that read empty as "something went wrong" would misread
   * the one flow it is most likely to meet.
   */
  it('returns an empty array for a password-change token', () => {
    const token = tokenWith({ username: 'admin', typ: 'password_change', exp: 1790000300 });

    expect(permissionsIn(token)).toEqual([]);
  });

  it('extracts the username', () => {
    expect(usernameIn(tokenWith({ username: 'catalog.manager' }))).toBe('catalog.manager');
    expect(usernameIn(tokenWith({ sub: 'no-username-here' }))).toBeNull();
  });

  /**
   * A non-ASCII claim must survive.
   *
   * atob yields one byte per character, so without reassembling the bytes as
   * UTF-8 a name with an accent comes back mojibake — and the dashboard is for
   * a Vietnamese store, where that is the common case rather than the exotic
   * one.
   *
   * THE FIRST VERSION OF THIS TEST COULD NOT RUN: its token builder called
   * btoa() on the JSON string directly, and btoa accepts Latin-1 only, so it
   * threw InvalidCharacterError before reaching the assertion. The helper was
   * wrong, not the decoder — see test-tokens.ts.
   */
  it('decodes a payload containing non-ASCII characters', () => {
    const token = tokenWith({ username: 'nguyễn.quản.trị' });

    expect(usernameIn(token)).toBe('nguyễn.quản.trị');
  });

  /**
   * Malformed input returns null rather than throwing, for the same reason
   * SessionStore tolerates a corrupt value: a bad token should sign the user
   * out, not break the application until they clear their storage.
   */
  it('returns null for anything that is not a readable JWT', () => {
    expect(decodeJwtPayload('')).toBeNull();
    expect(decodeJwtPayload('one-segment-only')).toBeNull();
    expect(decodeJwtPayload('two.segments')).toBeNull();
    expect(decodeJwtPayload('header.!!!not-base64!!!.signature')).toBeNull();
    expect(decodeJwtPayload(`header.${btoa('"a string, not an object"')}.signature`)).toBeNull();
  });

  it('returns no permissions when the claim is the wrong shape', () => {
    expect(permissionsIn(tokenWith({ perms: 'order:read' }))).toEqual([]);
    expect(permissionsIn(tokenWith({ perms: [1, 2, 3] }))).toEqual([]);
    expect(permissionsIn(tokenWith({}))).toEqual([]);
    expect(permissionsIn('garbage')).toEqual([]);
  });

  /** Mixed arrays keep the strings and drop the rest rather than failing. */
  it('keeps only the string entries of a mixed perms claim', () => {
    expect(permissionsIn(tokenWith({ perms: ['order:read', 7, null, 'product:read'] }))).toEqual([
      'order:read',
      'product:read',
    ]);
  });
});
