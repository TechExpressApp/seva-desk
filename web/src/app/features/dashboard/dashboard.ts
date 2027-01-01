import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { DashboardSummary, FixedAsset, Liability } from '../../core/models';

/**
 * The year at a glance for administrators and treasurers: carry forward balance, this year's donations by fund,
 * expenses by category, the remaining balance, fixed assets and liabilities. Kept live over Server-Sent Events; administrators
 * enter the carry forward balance, the fixed assets and the liabilities.
 */
@Component({
  selector: 'sd-dashboard',
  imports: [TranslatePipe, RouterLink, DatePipe, FormsModule, Button, Dialog, InputNumber, InputText],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
})
export class Dashboard implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);
  protected readonly auth = inject(AuthService);

  protected readonly summary = signal<DashboardSummary | null>(null);

  // carry forward dialog
  protected readonly editingCarry = signal(false);
  protected carryAmount: number | null = null;

  // fixed asset dialog
  protected readonly editingAsset = signal<FixedAsset | 'new' | null>(null);
  protected readonly deletingAsset = signal<FixedAsset | null>(null);
  protected assetName = '';
  protected assetValue: number | null = null;
  protected assetNotes = '';

  // liability dialog
  protected readonly editingLiability = signal<Liability | 'new' | null>(null);
  protected readonly deletingLiability = signal<Liability | null>(null);
  protected liabilityName = '';
  protected liabilityAmount: number | null = null;
  protected liabilityNotes = '';

  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);

  private source?: EventSource;

  ngOnInit(): void {
    this.connect();
  }

  ngOnDestroy(): void {
    this.source?.close();
  }

  protected isAdmin(): boolean {
    return this.auth.hasAnyRole('ADMIN');
  }

  /** Width of a bar, as a share of the biggest amount in its list. */
  protected share(amount: number, list: { amount: number }[]): number {
    const max = Math.max(1, ...list.map((t) => t.amount));
    return (amount / max) * 100;
  }

  // ---- carry forward ----

  openCarry(): void {
    this.carryAmount = this.summary()?.carryForward ?? null;
    this.error.set(null);
    this.editingCarry.set(true);
  }

  async saveCarry(): Promise<void> {
    await this.run(() => this.http.put('/api/dashboard/carry-forward', { amount: this.carryAmount }), 'Carry forward balance saved');
    if (!this.error()) this.editingCarry.set(false);
  }

  // ---- fixed assets ----

  openAsset(a: FixedAsset | 'new'): void {
    this.assetName = a === 'new' ? '' : a.name;
    this.assetValue = a === 'new' ? null : a.value;
    this.assetNotes = a === 'new' ? '' : (a.notes ?? '');
    this.error.set(null);
    this.editingAsset.set(a);
  }

  async saveAsset(): Promise<void> {
    const target = this.editingAsset();
    if (!this.assetName.trim()) return this.error.set('Enter the asset’s name.');
    if (this.assetValue == null || this.assetValue < 0) return this.error.set('Enter the value.');
    const body = { name: this.assetName.trim(), value: this.assetValue, notes: this.assetNotes.trim() || null };
    await this.run(
      () => target === 'new' || !target
        ? this.http.post('/api/dashboard/assets', body)
        : this.http.put(`/api/dashboard/assets/${target.id}`, body),
      target === 'new' ? 'Asset added' : 'Asset updated',
    );
    if (!this.error()) this.editingAsset.set(null);
  }

  async confirmDeleteAsset(): Promise<void> {
    const a = this.deletingAsset();
    if (!a) return;
    await this.run(() => this.http.delete(`/api/dashboard/assets/${a.id}`), 'Asset deleted');
    this.deletingAsset.set(null);
  }

  // ---- liabilities ----

  openLiability(l: Liability | 'new'): void {
    this.liabilityName = l === 'new' ? '' : l.name;
    this.liabilityAmount = l === 'new' ? null : l.amount;
    this.liabilityNotes = l === 'new' ? '' : (l.notes ?? '');
    this.error.set(null);
    this.editingLiability.set(l);
  }

  async saveLiability(): Promise<void> {
    const target = this.editingLiability();
    if (!this.liabilityName.trim()) return this.error.set('Enter the liability’s name.');
    if (this.liabilityAmount == null || this.liabilityAmount < 0) return this.error.set('Enter the amount owed.');
    const body = { name: this.liabilityName.trim(), amount: this.liabilityAmount, notes: this.liabilityNotes.trim() || null };
    await this.run(
      () => target === 'new' || !target
        ? this.http.post('/api/dashboard/liabilities', body)
        : this.http.put(`/api/dashboard/liabilities/${target.id}`, body),
      target === 'new' ? 'Liability added' : 'Liability updated',
    );
    if (!this.error()) this.editingLiability.set(null);
  }

  openDeleteLiability(l: Liability): void {
    this.error.set(null);
    this.deletingLiability.set(l);
  }

  async confirmDeleteLiability(): Promise<void> {
    const l = this.deletingLiability();
    if (!l) return;
    await this.run(() => this.http.delete(`/api/dashboard/liabilities/${l.id}`), 'Liability deleted');
    if (!this.error()) this.deletingLiability.set(null);
  }

  private async run(call: () => ReturnType<HttpClient['put']>, done: string): Promise<void> {
    this.saving.set(true);
    this.error.set(null);
    try {
      await firstValueFrom(call());
      this.toast.add({ severity: 'success', summary: done });
      this.summary.set(await firstValueFrom(this.http.get<DashboardSummary>('/api/dashboard/summary')));
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save. Please check the fields and try again.');
    } finally {
      this.saving.set(false);
    }
  }

  private connect(): void {
    this.source = new EventSource('/api/dashboard/stream');
    this.source.addEventListener('summary', (e) => this.summary.set(JSON.parse((e as MessageEvent).data)));
  }
}
