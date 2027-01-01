import { HttpErrorResponse } from '@angular/common/http';
import { Component, inject, input, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Button } from 'primeng/button';
import { InputText } from 'primeng/inputtext';
import { Password } from 'primeng/password';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { PrivacyLink } from '../../shared/privacy-link';

/**
 * App sign-up for devotees. After submitting, the person is asked to confirm their email with the link we send; the
 * page says the same thing whether or not the email already had an account.
 */
@Component({
  selector: 'sd-signup',
  imports: [ReactiveFormsModule, RouterLink, Button, InputText, Password, PrivacyLink],
  template: `
    <form class="card" [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <span class="temple">{{ branding.branding()?.name }}</span>
      <h1>Create your account</h1>
      @if (sent()) {
        <p class="ok" role="status">
          Almost done! We've sent a link to <b>{{ form.controls.email.value }}</b>. Open it to confirm your email, and
          you'll be signed in. The link works for 24 hours.
        </p>
        <p class="sd-muted">
          Nothing in a few minutes? Check your spam folder. If you already had an account, we've sent a password
          reset link instead.
        </p>
      } @else {
        <p class="sd-muted">See upcoming events, your donations and receipts, give online and more.</p>
        <div class="row">
          <label>First name <input pInputText formControlName="firstName" autocomplete="given-name" maxlength="60" fluid /></label>
          <label>Last name <input pInputText formControlName="lastName" autocomplete="family-name" maxlength="60" fluid /></label>
        </div>
        <label>Email <input pInputText type="email" formControlName="email" autocomplete="email" maxlength="200" fluid /></label>
        <label for="pw">Password <span class="sd-muted hint">(at least 8 characters)</span></label>
        <p-password inputId="pw" formControlName="password" [feedback]="false" [toggleMask]="true"
                    autocomplete="new-password" fluid />
        @if (error()) {
          <p class="sd-error" role="alert">{{ error() }}</p>
        }
        <p-button type="submit" label="Create account" [loading]="busy()" fluid />
      }
      <a class="back" routerLink="/login" [queryParams]="next() ? { next: next() } : {}">Already have an account? Sign in</a>
      <sd-privacy-link />
    </form>
  `,
  styleUrl: '../password/password-page.scss',
  styles: `
    .row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
    @media (max-width: 420px) { .row { grid-template-columns: 1fr; } }
    .hint { font-weight: 400; font-size: 0.85em; }
  `,
})
export class SignUp {
  private readonly auth = inject(AuthService);
  protected readonly branding = inject(BrandingService);
  /** ?next=/services?join=… : where to go once the email is confirmed (kept in this browser until then) */
  readonly next = input<string>();
  protected readonly sent = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly form = inject(FormBuilder).nonNullable.group({
    firstName: ['', [Validators.required, Validators.maxLength(60)]],
    lastName: ['', Validators.maxLength(60)],
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required, Validators.minLength(8)]],
  });

  async submit(): Promise<void> {
    const c = this.form.controls;
    if (c.firstName.invalid) return this.error.set('Please enter your first name.');
    if (c.email.invalid) return this.error.set('Please enter a valid email address.');
    if (c.password.invalid) return this.error.set('Please choose a password of at least 8 characters.');
    this.busy.set(true);
    this.error.set(null);
    try {
      const v = this.form.getRawValue();
      await this.auth.signUp(v.firstName.trim(), v.lastName.trim(), v.email.trim(), v.password);
      rememberNext(this.next());
      this.sent.set(true);
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Something went wrong. Please try again.');
    } finally {
      this.busy.set(false);
    }
  }
}

/** The key under which sign-up keeps the page to open after the email is confirmed. */
export const NEXT_KEY = 'sd.afterSignup';

/** Only paths inside the app, never another site. */
export function safeNext(next: string | null | undefined): string | null {
  return next && next.startsWith('/') && !next.startsWith('//') && !next.includes('\\') ? next : null;
}

function rememberNext(next: string | undefined): void {
  try {
    const n = safeNext(next);
    if (n) localStorage.setItem(NEXT_KEY, n); else localStorage.removeItem(NEXT_KEY);
  } catch { /* storage blocked: they land on the home page instead */ }
}
