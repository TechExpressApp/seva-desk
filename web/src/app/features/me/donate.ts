import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { Button } from 'primeng/button';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { BrandingService } from '../../core/branding.service';
import { openExternal } from '../../core/native';
import { DonateOptions, frequencyLabel } from './me.models';

/**
 * Give by card: the same options as the website's Donate page. Payment happens on Stripe's own page (opened in the
 * browser, also from the phone apps), and the gift is recorded with a receipt number when Stripe confirms it.
 */
@Component({
  selector: 'sd-donate',
  imports: [FormsModule, Button, InputNumber, InputText],
  template: `
    <div class="sd-page-head"><div><h1>Donate</h1><p>Every offering, large or small, is seva. Thank you!</p></div></div>

    @if (opts(); as o) {
      <div class="grid">
        <section class="sd-card">
          <h2>Give by card</h2>
          @if (!o.cardEnabled) {
            <p class="sd-muted">Card giving is being set up. Meanwhile, please use one of the other ways to give.</p>
          } @else {
            @if (o.testMode) {
              <p class="test">Test mode: use card 4242 4242 4242 4242, any future date and any CVC. No real money moves.</p>
            }
            @if (o.frequencies.length > 1) {
              <fieldset class="seg">
                <legend>How often</legend>
                @for (f of o.frequencies; track f) {
                  <label [class.on]="frequency() === f">
                    <input type="radio" name="freq" [value]="f" [ngModel]="frequency()" (ngModelChange)="frequency.set($event)" />
                    {{ freq(f) }}
                  </label>
                }
              </fieldset>
            }
            <fieldset class="amounts">
              <legend>Amount</legend>
              @for (opt of o.options; track opt.index) {
                <label class="amount" [class.on]="choice() === opt.index">
                  <input type="radio" name="amount" [value]="opt.index" [ngModel]="choice()" (ngModelChange)="choice.set($event)" />
                  <span>{{ opt.label }}</span><b>{{ branding.money(opt.amount) }}</b>
                </label>
              }
              @if (o.allowOther) {
                <label class="amount" [class.on]="choice() === 'other'">
                  <input type="radio" name="amount" value="other" [ngModel]="choice()" (ngModelChange)="choice.set($event)" />
                  <span>Other amount</span>
                  <p-inputnumber [ngModel]="other()" (ngModelChange)="other.set($event); choice.set('other')" mode="currency"
                                 [currency]="o.currency" [min]="5" [max]="50000" inputId="other" placeholder="0" />
                </label>
              }
            </fieldset>
            <label class="field">In honor of / occasion (optional)
              <input pInputText [ngModel]="occasion()" (ngModelChange)="occasion.set($event)" maxlength="100" fluid /></label>
            @if (o.coverFees) {
              <label class="check">
                <input type="checkbox" [ngModel]="coverFees()" (ngModelChange)="coverFees.set($event)" />
                Add {{ fee() ? branding.money(fee()) : 'a little' }} to cover the card processing fee
              </label>
            }
            @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
            <p-button [label]="buttonLabel()" icon="pi pi-lock" (onClick)="give()" [loading]="busy()" styleClass="w-full" fluid />
            <p class="sd-muted small">You'll pay on Stripe's secure page. Card details never reach the temple's systems.</p>
          }
        </section>

        @if (o.otherWays.length) {
          <section class="sd-card">
            <h2>Other ways to give</h2>
            <ul class="ways">
              @for (w of o.otherWays; track w.label) { <li><span>{{ w.label }}</span>{{ w.detail }}</li> }
            </ul>
          </section>
        }
      </div>
    } @else {
      <p class="sd-muted">Loading…</p>
    }
  `,
  styles: `
    .grid { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr); gap: 14px; align-items: start; max-width: 960px; }
    @media (max-width: 800px) { .grid { grid-template-columns: 1fr; } }
    section { display: flex; flex-direction: column; gap: 12px; h2 { margin: 0; } }
    fieldset { border: 0; padding: 0; margin: 0; legend { font-size: 0.78rem; text-transform: uppercase; letter-spacing: 0.08em;
      color: var(--sd-ink-soft); margin-bottom: 6px; font-weight: 600; } }
    .seg { display: flex; flex-wrap: wrap; gap: 6px; label { padding: 7px 14px; border: 1px solid var(--sd-line); border-radius: 999px;
      cursor: pointer; font-size: 0.9rem; input { display: none; } &.on { background: var(--sd-primary); color: #fff; border-color: var(--sd-primary); } } }
    .amounts { display: flex; flex-direction: column; gap: 6px; }
    .amount { display: flex; align-items: center; gap: 10px; padding: 10px 12px; border: 1px solid var(--sd-line); border-radius: 10px; cursor: pointer;
      span { flex: 1; } &.on { border-color: var(--sd-primary); background: var(--sd-soft); } }
    .field { display: flex; flex-direction: column; gap: 4px; font-size: 0.85rem; color: var(--sd-ink-soft); }
    .check { display: flex; gap: 8px; align-items: flex-start; font-size: 0.92rem; }
    .test { background: #eef4ff; color: #1f3a93; padding: 10px; border-radius: 8px; font-size: 0.85rem; margin: 0; }
    .small { font-size: 0.8rem; margin: 0; text-align: center; }
    .ways { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px;
      li { display: flex; flex-direction: column; padding: 10px 12px; border: 1px solid var(--sd-line); border-radius: 10px; }
      span { font-size: 0.72rem; text-transform: uppercase; letter-spacing: 0.08em; color: var(--sd-ink-soft); font-weight: 600; } }
  `,
})
export class Donate implements OnInit {
  private readonly http = inject(HttpClient);
  protected readonly branding = inject(BrandingService);

  protected readonly opts = signal<DonateOptions | null>(null);
  protected readonly frequency = signal('ONE_TIME');
  protected readonly choice = signal<number | 'other'>(0);
  protected readonly other = signal<number | null>(null);
  protected readonly occasion = signal('');
  protected readonly coverFees = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly amount = computed(() => {
    const c = this.choice();
    if (c === 'other') return this.other() ?? 0;
    return this.opts()?.options.find((o) => o.index === c)?.amount ?? 0;
  });
  /** Stripe US pricing (2.9% + 30¢), as on the website */
  protected readonly fee = computed(() => {
    const a = this.amount();
    return a > 0 ? Math.round(((a + 0.3) / (1 - 0.029) - a) * 100) / 100 : 0;
  });
  protected readonly buttonLabel = computed(() => {
    const total = this.amount() + (this.coverFees() ? this.fee() : 0);
    const f = this.frequency();
    return total > 0 ? `Give ${this.branding.money(total)}${f === 'ONE_TIME' ? '' : ' ' + this.freq(f).toLowerCase()}` : 'Give';
  });

  ngOnInit(): void {
    this.http.get<DonateOptions>('/api/me/donate').subscribe((o) => {
      this.opts.set(o);
      this.frequency.set(o.frequencies[0] ?? 'ONE_TIME');
      this.choice.set(o.options.length ? o.options[0].index : 'other');
    });
  }

  protected freq(f: string): string {
    return frequencyLabel(f);
  }

  async give(): Promise<void> {
    const c = this.choice();
    if (c === 'other' && !(this.other() && this.other()! >= 5)) return this.error.set('Please enter an amount of at least $5.');
    this.busy.set(true);
    this.error.set(null);
    try {
      const res = await firstValueFrom(this.http.post<{ url: string }>('/api/me/donate', {
        option: c === 'other' ? null : c,
        amount: c === 'other' ? this.other() : null,
        frequency: this.frequency(),
        coverFees: this.coverFees(),
        occasion: this.occasion() || null,
      }));
      await openExternal(res.url);
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'The payment page could not be opened. Please try again.');
    } finally {
      this.busy.set(false);
    }
  }
}
