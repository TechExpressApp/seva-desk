import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { CurrencyPipe, DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { Select } from 'primeng/select';
import { TableLazyLoadEvent, TableModule } from 'primeng/table';
import { Tag } from 'primeng/tag';
import { Textarea } from 'primeng/textarea';
import { Page, PrasadPickupDay, ShopOrder, ShopOrderStatus } from '../../core/models';

/** Gift shop orders. Staff move each order along (ready for pickup, shipped…); the customer is emailed. */
@Component({
  selector: 'sd-shop-orders',
  imports: [FormsModule, CurrencyPipe, DatePipe, TableModule, Button, Checkbox, Dialog, InputText, Select, Tag, Textarea],
  templateUrl: './shop-orders.html',
})
export class ShopOrders implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly rows = signal<ShopOrder[]>([]);
  protected readonly total = signal(0);
  protected readonly loading = signal(false);
  protected readonly open = signal<ShopOrder | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);

  /** Sundays with Maha Prasad orders, for the pickup filter */
  protected readonly pickupOptions = signal<{ label: string; value: string }[]>([]);
  /** The chosen Sunday's prep list */
  protected readonly pickupDay = signal<PrasadPickupDay | null>(null);
  protected filterPickup: string | null = null;
  protected filterStatus: ShopOrderStatus | null = null;
  protected search = '';
  protected edit = { status: 'PAID' as ShopOrderStatus, trackingNumber: '', staffNote: '', notifyCustomer: true };

  protected readonly filterOptions: { label: string; value: ShopOrderStatus }[] = [
    { label: 'Paid – to prepare', value: 'PAID' },
    { label: 'Being prepared', value: 'PROCESSING' },
    { label: 'Ready for pickup', value: 'READY_FOR_PICKUP' },
    { label: 'Shipped', value: 'SHIPPED' },
    { label: 'Completed', value: 'COMPLETED' },
    { label: 'Cancelled', value: 'CANCELLED' },
    { label: 'Not paid (left at checkout)', value: 'PENDING_PAYMENT' },
  ];

  protected readonly statusOptions: { label: string; value: ShopOrderStatus }[] = [
    { label: 'Paid – being prepared', value: 'PAID' },
    { label: 'Being prepared', value: 'PROCESSING' },
    { label: 'Ready for pickup at the temple', value: 'READY_FOR_PICKUP' },
    { label: 'Shipped', value: 'SHIPPED' },
    { label: 'Completed', value: 'COMPLETED' },
    { label: 'Cancelled', value: 'CANCELLED' },
  ];

  private page = 0;
  private searchTimer: ReturnType<typeof setTimeout> | undefined;

  ngOnInit(): void {
    this.http.get<string[]>('/api/shop/prasad/pickups').subscribe((dates) =>
      this.pickupOptions.set(dates.map((d) => ({ label: 'Maha Prasad pickup ' + sunday(d), value: d }))),
    );
  }

  load(event?: TableLazyLoadEvent): void {
    if (event) this.page = Math.floor((event.first ?? 0) / (event.rows ?? 25));
    const params = new URLSearchParams({ page: String(this.page), size: '25' });
    if (this.filterStatus) params.set('status', this.filterStatus);
    if (this.search.trim()) params.set('q', this.search.trim());
    if (this.filterPickup) params.set('pickup', this.filterPickup);
    this.loading.set(true);
    this.http.get<Page<ShopOrder>>(`/api/shop/orders?${params}`).subscribe({
      next: (p) => {
        this.rows.set(p.content);
        this.total.set(p.page.totalElements);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  applyFilter(): void {
    this.page = 0;
    this.load();
  }

  pickupChanged(): void {
    this.pickupDay.set(null);
    if (this.filterPickup) {
      this.http.get<PrasadPickupDay>(`/api/shop/prasad/pickups/${this.filterPickup}`).subscribe((d) => this.pickupDay.set(d));
    }
    this.applyFilter();
  }

  protected delivery(o: ShopOrder): string {
    if (o.pickupDate) return 'Pickup ' + sunday(o.pickupDate);
    return o.delivery === 'SHIP' ? 'Ship to home' : 'Pickup';
  }

  searchChanged(): void {
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.applyFilter(), 300);
  }

  show(o: ShopOrder): void {
    this.error.set(null);
    this.edit = {
      status: o.status === 'PENDING_PAYMENT' ? 'CANCELLED' : o.status,
      trackingNumber: o.trackingNumber ?? '',
      staffNote: o.staffNote ?? '',
      notifyCustomer: true,
    };
    this.open.set(o);
  }

  async save(): Promise<void> {
    const o = this.open();
    if (!o) return;
    this.saving.set(true);
    this.error.set(null);
    try {
      const saved = await firstValueFrom(this.http.put<ShopOrder>(`/api/shop/orders/${o.id}/status`, this.edit));
      const emailed = this.edit.notifyCustomer && saved.status !== o.status && o.paidAt;
      this.toast.add({
        severity: 'success',
        summary: `Order ${saved.orderNumber}: ${saved.statusLabel}`,
        detail: emailed ? 'The customer has been emailed.' : undefined,
      });
      this.open.set(null);
      this.load();
      if (this.filterPickup) this.pickupChanged();
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not update the order.');
    } finally {
      this.saving.set(false);
    }
  }

  protected severity(s: ShopOrderStatus): 'success' | 'info' | 'warn' | 'secondary' | 'danger' {
    switch (s) {
      case 'PAID':
        return 'warn';
      case 'PROCESSING':
        return 'info';
      case 'READY_FOR_PICKUP':
      case 'SHIPPED':
        return 'success';
      case 'CANCELLED':
        return 'danger';
      default:
        return 'secondary';
    }
  }
}

/** "2026-12-06" → "Sun, Dec 6" (the date is a calendar day, so no time zone shift) */
function sunday(d: string): string {
  const [y, m, day] = d.split('-').map(Number);
  return new Date(y, m - 1, day).toLocaleDateString('en-US', { weekday: 'short', month: 'short', day: 'numeric' });
}
