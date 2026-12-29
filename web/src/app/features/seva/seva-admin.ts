import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable, firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { MultiSelect } from 'primeng/multiselect';
import { Select } from 'primeng/select';
import { Textarea } from 'primeng/textarea';
import { BrandingService } from '../../core/branding.service';

type Place = 'TEMPLE' | 'HOME' | 'EITHER';
type Status = 'REQUESTED' | 'APPROVED' | 'PAID' | 'DECLINED' | 'CANCELLED';
type Tab = 'bookings' | 'services' | 'priests';

interface Service {
  id: string; name: string; description: string | null; durationMinutes: number; price: number; place: Place;
  active: boolean; sortOrder: number;
}
interface Hours { weekday: number; starts: string; ends: string }
interface TimeOff { from: string; to: string; note: string | null }
interface Priest {
  id: string; name: string; phone: string | null; email: string | null; languages: string | null; about: string | null;
  active: boolean; serviceIds: string[]; hours: Hours[]; timeOff: TimeOff[];
}
interface Booking {
  id: string; serviceId: string; serviceName: string; priestId: string | null; priestName: string | null; name: string;
  email: string; phone: string; date: string; starts: string; ends: string; place: 'TEMPLE' | 'HOME'; address: string | null;
  gotra: string | null; nakshatra: string | null; note: string | null; amount: number; status: Status;
  staffNote: string | null; paidAt: string | null; refunded: number; createdAt: string;
}
interface Overview { services: Service[]; priests: Priest[]; paymentsEnabled: boolean; websiteUrl: string }

const LABEL: Record<Status, string> = {
  REQUESTED: 'To confirm', APPROVED: 'Confirmed, not paid', PAID: 'Paid', DECLINED: 'Declined', CANCELLED: 'Cancelled',
};
const PLACES: { value: Place; label: string }[] = [
  { value: 'EITHER', label: 'At the temple or at home' },
  { value: 'TEMPLE', label: 'At the temple only' },
  { value: 'HOME', label: "At the devotee's home only" },
];
const DAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

function blankService(): Omit<Service, 'id'> {
  return { name: '', description: '', durationMinutes: 60, price: 0, place: 'EITHER', active: true, sortOrder: 0 };
}
function blankPriest(): Omit<Priest, 'id'> {
  return { name: '', phone: '', email: '', languages: '', about: '', active: true, serviceIds: [], hours: [], timeOff: [] };
}

/**
 * Priest / Pujari services for staff: confirm or decline what visitors ask for on the website (confirming can change
 * the priest or the price; the visitor then pays online), cancel with a refund, and set up the services and the
 * priests with their weekly hours and days off.
 */
@Component({
  selector: 'sd-seva-admin',
  imports: [DatePipe, FormsModule, Button, Checkbox, Dialog, InputNumber, InputText, MultiSelect, Select, Textarea],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Priest / Pujari service</h1>
        <p>Visitors choose a service and a free time on the website. Confirm the request and they get an email with a link
          to pay; paying completes the booking, and the priest is emailed the details.
          @if (overview(); as o) { <a [href]="o.websiteUrl" target="_blank" rel="noopener">See the website page</a> }</p>
      </div>
    </div>
    @if (overview() && !overview()!.paymentsEnabled) {
      <p class="sd-error">Online payments (Stripe) aren't set up yet, so visitors can't pay. Services with a price of 0 still work.</p>
    }

    <div class="tabs" role="tablist">
      @for (t of tabs; track t.value) {
        <button type="button" role="tab" [class.on]="tab() === t.value" [attr.aria-selected]="tab() === t.value" (click)="go(t.value)">
          {{ t.label }} @if (t.value === 'bookings' && waiting()) { <span class="count">{{ waiting() }}</span> }
        </button>
      }
    </div>

    @switch (tab()) {
      @case ('bookings') {
        <section class="sd-card">
          <div class="filters">
            @for (f of filters; track f.value) {
              <button type="button" [class.on]="filter() === f.value" (click)="filter.set(f.value); loadBookings()">{{ f.label }}</button>
            }
          </div>
          @if (bookings() === null) {
            <p class="sd-muted">Loading…</p>
          } @else if (!bookings()!.length) {
            <p class="sd-muted">{{ filter() === 'REQUESTED' ? 'No requests are waiting.' : 'No bookings.' }}</p>
          } @else {
            <ul class="bookings">
              @for (b of bookings()!; track b.id) {
                <li>
                  <div class="main">
                    <b>{{ b.serviceName }}</b> <span class="tag" [class]="b.status.toLowerCase()">{{ label(b.status) }}</span>
                    <div>{{ day(b.date) }}, {{ time(b.starts) }} – {{ time(b.ends) }} · {{ b.priestName ?? 'No priest' }}
                      · {{ b.place === 'HOME' ? 'At ' + b.address : 'At the temple' }} · <b>{{ branding.money(b.amount) }}</b></div>
                    <small>{{ b.name }} · {{ b.email }} · {{ b.phone }}</small>
                    @if (b.gotra || b.nakshatra) {
                      <small class="sd-muted">@if (b.gotra) { Gotra: {{ b.gotra }} } @if (b.gotra && b.nakshatra) { · } @if (b.nakshatra) { Nakshatra: {{ b.nakshatra }} }</small>
                    }
                    @if (b.note) { <small>Note: {{ b.note }}</small> }
                    <small class="sd-muted">asked {{ b.createdAt | date: 'MMM d, h:mm a' }}
                      @if (b.paidAt) { · paid {{ b.paidAt | date: 'MMM d' }} }
                      @if (b.refunded) { · refunded {{ branding.money(b.refunded) }} }
                      @if (b.staffNote) { · {{ b.staffNote }} }</small>
                  </div>
                  <div class="acts">
                    @if (b.status === 'REQUESTED') {
                      <p-button label="Confirm" size="small" icon="pi pi-check" (onClick)="openDecide(b, 'approve')" />
                      <p-button label="Decline" size="small" severity="secondary" [outlined]="true" (onClick)="openDecide(b, 'decline')" />
                    }
                    @if (b.status === 'APPROVED' || b.status === 'PAID') {
                      <p-button label="Cancel" size="small" severity="danger" [text]="true" (onClick)="openDecide(b, 'cancel')" />
                    }
                  </div>
                </li>
              }
            </ul>
          }
        </section>
      }

      @case ('services') {
        <section class="sd-card">
          <div class="row-head"><h2>Services</h2><p-button label="Add service" icon="pi pi-plus" size="small" (onClick)="editService(null)" /></div>
          @if (!services().length) {
            <p class="sd-muted">No services yet. Add the pujas and ceremonies your priests perform, with a price and how long each takes.</p>
          }
          <ul class="bookings">
            @for (s of services(); track s.id) {
              <li [class.off]="!s.active">
                <div class="main">
                  <b>{{ s.name }}</b> @if (!s.active) { <span class="tag cancelled">not offered</span> }
                  <div>{{ branding.money(s.price) }} · {{ duration(s.durationMinutes) }} · {{ placeLabel(s.place) }}</div>
                  @if (s.description) { <small class="sd-muted">{{ s.description }}</small> }
                </div>
                <div class="acts">
                  <p-button icon="pi pi-pencil" size="small" [text]="true" [ariaLabel]="'Edit ' + s.name" (onClick)="editService(s)" />
                  <p-button icon="pi pi-trash" size="small" [text]="true" severity="danger" [ariaLabel]="'Delete ' + s.name" (onClick)="deleteService(s)" />
                </div>
              </li>
            }
          </ul>
        </section>
      }

      @case ('priests') {
        <section class="sd-card">
          <div class="row-head"><h2>Priests</h2><p-button label="Add priest" icon="pi pi-plus" size="small" (onClick)="editPriest(null)" /></div>
          @if (!priests().length) {
            <p class="sd-muted">No priests yet. Add each priest with the days and hours they are available; visitors can only book those times.</p>
          }
          <ul class="bookings">
            @for (p of priests(); track p.id) {
              <li [class.off]="!p.active">
                <div class="main">
                  <b>{{ p.name }}</b> @if (!p.active) { <span class="tag cancelled">not taking bookings</span> }
                  <small class="sd-muted">@if (p.languages) { {{ p.languages }} · } {{ p.email }} @if (p.phone) { · {{ p.phone }} }</small>
                  <small>Performs: {{ p.serviceIds.length ? serviceNames(p.serviceIds) : 'all services' }}</small>
                  @if (p.hours.length) {
                    <small>Available: {{ hoursText(p) }}</small>
                  } @else {
                    <small class="sd-error">No hours set: visitors can't book this priest.</small>
                  }
                  @for (t of p.timeOff; track $index) {
                    <small class="sd-muted">Away {{ day(t.from) }}@if (t.to !== t.from) { – {{ day(t.to) }} }@if (t.note) { ({{ t.note }}) }</small>
                  }
                </div>
                <div class="acts">
                  <p-button icon="pi pi-pencil" size="small" [text]="true" [ariaLabel]="'Edit ' + p.name" (onClick)="editPriest(p)" />
                  <p-button icon="pi pi-trash" size="small" [text]="true" severity="danger" [ariaLabel]="'Delete ' + p.name" (onClick)="deletePriest(p)" />
                </div>
              </li>
            }
          </ul>
        </section>
      }
    }

    <!-- service -->
    <p-dialog [header]="serviceId() ? 'Edit service' : 'Add service'" [visible]="serviceOpen()" (visibleChange)="serviceOpen.set($event)"
              [modal]="true" [style]="{ width: 'min(560px, 96vw)' }">
      <div class="sd-form">
        <label class="full">Name <input pInputText [(ngModel)]="sf.name" maxlength="120" placeholder="e.g. Satyanarayan Puja" fluid /></label>
        <label>Price <p-inputnumber [(ngModel)]="sf.price" mode="currency" [currency]="currency()" [min]="0" fluid /></label>
        <label>Length (minutes) <p-inputnumber [(ngModel)]="sf.durationMinutes" [min]="15" [max]="720" [step]="15" [showButtons]="true" fluid /></label>
        <label class="full">Where
          <p-select [options]="places" optionLabel="label" optionValue="value" [(ngModel)]="sf.place" appendTo="body" fluid />
        </label>
        <label class="full">Description (shown on the website)
          <textarea pTextarea [(ngModel)]="sf.description" rows="3" maxlength="2000" fluid></textarea>
        </label>
        <label>Order on the website <p-inputnumber [(ngModel)]="sf.sortOrder" [showButtons]="true" fluid /></label>
        <label class="check"><p-checkbox [(ngModel)]="sf.active" [binary]="true" /> Offered (shown on the website)</label>
      </div>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="serviceOpen.set(false)" />
        <p-button label="Save" [loading]="busy() === 'service'" (onClick)="saveService()" />
      </ng-template>
    </p-dialog>

    <!-- priest -->
    <p-dialog [header]="priestId() ? 'Edit priest' : 'Add priest'" [visible]="priestOpen()" (visibleChange)="priestOpen.set($event)"
              [modal]="true" [style]="{ width: 'min(720px, 96vw)' }">
      <div class="sd-form">
        <label>Name <input pInputText [(ngModel)]="pf.name" maxlength="120" fluid /></label>
        <label>Languages <input pInputText [(ngModel)]="pf.languages" maxlength="200" placeholder="e.g. Hindi, Telugu, English" fluid /></label>
        <label>Email (gets the details of paid bookings) <input pInputText type="email" [(ngModel)]="pf.email" maxlength="254" fluid /></label>
        <label>Phone <input pInputText [(ngModel)]="pf.phone" maxlength="30" fluid /></label>
        <label class="full">About (shown on the website) <input pInputText [(ngModel)]="pf.about" maxlength="1000" fluid /></label>
        <label class="full">Services they perform
          <p-multiselect [options]="services()" optionLabel="name" optionValue="id" [(ngModel)]="pf.serviceIds" display="chip"
                         placeholder="All services" appendTo="body" fluid />
        </label>
        <label class="check full"><p-checkbox [(ngModel)]="pf.active" [binary]="true" /> Taking bookings</label>
      </div>

      <h3 class="sub">Weekly hours</h3>
      <p class="sd-muted small">Visitors can book a service that fits fully inside these hours. Add more than one row for a day with a break.</p>
      @for (h of pf.hours; track $index) {
        <div class="line">
          <p-select [options]="days" optionLabel="label" optionValue="value" [(ngModel)]="h.weekday" appendTo="body" ariaLabel="Day" />
          <input pInputText type="time" [(ngModel)]="h.starts" aria-label="From" />
          <span>to</span>
          <input pInputText type="time" [(ngModel)]="h.ends" aria-label="To" />
          <p-button icon="pi pi-times" [text]="true" severity="secondary" ariaLabel="Remove these hours" (onClick)="pf.hours.splice($index, 1)" />
        </div>
      }
      <p-button label="Add hours" icon="pi pi-plus" size="small" [text]="true" (onClick)="addHours()" />

      <h3 class="sub">Days off</h3>
      @for (t of pf.timeOff; track $index) {
        <div class="line">
          <input pInputText type="date" [(ngModel)]="t.from" aria-label="First day" />
          <span>to</span>
          <input pInputText type="date" [(ngModel)]="t.to" aria-label="Last day" />
          <input pInputText [(ngModel)]="t.note" maxlength="200" placeholder="Note (optional)" aria-label="Note" />
          <p-button icon="pi pi-times" [text]="true" severity="secondary" ariaLabel="Remove these days off" (onClick)="pf.timeOff.splice($index, 1)" />
        </div>
      }
      <p-button label="Add days off" icon="pi pi-plus" size="small" [text]="true" (onClick)="pf.timeOff.push({ from: today, to: today, note: '' })" />
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="priestOpen.set(false)" />
        <p-button label="Save" [loading]="busy() === 'priest'" (onClick)="savePriest()" />
      </ng-template>
    </p-dialog>

    <!-- confirm / decline / cancel -->
    <p-dialog [header]="decideHeader()" [visible]="!!deciding()" (visibleChange)="!$event && deciding.set(null)"
              [modal]="true" [style]="{ width: 'min(520px, 96vw)' }">
      @if (deciding(); as d) {
        <p><b>{{ d.booking.serviceName }}</b> for {{ d.booking.name }}<br />
          {{ day(d.booking.date) }}, {{ time(d.booking.starts) }} – {{ time(d.booking.ends) }}</p>
        @if (d.action === 'approve') {
          <label class="field">Priest
            <p-select [options]="priestChoices(d.booking)" optionLabel="name" optionValue="id" [(ngModel)]="decidePriest" appendTo="body" fluid />
          </label>
          <label class="field">Price
            <p-inputnumber [(ngModel)]="decideAmount" mode="currency" [currency]="currency()" [min]="0" fluid />
          </label>
          <p class="sd-muted small">{{ decideAmount ? 'They get an email with a link to pay ' + branding.money(decideAmount) + '; paying completes the booking.'
            : 'With nothing to pay, the booking is complete as soon as you confirm.' }}</p>
        }
        @if (d.action === 'cancel' && d.booking.status === 'PAID' && d.booking.paidAt) {
          <label class="field">Refund
            <p-inputnumber [(ngModel)]="refund" mode="currency" [currency]="currency()" [min]="0" [max]="d.booking.amount" fluid />
            <small class="sd-muted">Up to {{ branding.money(d.booking.amount) }}; Stripe refunds it straight away. 0 for no refund.</small>
          </label>
        }
        <label class="field">{{ d.action === 'approve' ? 'Note to the devotee (optional)' : 'Reason (sent to the devotee)' }}
          <textarea pTextarea [(ngModel)]="note" rows="3" maxlength="1000" fluid></textarea>
        </label>
      }
      <ng-template #footer>
        <p-button label="Back" [text]="true" severity="secondary" (onClick)="deciding.set(null)" />
        <p-button [label]="deciding()?.action === 'approve' ? 'Confirm' : deciding()?.action === 'decline' ? 'Decline' : 'Cancel booking'"
                  [severity]="deciding()?.action === 'approve' ? 'primary' : 'danger'" [loading]="busy() === 'decide'" (onClick)="decide()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .tabs, .filters { display: flex; gap: 6px; flex-wrap: wrap; margin-bottom: 12px;
      button { border: 1px solid var(--sd-line); background: var(--sd-surface); border-radius: 999px; padding: 5px 14px; cursor: pointer;
        font: inherit; color: inherit; &.on { background: var(--sd-primary); border-color: var(--sd-primary); color: #fff; } } }
    .filters button { padding: 3px 12px; font-size: 0.85rem; }
    .count { display: inline-block; min-width: 18px; padding: 0 5px; border-radius: 999px; background: var(--sd-accent); color: #fff;
      font-size: 0.72rem; margin-left: 4px; }
    .bookings { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px;
      li { display: flex; gap: 12px; padding: 10px 12px; border: 1px solid var(--sd-line); border-radius: 10px; align-items: flex-start; }
      li.off { opacity: 0.65; }
      .main { flex: 1; display: flex; flex-direction: column; gap: 2px; min-width: 0; }
      .acts { display: flex; gap: 6px; flex-wrap: wrap; justify-content: flex-end; } }
    .tag { font-size: 0.72rem; padding: 1px 8px; border-radius: 999px; margin-left: 4px; white-space: nowrap; }
    .tag.requested { background: #fdf1dc; color: var(--sd-warn); } .tag.approved { background: var(--sd-soft); color: var(--sd-primary); }
    .tag.paid { background: #e8f4ec; color: var(--sd-good); } .tag.declined, .tag.cancelled { background: #f1ece6; color: var(--sd-ink-soft); }
    .row-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; h2 { margin: 0; } }
    .check { flex-direction: row !important; align-items: center; gap: 8px !important; }
    .field { display: flex; flex-direction: column; gap: 4px; margin-top: 10px; font-size: 0.85rem; color: var(--sd-ink-soft); }
    .sub { margin: 18px 0 4px; font-size: 0.95rem; }
    .small { font-size: 0.82rem; }
    .line { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; margin-bottom: 6px;
      input[type='time'] { width: 130px; } input[type='date'] { width: 160px; } }
  `,
})
export class SevaAdmin implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);

  protected readonly tabs: { value: Tab; label: string }[] = [
    { value: 'bookings', label: 'Bookings' },
    { value: 'services', label: 'Services' },
    { value: 'priests', label: 'Priests & availability' },
  ];
  protected readonly filters: { value: Status | 'ALL'; label: string }[] = [
    { value: 'REQUESTED', label: 'To confirm' },
    { value: 'APPROVED', label: 'Waiting for payment' },
    { value: 'PAID', label: 'Paid' },
    { value: 'ALL', label: 'All upcoming' },
  ];
  protected readonly places = PLACES;
  protected readonly days = DAYS.map((label, i) => ({ value: i + 1, label }));
  protected readonly today = new Date().toISOString().slice(0, 10);

  protected readonly tab = signal<Tab>('bookings');
  protected readonly filter = signal<Status | 'ALL'>('REQUESTED');
  protected readonly overview = signal<Overview | null>(null);
  protected readonly bookings = signal<Booking[] | null>(null);
  protected readonly waiting = signal(0);
  protected readonly busy = signal<string | null>(null);
  protected readonly currency = computed(() => this.branding.branding()?.currency ?? 'USD');
  protected readonly services = computed(() => this.overview()?.services ?? []);
  protected readonly priests = computed(() => this.overview()?.priests ?? []);

  protected readonly serviceOpen = signal(false);
  protected readonly serviceId = signal<string | null>(null);
  protected sf = blankService();
  protected readonly priestOpen = signal(false);
  protected readonly priestId = signal<string | null>(null);
  protected pf = blankPriest();

  protected readonly deciding = signal<{ booking: Booking; action: 'approve' | 'decline' | 'cancel' } | null>(null);
  protected decidePriest: string | null = null;
  protected decideAmount: number | null = null;
  protected refund: number | null = 0;
  protected note = '';
  protected readonly decideHeader = computed(() => {
    const a = this.deciding()?.action;
    return a === 'approve' ? 'Confirm the booking' : a === 'decline' ? 'Decline the request' : 'Cancel the booking';
  });

  ngOnInit(): void {
    this.loadOverview();
    this.loadBookings();
  }

  protected go(t: Tab): void {
    this.tab.set(t);
    if (t === 'bookings') this.loadBookings();
  }

  private loadOverview(): void {
    this.http.get<Overview>('/api/seva').subscribe((o) => this.overview.set(o));
  }

  loadBookings(): void {
    const f = this.filter();
    this.bookings.set(null);
    const params: Record<string, string> = f === 'ALL' ? {} : { status: f };
    this.http.get<Booking[]>('/api/seva/bookings', { params }).subscribe({
      next: (b) => this.bookings.set(b),
      error: () => this.bookings.set([]),
    });
    this.http.get<Booking[]>('/api/seva/bookings', { params: { status: 'REQUESTED' } }).subscribe((b) => this.waiting.set(b.length));
  }

  // ---- services ----
  protected editService(s: Service | null): void {
    this.serviceId.set(s?.id ?? null);
    this.sf = s ? { ...s, description: s.description ?? '' } : blankService();
    this.serviceOpen.set(true);
  }

  async saveService(): Promise<void> {
    const id = this.serviceId();
    const call = id ? this.http.put(`/api/seva/services/${id}`, this.sf) : this.http.post('/api/seva/services', this.sf);
    if (await this.run('service', call, 'Service saved')) {
      this.serviceOpen.set(false);
      this.loadOverview();
    }
  }

  async deleteService(s: Service): Promise<void> {
    if (!confirm(`Delete ${s.name}?`)) return;
    if (await this.run(s.id, this.http.delete(`/api/seva/services/${s.id}`), 'Service deleted')) this.loadOverview();
  }

  // ---- priests ----
  protected editPriest(p: Priest | null): void {
    this.priestId.set(p?.id ?? null);
    this.pf = p
      ? {
          ...p, phone: p.phone ?? '', email: p.email ?? '', languages: p.languages ?? '', about: p.about ?? '',
          serviceIds: [...p.serviceIds], hours: p.hours.map((h) => ({ ...h, starts: h.starts.slice(0, 5), ends: h.ends.slice(0, 5) })),
          timeOff: p.timeOff.map((t) => ({ ...t, note: t.note ?? '' })),
        }
      : blankPriest();
    this.priestOpen.set(true);
  }

  protected addHours(): void {
    const last = this.pf.hours[this.pf.hours.length - 1];
    this.pf.hours.push({ weekday: last ? (last.weekday % 7) + 1 : 6, starts: last?.starts ?? '09:00', ends: last?.ends ?? '13:00' });
  }

  async savePriest(): Promise<void> {
    const id = this.priestId();
    const call = id ? this.http.put(`/api/seva/priests/${id}`, this.pf) : this.http.post('/api/seva/priests', this.pf);
    if (await this.run('priest', call, 'Priest saved')) {
      this.priestOpen.set(false);
      this.loadOverview();
    }
  }

  async deletePriest(p: Priest): Promise<void> {
    if (!confirm(`Delete ${p.name}?`)) return;
    if (await this.run(p.id, this.http.delete(`/api/seva/priests/${p.id}`), 'Priest deleted')) this.loadOverview();
  }

  // ---- bookings ----
  protected openDecide(b: Booking, action: 'approve' | 'decline' | 'cancel'): void {
    this.decidePriest = b.priestId;
    this.decideAmount = b.amount;
    this.refund = b.status === 'PAID' ? b.amount : 0;
    this.note = '';
    this.deciding.set({ booking: b, action });
  }

  protected priestChoices(b: Booking): Priest[] {
    return this.priests().filter((p) => (p.active && (!p.serviceIds.length || p.serviceIds.includes(b.serviceId))) || p.id === b.priestId);
  }

  async decide(): Promise<void> {
    const d = this.deciding();
    if (!d) return;
    const base = `/api/seva/bookings/${d.booking.id}`;
    const call =
      d.action === 'approve'
        ? this.http.post(`${base}/approve`, { priestId: this.decidePriest, amount: this.decideAmount ?? 0, note: this.note || null })
        : d.action === 'decline'
          ? this.http.post(`${base}/decline`, { reason: this.note || null })
          : this.http.post(`${base}/cancel`, { reason: this.note || null, refund: this.refund ?? 0 });
    const done = d.action === 'approve' ? 'Confirmed: the devotee has been emailed' : d.action === 'decline' ? 'Request declined' : 'Booking cancelled';
    if (await this.run('decide', call, done)) {
      this.deciding.set(null);
      this.loadBookings();
    }
  }

  // ---- helpers ----
  private async run(key: string, call: Observable<unknown>, done: string): Promise<boolean> {
    this.busy.set(key);
    try {
      await firstValueFrom(call);
      this.toast.add({ severity: 'success', summary: done });
      return true;
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: (e as HttpErrorResponse).error?.detail ?? 'Please try again.' });
      return false;
    } finally {
      this.busy.set(null);
    }
  }

  protected label(s: Status): string {
    return LABEL[s];
  }

  protected placeLabel(p: Place): string {
    return PLACES.find((x) => x.value === p)?.label ?? p;
  }

  protected duration(m: number): string {
    const h = Math.floor(m / 60), r = m % 60;
    return [h ? `${h} ${h === 1 ? 'hour' : 'hours'}` : '', r ? `${r} min` : ''].filter(Boolean).join(' ');
  }

  protected serviceNames(ids: string[]): string {
    return ids.map((id) => this.services().find((s) => s.id === id)?.name).filter(Boolean).join(', ');
  }

  protected hoursText(p: Priest): string {
    return DAYS.map((d, i) => {
      const ranges = p.hours.filter((h) => h.weekday === i + 1).map((h) => `${this.time(h.starts)}–${this.time(h.ends)}`);
      return ranges.length ? `${d.slice(0, 3)} ${ranges.join(', ')}` : '';
    }).filter(Boolean).join('; ');
  }

  protected day(iso: string): string {
    const [y, m, d] = iso.split('-').map(Number);
    return new Date(y, m - 1, d).toLocaleDateString('en-US', { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
  }

  protected time(t: string): string {
    const [h, m] = t.split(':').map(Number);
    return new Date(2000, 0, 1, h, m).toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit' });
  }
}
