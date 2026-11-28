import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { AddressService } from '../core/address.service';
import { ProfileService } from '../core/profile.service';
import { Country, CustomerAddress, Province, Ward } from '../core/address.types';
import { CustomerProfile, GENDERS, Gender } from '../core/profile.types';
import { UNEXPECTED, messageFor } from '../core/api-error';
import { applyServerError, controlMessage } from '../core/form-errors';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * Profile and address book — TASK-131.
 *
 * THE TEMPLATE HAS NO ACCOUNT PAGE, so this is assembled from the vocabulary
 * the earlier pages proved: `.ftco-section`, the checkout form controls, and
 * the `.cart-detail` panel. Same situation as TASK-130's order pages.
 *
 * =========================================================================
 * THERE IS NO SET-DEFAULT ENDPOINT, AND NO WAY TO UNSET ONE.
 * =========================================================================
 * `CustomerAddressController` has four routes — list, create, update, delete.
 * The task description asks for "set-default" as if it were a fifth; it is
 * `isDefault: true` on the full PUT body, which is why promoting sends the
 * whole address back.
 *
 * And it is ONE-WAY. `isDefault: false` on the CURRENT default is deliberately
 * ignored by the server — "the default moves, it does not vanish" — so a
 * checkbox or toggle here would be a control that reports success and changes
 * nothing. Probed: sent false, came back true. The page therefore offers
 * "Make default" on the others and a plain badge on the current one.
 *
 * =========================================================================
 * THE PROFILE ROW ARRIVES BY KAFKA, AND A SHOPPER CAN OUTRUN IT.
 * =========================================================================
 * TASK-081 creates it from `CustomerRegistered`. Probed: **404 at t=1.58s
 * after registration, 200 at t=2.05s** — and in that window `POST
 * /me/addresses` ALSO 404s with "Customer profile not found", while
 * `GET /me/addresses` happily answers `200 []`. So the window is not confined
 * to the profile endpoint, and both affected calls read the 404 as "not ready"
 * with a retry rather than as "you have no account", which would be the worst
 * thing to tell someone who has just made one.
 *
 * =========================================================================
 * DELETING THE DEFAULT PROMOTES ANOTHER, SO THE LIST IS RE-READ.
 * =========================================================================
 * Probed: two addresses, delete the default, and the survivor comes back
 * `isDefault: true`. Removing the row locally would leave a book with no
 * default while the server has one. The server notes TASK-064 shipped exactly
 * that bug for product images.
 *
 * A SECOND DELETE IS A 404, NOT A NO-OP — the same non-idempotence the
 * wishlist carries (v11.36) — so a double-click re-reads silently instead of
 * reporting a failure for work already done.
 */
@Component({
  selector: 'app-account-page',
  imports: [ReactiveFormsModule, RouterLink, ScrollReveal],
  templateUrl: './account-page.html',
})
export class AccountPage {
  private readonly fb = inject(FormBuilder);
  private readonly profiles = inject(ProfileService);
  private readonly addresses = inject(AddressService);

  protected readonly genders = GENDERS;

  protected readonly profile = signal<CustomerProfile | null>(null);
  protected readonly profileNotReady = signal(false);
  protected readonly profileError = signal<string | null>(null);
  protected readonly editingProfile = signal(false);
  protected readonly savingProfile = signal(false);
  protected readonly profileSaved = signal(false);

  protected readonly saved = signal<readonly CustomerAddress[]>([]);
  protected readonly addressError = signal<string | null>(null);
  protected readonly addressBusyId = signal<string | null>(null);
  protected readonly savingAddress = signal(false);

  /** null = the form is closed; '' = adding; an id = editing that one. */
  protected readonly addressFormFor = signal<string | null>(null);

  protected readonly countries = signal<readonly Country[]>([]);
  protected readonly provinces = signal<readonly Province[]>([]);
  protected readonly wards = signal<readonly Ward[]>([]);

  /** "Nothing to show yet" — not "an operation is in flight" (v11.35). */
  protected readonly loading = signal(true);

  protected readonly profileForm = this.fb.nonNullable.group({
    fullName: ['', [Validators.required, Validators.maxLength(150)]],
    /*
     * THE PATTERN ALLOWS EMPTY, which `AddressRequest`'s does not. The server's
     * own regex carries an explicit `|^$` branch here because "an empty phone
     * or avatar from a form means 'cleared', not 'empty string'" — probed,
     * `phone: ""` comes back null. Requiring it would make a shopper unable to
     * remove a number they had entered by mistake.
     */
    phone: ['', [Validators.pattern(/^(\+84|0)[0-9]{9}$|^$/)]],
    dateOfBirth: [''],
    gender: [''],
    avatarUrl: ['', [Validators.maxLength(500)]],
  });

  protected readonly addressForm = this.fb.nonNullable.group({
    recipientName: ['', [Validators.required, Validators.maxLength(150)]],
    /** Required here, unlike the profile's: `AddressRequest.phone` is @NotBlank. */
    phone: ['', [Validators.required, Validators.pattern(/^(\+84|0)[0-9]{9}$/)]],
    line1: ['', [Validators.required, Validators.maxLength(255)]],
    countryCode: ['', [Validators.required]],
    provinceCode: ['', [Validators.required]],
    wardCode: ['', [Validators.required]],
  });

  protected readonly editingAddress = computed(() => {
    const id = this.addressFormFor();
    return id === null || id === '' ? null : (this.saved().find((a) => a.id === id) ?? null);
  });

  protected readonly hasAddresses = computed(() => this.saved().length > 0);

  constructor() {
    this.loadProfile();
    this.loadAddresses();
  }

  // ===========================================================================
  // profile
  // ===========================================================================

  protected loadProfile(): void {
    this.profileError.set(null);
    this.profileNotReady.set(false);

    this.profiles.mine().subscribe({
      next: (profile) => {
        this.profile.set(profile);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.loading.set(false);
        /*
         * THE ONE RETRYABLE 404 IN THIS CLIENT. Everywhere else 404 means gone;
         * here it means the CustomerRegistered consumer has not caught up. The
         * caller holds a valid token, which is only issued for an account that
         * exists, so the row is coming.
         */
        if (this.profiles.isNotReady(error)) {
          this.profileNotReady.set(true);
          return;
        }
        this.profileError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : UNEXPECTED,
        );
      },
    });
  }

  protected startEditProfile(): void {
    const profile = this.profile();
    if (profile === null) {
      return;
    }
    this.profileSaved.set(false);
    this.profileError.set(null);
    this.profileForm.reset({
      fullName: profile.fullName,
      /* null becomes '' for the input; '' becomes null again on the way back. */
      phone: profile.phone ?? '',
      dateOfBirth: profile.dateOfBirth ?? '',
      gender: profile.gender ?? '',
      avatarUrl: profile.avatarUrl ?? '',
    });
    this.editingProfile.set(true);
  }

  protected cancelEditProfile(): void {
    this.editingProfile.set(false);
    this.profileError.set(null);
  }

  protected saveProfile(): void {
    if (this.profileForm.invalid) {
      this.profileForm.markAllAsTouched();
      return;
    }

    const value = this.profileForm.getRawValue();
    this.savingProfile.set(true);
    this.profileError.set(null);

    this.profiles
      .update({
        fullName: value.fullName,
        /*
         * SENT AS TYPED, EMPTY INCLUDED. `blankToNull` on the server turns ''
         * into null, which is what clearing a box should mean.
         */
        phone: value.phone,
        /* '' would be a 400; the field is nullable, not empty-able. */
        dateOfBirth: value.dateOfBirth === '' ? null : value.dateOfBirth,
        /*
         * NEVER A STRING THE ENUM DOES NOT HAVE. An unknown gender is a 400
         * `MALFORMED_REQUEST` with NO fieldErrors (probed) — Jackson fails
         * before bean validation, so there would be no field to attach the
         * message to. The select can only produce these three or ''.
         */
        gender: value.gender === '' ? null : (value.gender as Gender),
        avatarUrl: value.avatarUrl,
      })
      .subscribe({
        next: (profile) => {
          this.profile.set(profile);
          this.savingProfile.set(false);
          this.editingProfile.set(false);
          this.profileSaved.set(true);
        },
        error: (error: unknown) => {
          this.savingProfile.set(false);
          if (!(error instanceof HttpErrorResponse)) {
            this.profileError.set(UNEXPECTED);
            return;
          }
          const applied = applyServerError(error);
          for (const [control, message] of Object.entries(applied.fields)) {
            this.profileForm.get(control)?.setErrors({ server: message });
          }
          this.profileError.set(applied.banner);
        },
      });
  }

  protected profileMessage(control: string, label: string): string | null {
    return controlMessage(this.profileForm.get(control), label);
  }

  protected addressMessage(control: string, label: string): string | null {
    return controlMessage(this.addressForm.get(control), label);
  }

  // ===========================================================================
  // address book
  // ===========================================================================

  protected loadAddresses(): void {
    this.addresses.myAddresses().subscribe({
      next: (list) => this.saved.set(list),
      error: (error: unknown) => {
        this.addressError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : UNEXPECTED,
        );
      },
    });
  }

  protected startNewAddress(): void {
    this.addressError.set(null);
    this.addressForm.reset();
    this.wards.set([]);
    this.provinces.set([]);
    this.addressFormFor.set('');

    this.addresses.countries().subscribe({
      next: (countries) => {
        this.countries.set(countries);
        /* One country in practice, so it is preselected rather than asked. */
        if (countries.length === 1) {
          this.addressForm.patchValue({ countryCode: countries[0].code });
          this.onCountry(countries[0].code);
        }
      },
      error: () => this.addressError.set('We could not load the address options.'),
    });
  }

  /**
   * Opens the form on an existing address.
   *
   * THIS CHAINS BECAUSE THE WARD LIST IS PER-PROVINCE, not because of the
   * patch order — a distinction a break probe forced, and worth recording
   * precisely. Patching all three codes up front turned out to change nothing:
   * these are `formControlName` selects, and Angular's
   * SelectControlValueAccessor re-applies the control's value as each option
   * registers. The `[value]`-before-`@for` trap of v11.19 and v11.34 belongs
   * to `[value]` on the select ELEMENT, which is a one-shot attribute binding.
   *
   * What genuinely cannot be reordered is the FETCH: `/provinces/{code}/wards`
   * needs the province, so the province must be read before the wards can be
   * asked for.
   *
   * THE CODES COME BACK AS CANONICAL ZERO-PADDED STRINGS ("01") and the list
   * endpoints hand out the same strings, so they match exactly. It is the ward
   * RESOLVE endpoint that returns numbers (v11.37), and nothing here uses it.
   */
  protected startEditAddress(address: CustomerAddress): void {
    this.addressError.set(null);
    this.addressFormFor.set(address.id);
    this.addressForm.reset({
      recipientName: address.recipientName,
      phone: address.phone,
      line1: address.line1,
      countryCode: address.countryCode,
      provinceCode: '',
      wardCode: '',
    });

    this.addresses.countries().subscribe({
      next: (countries) => {
        this.countries.set(countries);
        this.addresses.provinces(address.countryCode).subscribe({
          next: (provinces) => {
            this.provinces.set(provinces);
            this.addressForm.patchValue({ provinceCode: address.provinceCode });
            this.addresses.wards(address.provinceCode).subscribe({
              next: (wards) => {
                this.wards.set(wards);
                this.addressForm.patchValue({ wardCode: address.wardCode });
              },
              error: () => this.addressError.set('We could not load the ward list.'),
            });
          },
          error: () => this.addressError.set('We could not load the province list.'),
        });
      },
      error: () => this.addressError.set('We could not load the address options.'),
    });
  }

  protected closeAddressForm(): void {
    this.addressFormFor.set(null);
    this.addressError.set(null);
  }

  protected onCountry(code: string): void {
    this.addressForm.patchValue({ provinceCode: '', wardCode: '' });
    this.wards.set([]);
    this.provinces.set([]);
    if (code === '') {
      return;
    }
    this.addresses.provinces(code).subscribe({
      next: (list) => this.provinces.set(list),
      error: () => this.addressError.set('We could not load the province list.'),
    });
  }

  protected onProvince(code: string): void {
    this.addressForm.patchValue({ wardCode: '' });
    this.wards.set([]);
    if (code === '') {
      return;
    }
    this.addresses.wards(code).subscribe({
      next: (list) => this.wards.set(list),
      error: () => this.addressError.set('We could not load the ward list.'),
    });
  }

  protected saveAddress(): void {
    if (this.addressForm.invalid) {
      this.addressForm.markAllAsTouched();
      return;
    }

    const value = this.addressForm.getRawValue();
    const editing = this.editingAddress();
    this.savingAddress.set(true);
    this.addressError.set(null);

    const body = {
      recipientName: value.recipientName,
      phone: value.phone,
      line1: value.line1,
      /* Integer on the way in, padded strings on the way out — TASK-053. */
      wardCode: Number.parseInt(value.wardCode, 10),
      provinceCode: Number.parseInt(value.provinceCode, 10),
      countryCode: value.countryCode,
      /*
       * AN EDIT PRESERVES WHAT IT FOUND rather than sending false. Sending
       * false on the current default would be ignored anyway, but sending it on
       * a NON-default is a silent no-op that looks like a demotion, and
       * preserving the flag keeps the PUT a faithful replace.
       */
      isDefault: editing?.isDefault ?? false,
    };

    const call =
      editing === null
        ? this.addresses.create(body)
        : this.addresses.update(editing.id, body);

    call.subscribe({
      next: () => {
        this.savingAddress.set(false);
        this.addressFormFor.set(null);
        /* Re-read rather than splice: the server may have moved the default. */
        this.loadAddresses();
      },
      error: (error: unknown) => {
        this.savingAddress.set(false);
        if (!(error instanceof HttpErrorResponse)) {
          this.addressError.set(UNEXPECTED);
          return;
        }
        /*
         * A 404 HERE IS THE KAFKA WINDOW, NOT A MISSING ADDRESS — probed:
         * `POST /me/addresses` answers "Customer profile not found" until the
         * `CustomerRegistered` consumer has caught up. Only on a create: an
         * edit's 404 means the address really is gone.
         */
        if (editing === null && this.profiles.isNotReady(error)) {
          this.profileNotReady.set(true);
          this.addressError.set(
            'Your account is still being set up. Please try again in a moment.',
          );
          return;
        }
        const applied = applyServerError(error);
        for (const [control, message] of Object.entries(applied.fields)) {
          this.addressForm.get(control)?.setErrors({ server: message });
        }
        this.addressError.set(applied.banner);
      },
    });
  }

  /** One-way: there is no demote, because the server ignores `isDefault: false`. */
  protected makeDefault(address: CustomerAddress): void {
    this.addressBusyId.set(address.id);
    this.addressError.set(null);

    this.addresses.makeDefault(address).subscribe({
      next: () => {
        this.addressBusyId.set(null);
        /* Re-read: promoting one DEMOTES another, which this row cannot see. */
        this.loadAddresses();
      },
      error: (error: unknown) => {
        this.addressBusyId.set(null);
        this.addressError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : UNEXPECTED,
        );
      },
    });
  }

  protected removeAddress(address: CustomerAddress): void {
    this.addressBusyId.set(address.id);
    this.addressError.set(null);

    this.addresses.remove(address.id).subscribe({
      next: () => {
        this.addressBusyId.set(null);
        /* Deleting the default PROMOTES another, so the list is re-read. */
        this.loadAddresses();
      },
      error: (error: unknown) => {
        this.addressBusyId.set(null);
        /*
         * A 404 MEANS IT WAS ALREADY GONE — a double-click or a stale tab.
         * Reporting a failure for work already done is worse than silence, so
         * this re-reads and says nothing, exactly as the wishlist does
         * (v11.36).
         */
        if (error instanceof HttpErrorResponse && error.status === 404) {
          this.loadAddresses();
          return;
        }
        this.addressError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : UNEXPECTED,
        );
      },
    });
  }
}
