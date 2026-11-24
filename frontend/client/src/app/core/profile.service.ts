import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { PROFILE } from './api.config';
import { CustomerProfile, ProfileUpdate } from './profile.types';
import { codeFor } from './api-error';

/**
 * The customer's own profile — TASK-131.
 *
 * THE PROFILE ROW IS CREATED ASYNCHRONOUSLY AND THAT IS VISIBLE TO A SHOPPER.
 * TASK-081 consumes `CustomerRegistered` off Kafka to create it, and its own
 * description calls that "one clear example of eventual consistency and why it
 * is acceptable here". Probed today: **404 at t=1.58s after registration, 200
 * at t=2.05s.** So a shopper who registers and goes straight to their account
 * can arrive before their profile exists.
 *
 * WHICH MAKES THIS THE ONE RETRYABLE 404 IN THE CLIENT. Everywhere else a 404
 * means gone — a deleted address, a missing product. Here it means *not yet*,
 * and the remedy is to wait rather than to apologise. `isNotReady` names that
 * distinction so a page cannot accidentally treat it as "you have no account",
 * which is the worst possible thing to tell someone who just made one.
 */
@Injectable({ providedIn: 'root' })
export class ProfileService {
  private readonly http = inject(HttpClient);

  mine(): Observable<CustomerProfile> {
    return this.http.get<CustomerProfile>(PROFILE.me);
  }

  /**
   * A FULL REPLACE. Every field goes every time, because `UpdateProfileRequest`
   * validates the whole record: a missing `fullName` is a 400, not "unchanged".
   *
   * THE REQUEST CARRIES NO ID AND NO EMAIL. The id comes from the token, and
   * the email is not an updatable field at all — so there is nothing in this
   * body that could say whose profile to write.
   */
  update(profile: ProfileUpdate): Observable<CustomerProfile> {
    return this.http.put<CustomerProfile>(PROFILE.me, profile);
  }

  /**
   * Whether a failure is the Kafka window rather than a real absence.
   *
   * THERE IS NO WAY TO TELL THEM APART FROM THE RESPONSE, and that is why this
   * is a named helper rather than an inline check: the server sends the same
   * `RESOURCE_NOT_FOUND` for "the consumer has not caught up" as it would for
   * "no such row", because from its side those are one state. The client's
   * grounds for reading it as the former is that **the caller holds a valid
   * token**, which customer-auth-service only issues for an account that
   * exists — so the row is coming.
   */
  isNotReady(error: unknown): boolean {
    return (
      error instanceof HttpErrorResponse &&
      error.status === 404 &&
      codeFor(error) === 'RESOURCE_NOT_FOUND'
    );
  }
}
