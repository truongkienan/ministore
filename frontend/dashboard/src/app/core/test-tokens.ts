/**
 * Builds JWTs for tests — TASK-138.
 *
 * NO SIGNATURE, DELIBERATELY. The code under test reads payloads and does not
 * verify them, so feeding it only properly signed tokens would imply a check
 * that does not exist. docs/authentication.md holds the real guarantee: the two
 * account domains sign with separate key pairs, so a customer token fails
 * verification at a dashboard SERVICE before any claim is examined.
 *
 * THE UTF-8 STEP IS NOT OPTIONAL, and the first version of this helper left it
 * out. btoa() accepts Latin-1 only, so btoa(JSON.stringify({username:
 * 'nguyễn'})) throws InvalidCharacterError — the test for non-ASCII claims
 * could not even construct its own input. Encoding to bytes first is also what
 * a real server does, which is why decodeJwtPayload has to reverse it.
 */
export function tokenWith(payload: Record<string, unknown>): string {
  const bytes = new TextEncoder().encode(JSON.stringify(payload));
  const latin1 = Array.from(bytes, (byte) => String.fromCharCode(byte)).join('');

  const base64url = btoa(latin1)
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '');

  return `eyJhbGciOiJSUzI1NiJ9.${base64url}.not-a-real-signature`;
}

/** An ADMIN token: every permission the navigation knows about. */
export const ADMIN_TOKEN = tokenWith({
  sub: '9f1c2e7a-0000-0000-0000-000000000001',
  username: 'admin',
  roles: ['ADMIN'],
  perms: ['order:read', 'product:read', 'inventory:read', 'customer:read'],
  typ: 'access',
});

/**
 * A CATALOG_MANAGER token: product and inventory reads, nothing else.
 *
 * The same role TASK-137's deleted placeholder used, and for the same reason —
 * an admin holds everything, so a test using one cannot tell a working
 * permission filter from an absent one.
 */
export const CATALOG_TOKEN = tokenWith({
  username: 'catalog.manager',
  roles: ['CATALOG_MANAGER'],
  perms: ['product:read', 'inventory:read'],
  typ: 'access',
});

/**
 * The token every bootstrap administrator holds at their first login.
 *
 * No roles, no perms, typ password_change — exactly what
 * TokenService.issuePasswordChangeToken mints.
 */
export const CHANGE_TOKEN = tokenWith({ username: 'admin', typ: 'password_change' });
