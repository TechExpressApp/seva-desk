import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, inject, OnInit, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { TableModule } from 'primeng/table';
import { Tag } from 'primeng/tag';
import { ShopCoupon } from '../../core/models';

/** Percent-off coupon codes for the gift shop. The discount applies to the items, not shipping. */
@Component({
  selector: 'sd-shop-coupons',
  imports: [ReactiveFormsModule, DatePipe, TableModule, Button, Checkbox, Dialog, InputNumber, InputText, Tag],
  templateUrl: './shop-coupons.html',
})
export class ShopCoupons implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly rows = signal<ShopCoupon[]>([]);
  protected readonly loading = signal(false);
  protected readonly editing = signal<ShopCoupon | 'new' | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly deleting = signal<ShopCoupon | null>(null);

  protected readonly form = inject(FormBuilder).group({
    code: ['', [Validators.required, Validators.maxLength(40), Validators.pattern(/^[A-Za-z0-9_-]+$/)]],
    percentOff: [10 as number | null, [Validators.required, Validators.min(1), Validators.max(100)]],
    active: [true],
    expiresOn: [''],
    maxUses: [null as number | null, Validators.min(1)],
  });

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.http.get<ShopCoupon[]>('/api/shop/coupons').subscribe({
      next: (c) => {
        this.rows.set(c);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  open(c: ShopCoupon | 'new'): void {
    this.error.set(null);
    if (c === 'new') this.form.reset({ code: '', percentOff: 10, active: true, expiresOn: '', maxUses: null });
    else this.form.reset({ ...c, expiresOn: c.expiresOn ?? '' });
    this.editing.set(c);
  }

  async save(): Promise<void> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      this.error.set('Use only letters, numbers, - and _ in the code, and a discount from 1 to 100%.');
      return;
    }
    const v = this.form.getRawValue();
    const body = { ...v, code: v.code!.trim().toUpperCase(), expiresOn: v.expiresOn || null, maxUses: v.maxUses || null };
    const target = this.editing();
    this.saving.set(true);
    this.error.set(null);
    try {
      const saved =
        target === 'new'
          ? await firstValueFrom(this.http.post<ShopCoupon>('/api/shop/coupons', body))
          : await firstValueFrom(this.http.put<ShopCoupon>(`/api/shop/coupons/${(target as ShopCoupon).id}`, body));
      this.editing.set(null);
      this.toast.add({ severity: 'success', summary: 'Coupon saved', detail: `${saved.code}: ${saved.percentOff}% off` });
      this.load();
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save the coupon.');
    } finally {
      this.saving.set(false);
    }
  }

  async confirmDelete(): Promise<void> {
    const c = this.deleting();
    if (!c) return;
    await firstValueFrom(this.http.delete(`/api/shop/coupons/${c.id}`));
    this.toast.add({ severity: 'info', summary: 'Coupon deleted', detail: c.code });
    this.deleting.set(null);
    this.load();
  }

  protected state(c: ShopCoupon): { label: string; severity: 'success' | 'secondary' | 'danger' } {
    if (!c.active) return { label: 'off', severity: 'secondary' };
    if (c.expiresOn && c.expiresOn < today()) return { label: 'expired', severity: 'danger' };
    if (c.maxUses !== null && c.timesUsed >= c.maxUses) return { label: 'used up', severity: 'danger' };
    return { label: 'active', severity: 'success' };
  }
}

function today(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}
