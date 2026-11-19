import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';

/**
 * One audit entry — internal-identity-service's AuditLogResponse.
 *
 * `beforeState` and `afterState` are the JSONB snapshots the write path
 * records. They are free-form by design: each action decides what is worth
 * capturing, so nothing here can type them beyond "an object".
 */
export interface AuditEntry {
  readonly id: string;
  readonly actorId: string | null;
  readonly actorUsername: string | null;
  readonly action: string;

  /** The TARGET's type — `Role`, `InternalUser`, and so on. */
  readonly resourceType: string;

  readonly resourceId: string | null;
  readonly beforeState: Record<string, unknown> | null;
  readonly afterState: Record<string, unknown> | null;
  readonly ipAddress: string | null;
  readonly userAgent: string | null;
  readonly createdAt: string;
}

/**
 * AuditLogPage — and its field names differ from every other paged response
 * in this project.
 *
 * `items` and `totalItems` rather than `content` and `totalElements`: this
 * endpoint predates `common`'s PageResponse and declares its own record. Worth
 * a separate interface rather than reusing `Page<T>`, because a shape that is
 * ALMOST the same is the kind that silently reads undefined — `page.content`
 * on this response is simply absent, and an empty table is what you would see.
 */
export interface AuditPage {
  readonly items: readonly AuditEntry[];
  readonly page: number;
  readonly size: number;
  readonly totalItems: number;
  readonly totalPages: number;
}

export interface AuditSearch {
  readonly actor?: string;
  readonly action?: string;

  /** The target's type. Named as the API names it. */
  readonly resourceType?: string;

  readonly from?: string;
  readonly to?: string;
  readonly page?: number;
  readonly size?: number;
}

const AUDIT = `${API_BASE_URL}/api/v1/internal/audit-logs`;

/**
 * The audit log — TASK-145.
 *
 * SERVER-SIDE SEARCH, like the orders page and for the same reason: the log
 * grows without bound, so `DataTable`'s client-side filter would be filtering
 * whichever page happened to be loaded.
 *
 * BLANK PARAMETERS ARE OMITTED rather than sent empty — the server's
 * `blankToNull` would tolerate them, but sending `actor=` on every search makes
 * the request say something it does not mean, and the one place that tolerance
 * exists is easy to lose.
 */
@Injectable({ providedIn: 'root' })
export class AuditService {
  private readonly http = inject(HttpClient);

  search(criteria: AuditSearch = {}): Observable<AuditPage> {
    let params = new HttpParams().set('page', criteria.page ?? 0).set('size', criteria.size ?? 50);

    if (criteria.actor) {
      params = params.set('actor', criteria.actor);
    }
    if (criteria.action) {
      params = params.set('action', criteria.action);
    }
    if (criteria.resourceType) {
      params = params.set('resourceType', criteria.resourceType);
    }
    if (criteria.from) {
      // The endpoint takes an Instant with ISO.DATE_TIME, so a date input's
      // yyyy-MM-dd needs the time and zone appended.
      params = params.set('from', `${criteria.from}T00:00:00Z`);
    }
    if (criteria.to) {
      // End of the chosen day, so "to 19 November" includes the 19th. The
      // query compares createdAt < :to, so this is deliberately the last
      // second rather than midnight of the next day.
      params = params.set('to', `${criteria.to}T23:59:59Z`);
    }

    return this.http.get<AuditPage>(AUDIT, { params });
  }
}
