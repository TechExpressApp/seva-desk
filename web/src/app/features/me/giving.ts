import { HttpClient } from '@angular/common/http';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { Button } from 'primeng/button';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { Giving as GivingData, modeLabel } from './me.models';

/**
 * My giving: totals by year, every donation with its receipt number, and a printable yearly statement for taxes.
 * Donations are matched to the signed-in (confirmed) email.
 */
@Component({
  selector: 'sd-giving',
  imports: [DatePipe, RouterLink, Button],
  template: `
    <div class="sd-page-head no-print">
      <div><h1>My giving</h1><p>Donations recorded under {{ auth.user()?.email }}.</p></div>
      <p-button label="Donate" icon="pi pi-gift" routerLink="/donate" />
    </div>

    @if (data() === null) {
      <p class="sd-muted">Loading…</p>
    } @else if (!data()!.donations.length) {
      <div class="sd-card no-print">
        <p>No donations are recorded under <b>{{ auth.user()?.email }}</b> yet.</p>
        <p class="sd-muted">Gave by cash, check or Zelle with a different email (or none)? Ask the front desk to add your email to
          your donor record, and your history will appear here.</p>
      </div>
    } @else {
      <div class="years no-print">
        @for (y of data()!.years; track y.year) {
          <button type="button" class="sd-card year" [class.on]="y.year === year()" (click)="year.set(y.year)">
            <span class="sd-muted">{{ y.year }}</span>
            <b>{{ branding.money(y.total) }}</b>
            <small class="sd-muted">{{ y.gifts }} {{ y.gifts === 1 ? 'gift' : 'gifts' }}</small>
          </button>
        }
      </div>

      <!-- The statement: on screen as the year's list, and what gets printed -->
      <section class="sd-card statement">
        <header class="print-only">
          <h2>{{ data()!.temple }}</h2>
          @if (data()!.address) { <p>{{ data()!.address }}</p> }
          @if (data()!.taxRegistration) { <p>Tax ID: {{ data()!.taxRegistration }}</p> }
          <h3>Donation statement {{ year() }}</h3>
          <p>{{ auth.user()?.displayName }} · {{ auth.user()?.email }}</p>
        </header>
        <div class="head no-print">
          <h2>{{ year() }}</h2>
          <p-button label="Print / save as PDF" icon="pi pi-print" [outlined]="true" size="small" (onClick)="print()" />
        </div>
        <table>
          <thead><tr><th>Date</th><th>Receipt</th><th>Fund</th><th>Paid by</th><th class="num">Amount</th></tr></thead>
          <tbody>
            @for (d of rows(); track d.receiptNo) {
              <tr>
                <td>{{ d.donatedAt | date: 'd MMM y' }}</td>
                <td class="sd-num">{{ d.receiptNo }}</td>
                <td>{{ d.fund }}@if (!d.taxDeductible) { <small class="sd-muted"> (not tax-deductible)</small> }</td>
                <td>{{ mode(d.paymentMode) }}</td>
                <td class="num sd-num">{{ branding.money(d.amount) }}</td>
              </tr>
            }
          </tbody>
          <tfoot>
            <tr><td colspan="4">Total {{ year() }}</td><td class="num sd-num">{{ branding.money(total()?.total) }}</td></tr>
            @if (total() && total()!.taxDeductible !== total()!.total) {
              <tr><td colspan="4">Of which tax-deductible</td><td class="num sd-num">{{ branding.money(total()?.taxDeductible) }}</td></tr>
            }
          </tfoot>
        </table>
        <p class="print-only small">No goods or services were provided in exchange for these contributions, unless noted.
          Thank you for your generous support. Hare Krishna!</p>
      </section>
    }
  `,
  styles: `
    .years { display: grid; grid-template-columns: repeat(auto-fill, minmax(150px, 1fr)); gap: 10px; margin-bottom: 14px; max-width: 900px; }
    .year { display: flex; flex-direction: column; gap: 2px; text-align: left; font: inherit; cursor: pointer; border: 2px solid transparent;
      b { font-size: 1.3rem; color: var(--sd-primary); } &.on { border-color: var(--sd-primary); } }
    .statement { max-width: 900px; overflow-x: auto; }
    .head { display: flex; justify-content: space-between; align-items: center; h2 { margin: 0; } }
    table { width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 0.92rem; min-width: 520px;
      th, td { text-align: left; padding: 8px 6px; border-bottom: 1px solid var(--sd-line); }
      th { font-size: 0.75rem; text-transform: uppercase; letter-spacing: 0.06em; color: var(--sd-ink-soft); }
      .num { text-align: right; white-space: nowrap; }
      tfoot td { font-weight: 700; border-bottom: 0; } }
    .print-only { display: none; }
    @media print {
      .no-print { display: none !important; }
      .print-only { display: block; }
      .statement { box-shadow: none; border: 0; max-width: none; padding: 0; }
      .small { font-size: 0.8rem; margin-top: 18px; }
    }
  `,
})
export class Giving implements OnInit {
  private readonly http = inject(HttpClient);
  protected readonly auth = inject(AuthService);
  protected readonly branding = inject(BrandingService);

  protected readonly data = signal<GivingData | null>(null);
  protected readonly year = signal(new Date().getFullYear());
  protected readonly rows = computed(() =>
    (this.data()?.donations ?? []).filter((d) => new Date(d.donatedAt).getFullYear() === this.year()),
  );
  protected readonly total = computed(() => this.data()?.years.find((y) => y.year === this.year()));

  ngOnInit(): void {
    this.http.get<GivingData>('/api/me/donations').subscribe((g) => {
      this.data.set(g);
      if (g.years.length && !g.years.some((y) => y.year === this.year())) this.year.set(g.years[0].year);
    });
  }

  protected mode(m: string): string {
    return modeLabel(m, this.data()?.currency ?? 'USD');
  }

  print(): void {
    window.print();
  }
}
