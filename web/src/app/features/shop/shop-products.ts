import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, inject, OnInit, signal } from '@angular/core';
import { CurrencyPipe } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { TableModule } from 'primeng/table';
import { Select } from 'primeng/select';
import { Tag } from 'primeng/tag';
import { Textarea } from 'primeng/textarea';
import { ShopProduct } from '../../core/models';

/**
 * Shop products: price, shipping cost per item, stock and photo. Active products appear on /gift-shop
 * (Books & Devotional Items) or /gift-shop/maha-prasad (Maha Prasad, picked up on Sunday).
 */
@Component({
  selector: 'sd-shop-products',
  imports: [ReactiveFormsModule, CurrencyPipe, TableModule, Button, Checkbox, Dialog, InputNumber, InputText, Tag, Textarea, Select],
  templateUrl: './shop-products.html',
})
export class ShopProducts implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly rows = signal<ShopProduct[]>([]);
  protected readonly loading = signal(false);
  protected readonly editing = signal<ShopProduct | 'new' | null>(null);
  protected readonly saving = signal(false);
  protected readonly uploading = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly deleting = signal<ShopProduct | null>(null);

  protected readonly form = inject(FormBuilder).group({
    name: ['', [Validators.required, Validators.maxLength(200)]],
    description: ['', Validators.maxLength(5000)],
    price: [null as number | null, [Validators.required, Validators.min(0)]],
    shippingCost: [0 as number | null, [Validators.required, Validators.min(0)]],
    stockQty: [0 as number | null, [Validators.required, Validators.min(0)]],
    active: [true],
    sortOrder: [0 as number | null],
    category: ['GIFT' as 'GIFT' | 'PRASAD'],
  });

  protected readonly categories = [
    { label: 'Books & Devotional Items', value: 'GIFT' },
    { label: 'Maha Prasad (Sunday pickup)', value: 'PRASAD' },
  ];

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.http.get<ShopProduct[]>('/api/shop/products').subscribe({
      next: (p) => {
        this.rows.set(p);
        this.loading.set(false);
        // keep an open dialog's photo in sync after an upload
        const open = this.editing();
        if (open && open !== 'new') this.editing.set(p.find((x) => x.id === open.id) ?? open);
      },
      error: () => this.loading.set(false),
    });
  }

  open(p: ShopProduct | 'new'): void {
    this.error.set(null);
    if (p === 'new') {
      this.form.reset({ name: '', description: '', price: null, shippingCost: 0, stockQty: 0, active: true, sortOrder: 0, category: 'GIFT' });
    } else {
      this.form.reset({ ...p, description: p.description ?? '' });
    }
    this.editing.set(p);
  }

  /** Saves; a new product stays open so a photo can be added straight away. */
  async save(close = true): Promise<ShopProduct | null> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      this.error.set('Please fill in the name, price, shipping cost and stock.');
      return null;
    }
    const v = this.form.getRawValue();
    const body = { ...v, description: v.description || null, sortOrder: v.sortOrder ?? 0 };
    const target = this.editing();
    this.saving.set(true);
    this.error.set(null);
    try {
      const saved =
        target === 'new'
          ? await firstValueFrom(this.http.post<ShopProduct>('/api/shop/products', body))
          : await firstValueFrom(this.http.put<ShopProduct>(`/api/shop/products/${(target as ShopProduct).id}`, body));
      this.toast.add({ severity: 'success', summary: 'Product saved', detail: saved.name });
      this.editing.set(close ? null : saved);
      this.load();
      return saved;
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save the product. Please check the fields.');
      return null;
    } finally {
      this.saving.set(false);
    }
  }

  async upload(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    if (file.size > 3 * 1024 * 1024) {
      this.error.set('That photo is too large. Please use one under 3 MB.');
      return;
    }
    const open = this.editing();
    // a photo needs a saved product, so a new one is saved first
    const target: ShopProduct | null = open === 'new' ? await this.save(false) : open;
    if (!target) return;
    const data = new FormData();
    data.append('file', file);
    this.uploading.set(true);
    this.error.set(null);
    try {
      const saved = await firstValueFrom(this.http.post<ShopProduct>(`/api/shop/products/${target.id}/photo`, data));
      this.editing.set(saved);
      this.toast.add({ severity: 'success', summary: 'Photo uploaded', detail: saved.name });
      this.load();
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not upload the photo.');
    } finally {
      this.uploading.set(false);
    }
  }

  async removePhoto(p: ShopProduct): Promise<void> {
    const saved = await firstValueFrom(this.http.delete<ShopProduct>(`/api/shop/products/${p.id}/photo`));
    this.editing.set(saved);
    this.load();
  }

  async confirmDelete(): Promise<void> {
    const p = this.deleting();
    if (!p) return;
    await firstValueFrom(this.http.delete(`/api/shop/products/${p.id}`));
    this.toast.add({ severity: 'info', summary: 'Product deleted', detail: p.name });
    this.deleting.set(null);
    this.load();
  }

  protected current(): ShopProduct | null {
    const e = this.editing();
    return e && e !== 'new' ? e : null;
  }
}
