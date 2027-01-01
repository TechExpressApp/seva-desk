import { HttpErrorResponse } from '@angular/common/http';
import { Component, inject, input, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { Button } from 'primeng/button';
import { InputText } from 'primeng/inputtext';
import { Password } from 'primeng/password';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { Lotus } from '../../core/lotus';
import { SiteUrlPipe } from '../../core/site-url.pipe';
import { PrivacyLink } from '../../shared/privacy-link';

@Component({
  selector: 'sd-login',
  imports: [ReactiveFormsModule, RouterLink, TranslatePipe, Button, InputText, Password, Lotus, SiteUrlPipe, PrivacyLink],
  templateUrl: './login.html',
  styleUrl: './login.scss',
})
export class Login {
  protected readonly branding = inject(BrandingService);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** ?next=/donations from the auth guard */
  readonly next = input<string>();

  protected readonly busy = signal(false);
  protected readonly failed = signal(false);
  /** e.g. "Please confirm your email address first…" */
  protected readonly message = signal<string | null>(null);

  protected readonly form = inject(FormBuilder).nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', Validators.required],
  });

  async submit(): Promise<void> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.failed.set(false);
    this.message.set(null);
    try {
      const { email, password } = this.form.getRawValue();
      await this.auth.login(email, password);
      const me = this.auth.user();
      await this.router.navigateByUrl(me?.mustChangePassword ? '/account/password' : this.next() || this.auth.homePath());
    } catch (e) {
      const err = e as HttpErrorResponse;
      if ((err.status === 403 || err.status === 429) && err.error?.detail) this.message.set(err.error.detail);
      else this.failed.set(true);
    } finally {
      this.busy.set(false);
    }
  }
}
