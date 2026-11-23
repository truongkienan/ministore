import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ADDRESS } from './api.config';
import { Country, CustomerAddress, NewAddress, Province, Ward } from './address.types';

/**
 * The address hierarchy and the customer's address book — TASK-128.
 *
 * THE CASCADE IS THREE DEEP, NOT FOUR: country → province → ward. The district
 * tier was abolished by Vietnam's 2025 reform and dropped in address-service's
 * V2 (v7.2), so the task description's fourth dropdown has no endpoint behind
 * it and no table to read.
 *
 * IT IS NEARLY EMPTY IN DEVELOPMENT, and that is recorded rather than
 * surprising. TASK-054's own status says the endpoints were "verified against
 * an empty hierarchy; the populated-dropdown half needs TASK-053", and
 * TASK-053's Stages B and C are still blocked on the published CSVs. Probed
 * today: one country, two provinces, and wards whose `type` is literally
 * "DEV-FIXTURE" with codes v9.6 records as INVENTED.
 */
@Injectable({ providedIn: 'root' })
export class AddressService {
  private readonly http = inject(HttpClient);

  countries(): Observable<readonly Country[]> {
    return this.http.get<readonly Country[]>(ADDRESS.countries);
  }

  provinces(countryCode: string): Observable<readonly Province[]> {
    return this.http.get<readonly Province[]>(ADDRESS.provinces(countryCode));
  }

  wards(provinceCode: string): Observable<readonly Ward[]> {
    return this.http.get<readonly Ward[]>(ADDRESS.wards(provinceCode));
  }

  myAddresses(): Observable<readonly CustomerAddress[]> {
    return this.http.get<readonly CustomerAddress[]>(ADDRESS.myAddresses);
  }

  /**
   * Saves a new address and returns it with the names resolved.
   *
   * THE CODES GO OUT AS NUMBERS. `AddressRequest` declares them Integer, and
   * the list endpoints hand out canonical zero-padded STRINGS ("01"), so they
   * are parsed on the way. The request accepts either form — "Jackson coerces
   * '00001' to 1" — but sending what the field declares avoids relying on
   * that.
   *
   * THE FIRST ADDRESS BECOMES THE DEFAULT WHATEVER THIS SAYS, and `false` on
   * the current default is ignored: the database enforces
   * `UNIQUE (customer_id) WHERE is_default`, "a partial index permitting zero
   * and forbidding two", and a customer with addresses and no default is a
   * checkout dead end (v7.2).
   */
  create(address: NewAddress): Observable<CustomerAddress> {
    return this.http.post<CustomerAddress>(ADDRESS.myAddresses, address);
  }
}
