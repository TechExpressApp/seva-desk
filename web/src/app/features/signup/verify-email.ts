import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, input, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { NEXT_KEY, safeNext } from './signup';

/** The link from the "confirm your email" message (?token=…): confirms the address and signs the person in. */
@Component({
  selector: 'sd-verify-email',
  imports: [RouterLink],
  template: `
    <div class="card">
      <span class="temple">{{ branding.branding()?.name }}</span>
      @if (error()) {
        <h1>Link not valid</h1>
        <p class="sd-error" role="alert">{{ error() }}</p>
        <a class="back" routerLink="/login">Go to sign in →</a>
      } @else {
        <h1>Confirming your email…</h1>
        <p class="sd-muted">One moment, please.</p>
      }
    </div>
  `,
  styleUrl: '../password/password-page.scss',
})
export class VerifyEmail implements OnInit {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  protected readonly branding = inject(BrandingService);
  readonly token = input<string>();
  protected readonly error = signal<string | null>(null);

  async ngOnInit(): Promise<void> {
    const token = this.token();
    if (!token) {
      this.error.set('This link is incomplete. Please use the full link from the email.');
      return;
    }
    try {
      await this.auth.verifyEmail(token);
      let next: string | null = null;
      try { next = safeNext(localStorage.getItem(NEXT_KEY)); localStorage.removeItem(NEXT_KEY); } catch { /* blocked */ }
      await this.router.navigateByUrl(next ?? '/home?welcome=1', { replaceUrl: true });
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'This link has expired or was already used.');
    }
  }
}
