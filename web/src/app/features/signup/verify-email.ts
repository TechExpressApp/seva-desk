import { HttpErrorResponse } from '@angular/common/http';
import { Component, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { Button } from 'primeng/button';
import { Password } from 'primeng/password';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { NEXT_KEY, safeNext } from './signup';

/**
 * The link from the "confirm your email" message (?token=…). The person types the password they chose at sign-up,
 * which confirms the address and signs them in. Asking for the password means a link can't confirm an account that
 * someone else set up with this email address.
 */
@Component({
  selector: 'sd-verify-email',
  imports: [FormsModule, RouterLink, Button, Password],
  template: `
    <div class="card">
      <span class="temple">{{ branding.branding()?.name }}</span>
      @if (!token()) {
        <h1>Link not valid</h1>
        <p class="sd-error" role="alert">This link is incomplete. Please use the full link from the email.</p>
        <a class="back" routerLink="/login">Go to sign in →</a>
      } @else if (expired()) {
        <h1>Link not valid</h1>
        <p class="sd-error" role="alert">{{ error() }}</p>
        <a class="back" routerLink="/login">Go to sign in →</a>
      } @else {
        <h1>Confirm your email</h1>
        <p class="sd-muted">Enter the password you chose when you signed up.</p>
        <form (ngSubmit)="confirm()" novalidate style="display: flex; flex-direction: column; gap: 10px">
          <label for="password">Password</label>
          <p-password inputId="password" name="password" [(ngModel)]="password" [feedback]="false" [toggleMask]="true"
                      autocomplete="current-password" [fluid]="true" />
          @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
          <p-button type="submit" label="Confirm and sign in" [loading]="busy()" [disabled]="!password" fluid />
        </form>
        <a class="back" routerLink="/signup">Forgot it? Sign up again to choose a new one</a>
      }
    </div>
  `,
  styleUrl: '../password/password-page.scss',
})
export class VerifyEmail {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  protected readonly branding = inject(BrandingService);
  readonly token = input<string>();
  protected password = '';
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly expired = signal(false);

  async confirm(): Promise<void> {
    const token = this.token();
    if (!token || !this.password) return;
    this.busy.set(true);
    this.error.set(null);
    try {
      await this.auth.verifyEmail(token, this.password);
      let next: string | null = null;
      try { next = safeNext(localStorage.getItem(NEXT_KEY)); localStorage.removeItem(NEXT_KEY); } catch { /* blocked */ }
      await this.router.navigateByUrl(next ?? '/home?welcome=1', { replaceUrl: true });
    } catch (e) {
      const detail = (e as HttpErrorResponse).error?.detail as string | undefined;
      this.error.set(detail ?? 'Something went wrong. Please try again.');
      if (detail?.includes('expired')) this.expired.set(true);
    } finally {
      this.busy.set(false);
    }
  }
}
