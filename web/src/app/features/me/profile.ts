import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { Password } from 'primeng/password';
import { AuthService } from '../../core/auth.service';
import { PrivacyLink } from '../../shared/privacy-link';
import { MyProfile } from './me.models';

/**
 * My details as the temple has them (my contact record): name, phone, address, birthday, family and what the temple
 * may contact me about. Also: change password, sign out and delete my app account.
 */
@Component({
  selector: 'sd-profile',
  imports: [ReactiveFormsModule, RouterLink, Button, Dialog, InputText, Password, PrivacyLink],
  template: `
    <div class="sd-page-head"><div><h1>My profile</h1><p>{{ auth.user()?.email }}</p></div></div>

    <form class="sd-card" [formGroup]="form" (ngSubmit)="save()" novalidate>
      <div class="sd-form">
        <label>First name <input pInputText formControlName="firstName" autocomplete="given-name" fluid /></label>
        <label>Last name <input pInputText formControlName="lastName" autocomplete="family-name" fluid /></label>
        <label>Initiated name (optional) <input pInputText formControlName="initiatedName" fluid /></label>
        <label>Phone (WhatsApp) <input pInputText type="tel" formControlName="phone" autocomplete="tel" placeholder="+1 732 555 0100" fluid /></label>
        <label class="full">Address <input pInputText formControlName="addressLine1" autocomplete="address-line1" fluid /></label>
        <label class="full">Address line 2 (optional) <input pInputText formControlName="addressLine2" autocomplete="address-line2" fluid /></label>
        <label>City <input pInputText formControlName="city" autocomplete="address-level2" fluid /></label>
        <label>State <input pInputText formControlName="state" autocomplete="address-level1" fluid /></label>
        <label>ZIP <input pInputText formControlName="zip" autocomplete="postal-code" fluid /></label>
        <label>Country <input pInputText formControlName="country" autocomplete="country-name" fluid /></label>
        <label>Birth date (optional) <input pInputText type="date" formControlName="birthDate" fluid /></label>
      </div>

      <fieldset class="family">
        <legend>Family (optional)</legend>
        <div class="sd-form" formGroupName="spouse">
          <label>Spouse <input pInputText formControlName="name" fluid /></label>
          <label>Spouse's birth date <input pInputText type="date" formControlName="birthDate" fluid /></label>
        </div>
        <ng-container formArrayName="children">
          @for (child of children.controls; track $index; let i = $index) {
            <div class="sd-form" [formGroupName]="i">
              <label>Child {{ i + 1 }} <input pInputText formControlName="name" fluid /></label>
              <label>Birth date <input pInputText type="date" formControlName="birthDate" fluid /></label>
            </div>
          }
        </ng-container>
      </fieldset>

      <fieldset class="consent">
        <legend>Temple news</legend>
        <label><input type="checkbox" formControlName="okToEmail" /> Email me about festivals and events</label>
        <label><input type="checkbox" formControlName="okToWhatsapp" /> Message me on WhatsApp</label>
      </fieldset>

      @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
      <p-button type="submit" label="Save" icon="pi pi-check" [loading]="saving()" />
    </form>

    <section class="sd-card account">
      <h2>Account</h2>
      <div class="actions">
        <p-button label="Change password" icon="pi pi-key" [outlined]="true" routerLink="/account/password" />
        <p-button label="Sign out" icon="pi pi-sign-out" [outlined]="true" severity="secondary" (onClick)="auth.logout()" />
      </div>
      @if (auth.user()?.staff) {
        <p class="sd-muted small">Your login also opens the Admin section. Staff logins are managed by an administrator
          under Admin → Users.</p>
      } @else {
        <button type="button" class="delete" (click)="deleting.set(true)">Delete my account</button>
      }
      <p class="small"><sd-privacy-link /></p>
    </section>

    <p-dialog header="Delete your account?" [visible]="deleting()" (visibleChange)="!$event && deleting.set(false)" [modal]="true"
              [style]="{ width: 'min(440px, 96vw)' }">
      <p>This removes your login to the app. The temple keeps its records of your donations (for receipts and tax
        statements) and registrations; ask the temple if you'd like those removed too.</p>
      <label class="confirm" for="del-pw">Enter your password to confirm</label>
      <p-password inputId="del-pw" [formControl]="deletePassword" [feedback]="false" [toggleMask]="true" fluid />
      @if (deleteError()) { <p class="sd-error" role="alert">{{ deleteError() }}</p> }
      <ng-template #footer>
        <p-button label="Keep my account" [text]="true" severity="secondary" (onClick)="deleting.set(false)" />
        <p-button label="Delete account" severity="danger" (onClick)="deleteAccount()" [loading]="saving()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 14px; max-width: 760px; }
    form { display: flex; flex-direction: column; gap: 14px; }
    fieldset { border: 0; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px; }
    legend { font-size: 0.78rem; text-transform: uppercase; letter-spacing: 0.08em; color: var(--sd-ink-soft); font-weight: 600; margin-bottom: 6px; }
    .consent label { display: flex; gap: 8px; align-items: center; }
    .account h2 { margin-top: 0; }
    .actions { display: flex; gap: 8px; flex-wrap: wrap; }
    .small { font-size: 0.85rem; margin: 12px 0 0; }
    .delete { margin-top: 14px; background: none; border: 0; padding: 0; color: #b42318; font: inherit; text-decoration: underline; cursor: pointer; }
    .confirm { display: block; margin: 12px 0 4px; font-size: 0.85rem; color: var(--sd-ink-soft); }
  `,
})
export class Profile implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly auth = inject(AuthService);
  private readonly fb = inject(FormBuilder);

  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly deleting = signal(false);
  protected readonly deleteError = signal<string | null>(null);
  protected readonly deletePassword = this.fb.nonNullable.control('', Validators.required);

  private member() {
    return this.fb.group({ name: [''], birthDate: [''] });
  }

  protected readonly form = this.fb.group({
    firstName: ['', [Validators.required, Validators.maxLength(100)]],
    lastName: ['', Validators.maxLength(100)],
    initiatedName: [''],
    phone: ['', Validators.pattern(/^$|^\+?[0-9 ()\-.]{7,30}$/)],
    addressLine1: [''],
    addressLine2: [''],
    city: [''],
    state: [''],
    zip: [''],
    country: [''],
    birthDate: [''],
    spouse: this.member(),
    children: this.fb.array([this.member(), this.member(), this.member()]),
    okToEmail: [true],
    okToWhatsapp: [true],
  });
  protected readonly children = this.form.controls.children as FormArray;

  ngOnInit(): void {
    this.http.get<MyProfile>('/api/me/profile').subscribe((p) => {
      const kids = [0, 1, 2].map((i) => ({ name: p.family?.children?.[i]?.name ?? '', birthDate: p.family?.children?.[i]?.birthDate ?? '' }));
      this.form.reset({
        firstName: p.firstName ?? '', lastName: p.lastName ?? '', initiatedName: p.initiatedName ?? '', phone: p.phone ?? '',
        addressLine1: p.addressLine1 ?? '', addressLine2: p.addressLine2 ?? '', city: p.city ?? '', state: p.state ?? '',
        zip: p.zip ?? '', country: p.country ?? '', birthDate: p.birthDate ?? '',
        spouse: { name: p.family?.spouse?.name ?? '', birthDate: p.family?.spouse?.birthDate ?? '' },
        children: kids, okToEmail: p.okToEmail, okToWhatsapp: p.okToWhatsapp,
      });
    });
  }

  async save(): Promise<void> {
    const c = this.form.controls;
    if (c.firstName.invalid) return this.error.set('Please enter your first name.');
    if (c.phone.invalid) return this.error.set('Please check your phone number, e.g. +1 732 555 0100.');
    const v = this.form.getRawValue();
    const blank = (s: string | null | undefined) => (s && s.trim() ? s.trim() : null);
    const member = (m: { name: string | null; birthDate: string | null }) =>
      blank(m.name) || blank(m.birthDate) ? { name: blank(m.name), birthDate: blank(m.birthDate) } : null;
    const body = {
      firstName: v.firstName!.trim(), lastName: blank(v.lastName), initiatedName: blank(v.initiatedName), phone: blank(v.phone),
      addressLine1: blank(v.addressLine1), addressLine2: blank(v.addressLine2), city: blank(v.city), state: blank(v.state),
      zip: blank(v.zip), country: blank(v.country), birthDate: blank(v.birthDate),
      family: { spouse: member(v.spouse as never), children: (v.children as { name: string; birthDate: string }[]).map(member).filter((m) => m) },
      okToEmail: !!v.okToEmail, okToWhatsapp: !!v.okToWhatsapp,
    };
    this.saving.set(true);
    this.error.set(null);
    try {
      await firstValueFrom(this.http.put('/api/me/profile', body));
      this.toast.add({ severity: 'success', summary: 'Saved', detail: 'Your details are updated.' });
    } catch (e) {
      const err = (e as HttpErrorResponse).error;
      this.error.set(err?.detail ?? err?.errors?.[0]?.message ?? 'Could not save. Please check the fields.');
    } finally {
      this.saving.set(false);
    }
  }

  async deleteAccount(): Promise<void> {
    if (this.deletePassword.invalid) return this.deleteError.set('Please enter your password.');
    this.saving.set(true);
    this.deleteError.set(null);
    try {
      await this.auth.deleteAccount(this.deletePassword.value);
    } catch (e) {
      this.deleteError.set((e as HttpErrorResponse).error?.detail ?? 'Could not delete your account. Please try again.');
    } finally {
      this.saving.set(false);
    }
  }
}
