import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Me } from './models';
import { forgetSignIn } from './native';

/** The token lives in an httpOnly cookie set by the API; this service only tracks who is signed in. */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);

  readonly user = signal<Me | null>(null);
  readonly firstName = computed(() => this.user()?.displayName.split(' ')[0] ?? '');

  async login(email: string, password: string): Promise<void> {
    this.user.set(await firstValueFrom(this.http.post<Me>('/api/auth/login', { email, password })));
  }

  async logout(): Promise<void> {
    try {
      await firstValueFrom(this.http.post('/api/auth/logout', {}));
    } finally {
      await forgetSignIn();
      this.user.set(null);
    }
    await this.router.navigateByUrl('/login');
  }

  /** Restores the session after a page reload. Resolves false if not signed in. */
  async restore(): Promise<boolean> {
    if (this.user()) return true;
    try {
      this.user.set(await firstValueFrom(this.http.get<Me>('/api/auth/me')));
      return true;
    } catch {
      return false;
    }
  }

  hasAnyRole(...roles: string[]): boolean {
    return this.user()?.roles.some((r) => roles.includes(r)) ?? false;
  }

  /** Whether this person's roles open an admin-app area ("donations", "events", "users", ...). */
  can(module: string): boolean {
    return this.user()?.modules.includes(module) ?? false;
  }

  /** Staff land on their first admin area; devotees (and staff with no admin area yet) on the app's home. */
  homePath(): string {
    if (this.user()?.mustChangePassword) return '/account/password';
    return this.adminHome() ?? '/home';
  }

  /** The first admin area this person can use, e.g. /admin/dashboard; null for devotees. */
  adminHome(): string | null {
    if (!this.user()?.staff) return null;
    const order = ['dashboard', 'donations', 'contacts', 'events', 'registrations', 'donors', 'shop', 'users'];
    const first = order.find((m) => this.can(m));
    if (!first) return null;
    return '/admin/' + (first === 'shop' ? 'shop-orders' : first);
  }

  /** App sign-up: a "confirm your email" link is emailed (the same answer whether or not the email has an account). */
  async signUp(firstName: string, lastName: string, email: string, password: string): Promise<void> {
    await firstValueFrom(this.http.post('/api/auth/signup', { firstName, lastName, email, password }));
  }

  /** The link from the email, with the password chosen at sign-up: confirms the address and signs the person in. */
  async verifyEmail(token: string, password: string): Promise<void> {
    this.user.set(await firstValueFrom(this.http.post<Me>('/api/auth/verify-email', { token, password })));
  }

  /** Removes your own app login (devotees only). */
  async deleteAccount(password: string): Promise<void> {
    await firstValueFrom(this.http.post('/api/auth/delete-account', { password }));
    this.user.set(null);
    await this.router.navigateByUrl('/login');
  }

  setUser(me: Me): void {
    this.user.set(me);
  }
}
