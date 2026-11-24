import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ADDRESS } from './api.config';
import { Country, CustomerAddress, NewAddress, Province, Ward } from './address.types';

/**
 * The address hierarchy and the customer's address book — TASK-128, with
 * update, delete and promote-to-default added by TASK-131.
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

  /**
   * Replaces an address — TASK-131.
   *
   * A FULL REPLACE, NOT A PATCH. `AddressRequest` serves create and update
   * alike ("the fields are identical, and two records differing in nothing
   * would only invite them to drift apart"), so every field is validated every
   * time: probed, a PUT with `line1` missing is a 400 `VALIDATION_FAILED` with
   * a `line1` fieldError rather than "leave it as it was".
   */
  update(addressId: string, address: NewAddress): Observable<CustomerAddress> {
    return this.http.put<CustomerAddress>(ADDRESS.myAddress(addressId), address);
  }

  /**
   * Deletes an address — TASK-131.
   *
   * NOT IDEMPOTENT: a second delete of the same id is **404
   * `RESOURCE_NOT_FOUND`** (probed), the same trap the wishlist's remove and
   * move carry (v11.36), so a double-click or a stale tab needs a silent
   * re-read rather than an error.
   *
   * AND DELETING THE DEFAULT PROMOTES ANOTHER ADDRESS — probed: two addresses,
   * delete the default, and the survivor comes back `isDefault: true`. The
   * server does it "rather than leaving the customer with none", and notes that
   * TASK-064 shipped exactly this bug for product images. **So a caller MUST
   * re-read the list instead of removing the row locally**, or the page shows a
   * book with no default while the server has one.
   */
  remove(addressId: string): Observable<void> {
    return this.http.delete<void>(ADDRESS.myAddress(addressId));
  }

  /**
   * Promotes an address to the default — TASK-131.
   *
   * THERE IS NO SET-DEFAULT ENDPOINT. The task description asks for the action
   * and `CustomerAddressController` has four routes: list, create, update,
   * delete. `isDefault` is a field on the request body, "honoured on create and
   * update", so promoting means PUTting the WHOLE address back with the flag
   * set — which is why this takes the address rather than just an id.
   *
   * ONE-WAY ON PURPOSE, AND THE SERVER DECIDES IT. `isDefault: false` on the
   * CURRENT default is deliberately ignored — "the default moves, it does not
   * vanish, so a customer cannot end up with addresses and no default by
   * editing the one they have". Probed: sent `false`, came back `true`. So a
   * TOGGLE would be the wrong control — switching it off would report success
   * and change nothing — and there is no demote operation to offer.
   */
  makeDefault(address: CustomerAddress): Observable<CustomerAddress> {
    return this.update(address.id, {
      recipientName: address.recipientName,
      phone: address.phone,
      line1: address.line1,
      /*
       * PARSED, because `AddressResponse` hands these back as canonical
       * zero-padded STRINGS ("01") while `AddressRequest` declares them
       * Integer. Round-tripping the string works only because Jackson coerces
       * it; sending what the field declares does not rely on that.
       */
      wardCode: Number(address.wardCode),
      provinceCode: Number(address.provinceCode),
      countryCode: address.countryCode,
      isDefault: true,
    });
  }
}
