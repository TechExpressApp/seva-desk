import { HttpClient } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { Button } from 'primeng/button';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { openExternal, siteUrl } from '../../core/native';
import { MyOrder } from './me.models';

/**
 * My orders: the gift shop and Maha Prasad orders paid with the signed-in (confirmed) email, newest first, with
 * their items, totals and where each one is (being prepared, ready for pickup, shipped…).
 */
@Component({
  selector: 'sd-orders',
  imports: [DatePipe, Button],
  template: `
    <div class="sd-page-head">
      <div><h1>My orders</h1><p>Gift shop orders placed with {{ auth.user()?.email }}.</p></div>
      <p-button label="Visit the shop" icon="pi pi-shopping-bag" [outlined]="true" (onClick)="shop()" />
    </div>

    @if (orders() === null) {
      <p class="sd-muted">Loading…</p>
    } @else if (!orders()!.length) {
      <div class="sd-card">
        <p>No shop orders are recorded under <b>{{ auth.user()?.email }}</b> yet.</p>
        <p class="sd-muted">Orders appear here once they are paid. Ordered with a different email? Sign in to the shop's
          own account page with that email to see those orders.</p>
      </div>
    } @else {
      <div class="list">
        @for (o of orders(); track o.orderNumber) {
          <section class="sd-card order">
            <header>
              <div>
                <h2 class="sd-num">{{ o.orderNumber }}</h2>
                <small class="sd-muted">{{ o.placedAt | date: 'd MMM y, h:mm a' }}</small>
              </div>
              <span class="status" [class]="o.status.toLowerCase()">{{ o.statusLabel }}</span>
            </header>

            <table>
              <tbody>
                @for (i of o.items; track $index) {
                  <tr>
                    <td>{{ i.quantity }} × {{ i.name }}</td>
                    <td class="num sd-num">{{ branding.money(i.lineTotal) }}</td>
                  </tr>
                }
              </tbody>
              <tfoot>
                @if (o.discount > 0) {
                  <tr class="minor"><td>Coupon {{ o.couponCode }}</td><td class="num sd-num">−{{ branding.money(o.discount) }}</td></tr>
                }
                @if (o.delivery === 'SHIP') {
                  <tr class="minor"><td>Shipping</td><td class="num sd-num">{{ branding.money(o.shipping) }}</td></tr>
                }
                <tr><td>Total paid</td><td class="num sd-num">{{ branding.money(o.total) }}</td></tr>
              </tfoot>
            </table>

            <p class="where">
              @if (o.pickup) {
                <i class="pi pi-calendar"></i> Pickup at the temple: {{ o.pickup }}
              } @else if (o.delivery === 'PICKUP') {
                <i class="pi pi-building"></i> Pickup at the temple
              } @else {
                <i class="pi pi-truck"></i> Ship to {{ o.shippingAddress }}
              }
              @if (o.trackingNumber) { <br /><span class="sd-muted">Tracking number:</span> <b class="sd-num">{{ o.trackingNumber }}</b> }
            </p>
          </section>
        }
      </div>
    }
  `,
  styles: `
    .list { display: flex; flex-direction: column; gap: 12px; max-width: 760px; }
    .order header { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px;
      h2 { margin: 0; font-size: 1.1rem; } }
    .status { font-size: 0.8rem; font-weight: 600; padding: 4px 10px; border-radius: 999px; white-space: nowrap;
      background: var(--sd-line); color: var(--sd-ink);
      &.paid, &.processing { background: #fff4e0; color: #8a5300; }
      &.ready_for_pickup, &.shipped { background: #e6f0ff; color: #1d4ed8; }
      &.completed { background: #e7f6ec; color: #1e7a3c; }
      &.cancelled { background: #fde8e8; color: #9b1c1c; } }
    table { width: 100%; border-collapse: collapse; margin-top: 12px; font-size: 0.92rem;
      td { padding: 6px 0; border-bottom: 1px solid var(--sd-line); }
      .num { text-align: right; white-space: nowrap; padding-left: 12px; }
      tfoot td { font-weight: 700; border-bottom: 0; }
      tfoot .minor td { font-weight: 400; color: var(--sd-ink-soft); } }
    .where { margin: 10px 0 0; font-size: 0.9rem; i { color: var(--sd-primary); margin-right: 4px; } }
  `,
})
export class Orders implements OnInit {
  private readonly http = inject(HttpClient);
  protected readonly auth = inject(AuthService);
  protected readonly branding = inject(BrandingService);

  protected readonly orders = signal<MyOrder[] | null>(null);

  ngOnInit(): void {
    this.http.get<MyOrder[]>('/api/me/orders').subscribe({
      next: (o) => this.orders.set(o),
      error: () => this.orders.set([]),
    });
  }

  protected shop(): void {
    void openExternal(siteUrl('/gift-shop')!);
  }
}
