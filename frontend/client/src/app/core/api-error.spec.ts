import { HttpErrorResponse } from '@angular/common/http';
import {
  SESSION_OVER,
  UNEXPECTED,
  UNREACHABLE,
  codeFor,
  fieldErrorsFor,
  messageFor,
} from './api-error';

/**
 * The error mapping — TASK-122.
 *
 * EVERY SHAPE HERE WAS PROBED AGAINST THE RUNNING STACK rather than inferred
 * from the Java record, and two of them changed the code. The bodies below are
 * copied from the actual responses, correlation ids and all.
 */
describe('messageFor', () => {
  function errorWith(status: number, body: unknown): HttpErrorResponse {
    return new HttpErrorResponse({ status, error: body, url: 'http://localhost:8090/api/v1/x' });
  }

  /**
   * PROBED: GET /api/v1/auth/customers/login with no password.
   * The envelope arrives complete, with fieldErrors present.
   */
  it('shows the server’s own sentence for a validation failure', () => {
    const body = {
      timestamp: '2026-11-22T08:54:42.677955400Z',
      status: 400,
      code: 'VALIDATION_FAILED',
      message: 'One or more fields are invalid.',
      path: '/api/v1/auth/customers/login',
      correlationId: '44041909-d56d-46ee-baf9-6e9a0fcd31f9',
      fieldErrors: [{ field: 'password', message: 'Password is required' }],
    };

    expect(messageFor(errorWith(400, body))).toBe('One or more fields are invalid.');
    expect(codeFor(errorWith(400, body))).toBe('VALIDATION_FAILED');
    expect(fieldErrorsFor(errorWith(400, body))).toEqual({ password: 'Password is required' });
  });

  /**
   * PROBED: wrong credentials. An APPLICATION 401 — it carries the envelope,
   * and its own message must win over the generic session notice, because
   * "your session has ended" is wrong advice for a mistyped password.
   */
  it('keeps the credentials message on an application 401', () => {
    const body = {
      status: 401,
      code: 'INVALID_CREDENTIALS',
      message: 'Email or password is incorrect.',
      path: '/api/v1/auth/customers/login',
    };

    expect(messageFor(errorWith(401, body))).toBe('Email or password is incorrect.');
    expect(codeFor(errorWith(401, body))).toBe('INVALID_CREDENTIALS');
  });

  /**
   * PROBED AND IT CHANGED THE CODE: GET /api/v1/customers/me with no token
   * returns 401 with a ZERO-BYTE BODY — headers only, plus WWW-Authenticate.
   * Confirmed on /api/v1/orders/me too, so it is Spring Security's
   * resource-server behaviour rather than one service's quirk.
   *
   * Without this case the shopper is told "Something went wrong. Please try
   * again." — advice that cannot work, since retrying with the same dead token
   * fails identically.
   */
  it('recognises the bodiless 401 that an expired token produces', () => {
    expect(messageFor(errorWith(401, null))).toBe(SESSION_OVER);
    expect(messageFor(errorWith(401, ''))).toBe(SESSION_OVER);
  });

  /**
   * THE COMMONEST FAILURE IN DEVELOPMENT, and the one that renders the literal
   * string "undefined" if unhandled: `error.error` is a ProgressEvent, not an
   * envelope, so reading `.message` off it yields undefined.
   */
  it('explains a network or CORS failure rather than reading its body', () => {
    const offline = new HttpErrorResponse({
      status: 0,
      error: new ProgressEvent('error'),
      url: 'http://localhost:8090/api/v1/x',
    });

    expect(messageFor(offline)).toBe(UNREACHABLE);
  });

  /**
   * A proxy's 502 page or the gateway answering with HTML arrives as a STRING.
   * `(body as ApiError).message` on a string is undefined.
   */
  it('falls back for a body that is not the envelope', () => {
    expect(messageFor(errorWith(502, '<html>Bad Gateway</html>'))).toBe(UNEXPECTED);
    expect(messageFor(errorWith(500, { nope: true }))).toBe(UNEXPECTED);
    expect(messageFor(errorWith(500, { message: '   ' }))).toBe(UNEXPECTED);
  });

  /** PROBED: an unrouted path at the gateway. */
  it('shows the gateway’s own 404 sentence', () => {
    const body = {
      status: 404,
      code: 'ENDPOINT_NOT_FOUND',
      message: 'No endpoint matches that path.',
      path: '/api/v1/nope',
    };

    expect(messageFor(errorWith(404, body))).toBe('No endpoint matches that path.');
  });
});

/**
 * THE TRAP IN `common`'s ErrorResponse: it is annotated
 * @JsonInclude(NON_NULL), so `fieldErrors` is ABSENT rather than [] whenever
 * there are none. Probed and confirmed — the INVALID_CREDENTIALS body above
 * has no such key. Code reading `body.fieldErrors.length` throws on every
 * ordinary error, and the thrown error replaces the message the shopper was
 * meant to see.
 */
describe('fieldErrorsFor', () => {
  function errorWith(body: unknown): HttpErrorResponse {
    return new HttpErrorResponse({ status: 400, error: body });
  }

  it('returns an empty map when the key is absent', () => {
    expect(fieldErrorsFor(errorWith({ status: 401, code: 'X', message: 'Y' }))).toEqual({});
  });

  it('returns an empty map for a bodiless response', () => {
    expect(fieldErrorsFor(errorWith(null))).toEqual({});
    expect(fieldErrorsFor(errorWith('text'))).toEqual({});
  });

  it('keys several errors by field', () => {
    const body = {
      fieldErrors: [
        { field: 'email', message: 'Email must be a valid address' },
        { field: 'fullName', message: 'Full name is required' },
      ],
    };

    expect(fieldErrorsFor(errorWith(body))).toEqual({
      email: 'Email must be a valid address',
      fullName: 'Full name is required',
    });
  });

  it('ignores malformed entries rather than throwing', () => {
    const body = { fieldErrors: [{ field: 'email' }, { message: 'orphan' }, null] };

    expect(fieldErrorsFor(errorWith(body))).toEqual({});
  });
});

describe('codeFor', () => {
  it('is null when there is no envelope', () => {
    expect(codeFor(new HttpErrorResponse({ status: 401, error: null }))).toBeNull();
    expect(codeFor(new HttpErrorResponse({ status: 502, error: 'html' }))).toBeNull();
  });
});
