/**
 * READS a JWT payload. Does NOT verify it — and nothing here could.
 *
 * Verification needs the internal issuer's public key and a signature check,
 * and neither belongs in a browser: this code and the token both sit on the
 * user's machine and are the user's to edit. docs/authentication.md:32 holds
 * the real guarantee — the two account domains sign with SEPARATE KEY PAIRS,
 * so a customer token presented to a dashboard service fails signature
 * verification before any claim is examined. "The separation is enforced by
 * cryptography rather than by remembering to write an `if`."
 *
 * SO WHAT THIS RETURNS DECIDES WHAT THE NAVIGATION SHOWS, AND NOTHING ELSE.
 * Every endpoint behind every route re-checks the permission it requires,
 * server-side, against a token it verified itself. Editing this payload by hand
 * buys menu items that 403 when clicked.
 *
 * TASK-138, replacing placeholder-permissions.ts as PermissionService's source.
 */

/** The claims TASK-043's TokenService puts in an internal access token. */
export interface InternalTokenClaims {
  readonly sub: string;
  readonly username: string;
  readonly roles: readonly string[];
  readonly perms: readonly string[];
  readonly typ: string;
  readonly exp: number;
}

/**
 * Decodes the payload segment, or null if the token is not a readable JWT.
 *
 * Returns null rather than throwing, for the same reason SessionStore.read
 * does: a corrupt token should sign the user out, not break the application
 * until they clear their browser storage.
 */
export function decodeJwtPayload(token: string): Record<string, unknown> | null {
  const segments = token.split('.');
  if (segments.length !== 3) {
    return null;
  }

  try {
    // base64url, not base64: '-' and '_' replace '+' and '/', and the padding
    // is stripped. atob rejects both, so put them back before decoding.
    const base64 = segments[1].replace(/-/g, '+').replace(/_/g, '/');
    const padded = base64.padEnd(base64.length + ((4 - (base64.length % 4)) % 4), '=');

    // atob yields one byte per character, so a non-ASCII claim — a full name
    // with an accent, say — arrives mojibake unless the bytes are reassembled
    // as UTF-8 first.
    const json = new TextDecoder().decode(
      Uint8Array.from(atob(padded), (character) => character.charCodeAt(0)),
    );

    const parsed = JSON.parse(json) as unknown;
    return typeof parsed === 'object' && parsed !== null
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/**
 * The permission codes in a token, or an empty array if there are none.
 *
 * EMPTY IS A REAL ANSWER, not only a failure: the password-change token
 * TokenService.issuePasswordChangeToken mints carries no roles and no perms by
 * design, and that is the token every bootstrap administrator holds at their
 * first login. A caller that treats an empty array as "something went wrong"
 * will misread the one flow it is most likely to meet.
 */
export function permissionsIn(token: string): readonly string[] {
  const payload = decodeJwtPayload(token);
  const perms = payload?.['perms'];

  if (!Array.isArray(perms)) {
    return [];
  }

  return perms.filter((entry): entry is string => typeof entry === 'string');
}

/** The username claim, for the topnav. Null when absent. */
export function usernameIn(token: string): string | null {
  const username = decodeJwtPayload(token)?.['username'];
  return typeof username === 'string' ? username : null;
}
