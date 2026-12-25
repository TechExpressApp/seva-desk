import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { CurrencyPipe } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { Textarea } from 'primeng/textarea';
import { openExternal } from '../../core/native';

interface Room { id: string; name: string; description: string | null; pricePerNight: number; maxGuests: number }
interface Overview { rooms: Room[]; checkInTime: string; checkOutTime: string; currency: string }
type Status = 'REQUESTED' | 'APPROVED' | 'CONFIRMED' | 'REJECTED' | 'CANCELLED';
interface Booking {
  id: string; roomName: string; guests: number; checkIn: string; checkOut: string; nights: number; amount: number;
  status: Status; staffNote: string | null; refunded: number | null;
}
interface Day { iso: string; n: number; taken: boolean; past: boolean; blank: boolean }

const STATUS: Record<Status, { label: string; cls: string; help: string }> = {
  REQUESTED: { label: 'Waiting for approval', cls: 'wait', help: "We'll email you once the temple has looked at your request." },
  APPROVED: { label: 'Approved: please pay', cls: 'pay', help: 'Pay to confirm your booking. The room is held for you until then.' },
  CONFIRMED: { label: 'Confirmed', cls: 'ok', help: 'Check-in instructions come by email the day before you arrive.' },
  REJECTED: { label: 'Not available', cls: 'no', help: '' },
  CANCELLED: { label: 'Cancelled', cls: 'no', help: '' },
};

/** Days ahead a room can be booked (as on the server). */
const DAYS_AHEAD = 365;

/** Local yyyy-mm-dd, without time zone surprises. */
function iso(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}
function parse(s: string): Date {
  const [y, m, d] = s.split('-').map(Number);
  return new Date(y, m - 1, d);
}
function addDays(s: string, n: number): string {
  const d = parse(s);
  d.setDate(d.getDate() + n);
  return iso(d);
}

/**
 * The guest house in the app: pick a room, pick the dates on its calendar (taken nights are crossed out), and send
 * a request. Staff approve it; the devotee then pays on Stripe here, and gets the check-in instructions by email.
 */
@Component({
  selector: 'sd-guesthouse',
  imports: [CurrencyPipe, FormsModule, Button, InputNumber, InputText, Textarea],
  template: `
    <section class="sd-card">
      <h2>Guest house</h2>
      @if (overview(); as o) {
        <p class="sd-muted">Check-in from {{ time(o.checkInTime) }}, check-out by {{ time(o.checkOutTime) }}.
          Choose a room and your dates, and send a request. Once the temple approves it, you pay here to confirm.</p>
        @if (!o.rooms.length) {
          <p class="sd-muted">No rooms are open for booking right now. Please check back soon.</p>
        }
        <div class="rooms">
          @for (r of o.rooms; track r.id) {
            <button type="button" class="room" [class.on]="room()?.id === r.id" (click)="pick(r)">
              <b>{{ r.name }}</b>
              <span class="price">{{ r.pricePerNight | currency: o.currency }} <small>/ night</small></span>
              <small class="sd-muted">Up to {{ r.maxGuests }} {{ r.maxGuests === 1 ? 'guest' : 'guests' }}</small>
              @if (r.description) { <small class="desc">{{ r.description }}</small> }
            </button>
          }
        </div>
      } @else {
        <p class="sd-muted">Loading…</p>
      }
    </section>

    @if (room(); as r) {
      <section class="sd-card">
        <h2>{{ r.name }}: choose your dates</h2>
        <p class="sd-muted">{{ !checkIn() ? 'Tap your check-in day.' : !checkOut() ? 'Now tap your check-out day.' : 'Tap a day to start again.' }}
          Crossed-out nights are taken.</p>
        <div class="month-bar">
          <p-button icon="pi pi-chevron-left" [text]="true" [rounded]="true" ariaLabel="Previous month" [disabled]="monthIndex() === 0" (onClick)="monthIndex.set(monthIndex() - 1)" />
          <b>{{ monthLabel() }}</b>
          <p-button icon="pi pi-chevron-right" [text]="true" [rounded]="true" ariaLabel="Next month" [disabled]="monthIndex() >= 12" (onClick)="monthIndex.set(monthIndex() + 1)" />
        </div>
        <div class="cal" role="grid">
          @for (w of weekdays; track w) { <span class="wd">{{ w }}</span> }
          @for (d of days(); track $index) {
            @if (d.blank) {
              <span></span>
            } @else {
              <button type="button" class="day" [class.taken]="d.taken" [class.in]="d.iso === checkIn()" [class.out]="d.iso === checkOut()"
                      [class.range]="inRange(d.iso)" [disabled]="d.past || !selectable(d)" (click)="tap(d)"
                      [attr.aria-label]="d.iso + (d.taken ? ', taken' : '')">{{ d.n }}</button>
            }
          }
        </div>

        @if (checkIn() && checkOut()) {
          <div class="sd-form request">
            <p class="full summary">
              <b>{{ longDate(checkIn()!) }} → {{ longDate(checkOut()!) }}</b><br />
              {{ nights() }} {{ nights() === 1 ? 'night' : 'nights' }} × {{ r.pricePerNight | currency: overview()!.currency }} =
              <b>{{ nights() * r.pricePerNight | currency: overview()!.currency }}</b>
            </p>
            <label>Guests <p-inputnumber [(ngModel)]="guests" [min]="1" [max]="r.maxGuests" [showButtons]="true" fluid /></label>
            <label>Phone <input pInputText type="tel" [(ngModel)]="phone" maxlength="30" placeholder="So we can reach you" fluid /></label>
            <label class="full">Note for the temple <textarea pTextarea [(ngModel)]="note" rows="2" maxlength="1000"
              placeholder="e.g. arrival time, who is coming" fluid></textarea></label>
            <div class="full actions">
              <p-button label="Send request" icon="pi pi-send" [loading]="sending()" (onClick)="send()" />
            </div>
          </div>
        }
      </section>
    }

    <section class="sd-card">
      <h2>My bookings</h2>
      @if (bookings() === null) {
        <p class="sd-muted">Loading…</p>
      } @else if (!bookings()!.length) {
        <p class="sd-muted">You have no guest house bookings yet.</p>
      } @else {
        <ul class="list">
          @for (b of bookings()!; track b.id) {
            <li>
              <span class="what">
                <b>{{ b.roomName }}</b>
                <small>{{ longDate(b.checkIn) }} → {{ longDate(b.checkOut) }} · {{ b.nights }} {{ b.nights === 1 ? 'night' : 'nights' }}
                  · {{ b.guests }} {{ b.guests === 1 ? 'guest' : 'guests' }} · {{ b.amount | currency: currency() }}</small>
                @if (status(b).help) { <small class="sd-muted">{{ status(b).help }}</small> }
                @if (b.staffNote && (b.status === 'REJECTED' || b.status === 'CANCELLED')) { <small class="sd-muted">{{ b.staffNote }}</small> }
                @if (b.refunded) { <small class="sd-muted">Refunded {{ b.refunded | currency: currency() }}</small> }
              </span>
              <span class="side">
                <span class="tag" [class]="status(b).cls">{{ status(b).label }}</span>
                @if (b.status === 'APPROVED' && b.checkIn >= today) {
                  <p-button label="Pay" icon="pi pi-credit-card" size="small" [loading]="paying() === b.id" (onClick)="pay(b)" />
                }
              </span>
            </li>
          }
        </ul>
      }
    </section>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 14px; max-width: 760px; }
    h2 { margin: 0 0 8px; }
    .rooms { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 10px; margin-top: 10px; }
    .room { text-align: left; display: flex; flex-direction: column; gap: 3px; padding: 12px; border-radius: 10px; cursor: pointer;
      border: 1px solid var(--sd-line); background: var(--sd-surface); font: inherit; color: inherit;
      &.on { border-color: var(--sd-primary); background: var(--sd-soft); box-shadow: 0 0 0 1px var(--sd-primary); }
      .price { color: var(--sd-primary); font-weight: 600; small { font-weight: 400; color: var(--sd-ink-soft); } }
      .desc { white-space: pre-line; } }
    .month-bar { display: flex; align-items: center; justify-content: space-between; max-width: 380px; }
    .cal { display: grid; grid-template-columns: repeat(7, 1fr); gap: 4px; max-width: 380px; }
    .wd { text-align: center; font-size: 0.72rem; color: var(--sd-ink-soft); text-transform: uppercase; }
    .day { aspect-ratio: 1; border-radius: 8px; border: 1px solid var(--sd-line); background: var(--sd-surface); cursor: pointer;
      font: inherit; color: inherit;
      &:disabled { cursor: default; opacity: 0.4; }
      &.taken { text-decoration: line-through; background: #f3ece2; color: var(--sd-ink-soft); }
      &.range { background: var(--sd-soft); border-color: var(--sd-accent); }
      &.in, &.out { background: var(--sd-primary); color: #fff; border-color: var(--sd-primary); opacity: 1; text-decoration: none; } }
    .request { margin-top: 14px; }
    .summary { margin: 0; }
    .actions { display: flex; justify-content: flex-end; }
    .list { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px;
      li { display: flex; align-items: center; gap: 12px; padding: 10px; border-radius: 10px; border: 1px solid var(--sd-line); } }
    .what { flex: 1; display: flex; flex-direction: column; min-width: 0; gap: 2px; }
    .side { display: flex; flex-direction: column; align-items: flex-end; gap: 6px; }
    .tag { font-size: 0.72rem; padding: 2px 8px; border-radius: 999px; white-space: nowrap;
      &.wait { background: #fdf1dc; color: var(--sd-warn); } &.pay { background: var(--sd-soft); color: var(--sd-primary); }
      &.ok { background: #e8f4ec; color: var(--sd-good); } &.no { background: #f1ece6; color: var(--sd-ink-soft); } }
  `,
})
export class GuestHouse implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly today = iso(new Date());
  protected readonly weekdays = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

  protected readonly overview = signal<Overview | null>(null);
  protected readonly bookings = signal<Booking[] | null>(null);
  protected readonly room = signal<Room | null>(null);
  /** room id → taken nights (yyyy-mm-dd), for the next year */
  private readonly taken = signal<Record<string, string[]>>({});
  protected readonly monthIndex = signal(0);
  protected readonly checkIn = signal<string | null>(null);
  protected readonly checkOut = signal<string | null>(null);
  protected readonly sending = signal(false);
  protected readonly paying = signal<string | null>(null);

  protected guests = 1;
  protected phone = '';
  protected note = '';

  protected readonly currency = computed(() => this.overview()?.currency ?? 'USD');
  private readonly takenSet = computed(() => new Set(this.taken()[this.room()?.id ?? ''] ?? []));
  private readonly lastDay = addDays(this.today, DAYS_AHEAD);

  protected readonly monthStart = computed(() => {
    const d = new Date();
    return new Date(d.getFullYear(), d.getMonth() + this.monthIndex(), 1);
  });
  protected readonly monthLabel = computed(() => this.monthStart().toLocaleDateString('en-US', { month: 'long', year: 'numeric' }));
  protected readonly days = computed<Day[]>(() => {
    const start = this.monthStart();
    const out: Day[] = [];
    for (let i = 0; i < start.getDay(); i++) out.push({ iso: '', n: 0, taken: false, past: false, blank: true });
    const taken = this.takenSet();
    for (let d = new Date(start); d.getMonth() === start.getMonth(); d.setDate(d.getDate() + 1)) {
      const s = iso(d);
      out.push({ iso: s, n: d.getDate(), taken: taken.has(s), past: s < this.today || s > this.lastDay, blank: false });
    }
    return out;
  });
  protected readonly nights = computed(() => {
    const a = this.checkIn(), b = this.checkOut();
    return a && b ? Math.round((parse(b).getTime() - parse(a).getTime()) / 86_400_000) : 0;
  });

  ngOnInit(): void {
    if (this.route.snapshot.queryParamMap.get('paid')) {
      this.toast.add({ severity: 'success', summary: 'Thank you!', detail: 'Your payment went through. A confirmation email is on its way.', life: 8000 });
      this.router.navigate([], { queryParams: {}, replaceUrl: true });
    }
    this.http.get<Overview>('/api/me/guesthouse').subscribe({
      next: (o) => {
        this.overview.set(o);
        if (o.rooms.length === 1) this.pick(o.rooms[0]);
      },
      error: () => this.overview.set({ rooms: [], checkInTime: '15:00', checkOutTime: '11:00', currency: 'USD' }),
    });
    this.loadAvailability();
    this.loadBookings();
  }

  private loadAvailability(): void {
    this.http.get<{ taken: Record<string, string[]> }>('/api/me/guesthouse/availability', { params: { from: this.today, to: this.lastDay } })
      .subscribe({ next: (a) => this.taken.set(a.taken), error: () => this.taken.set({}) });
  }

  private loadBookings(): void {
    this.http.get<Booking[]>('/api/me/guesthouse/bookings').subscribe({
      next: (b) => this.bookings.set(b),
      error: () => this.bookings.set([]),
    });
  }

  protected pick(r: Room): void {
    this.room.set(r);
    this.checkIn.set(null);
    this.checkOut.set(null);
    this.guests = Math.min(this.guests, r.maxGuests);
  }

  /** A check-in day must be a free night; a check-out day must follow free nights from check-in (it may be taken itself). */
  protected selectable(d: Day): boolean {
    const a = this.checkIn();
    if (!a || this.checkOut() || d.iso <= a) return !d.taken;
    return this.freeBetween(a, d.iso) || !d.taken;
  }

  protected tap(d: Day): void {
    const a = this.checkIn();
    if (!a || this.checkOut() || d.iso <= a || !this.freeBetween(a, d.iso)) {
      if (d.taken) return;
      this.checkIn.set(d.iso);
      this.checkOut.set(null);
      return;
    }
    if (this.nightsBetween(a, d.iso) > 30) {
      this.toast.add({ severity: 'warn', summary: 'A stay can be up to 30 nights.' });
      return;
    }
    this.checkOut.set(d.iso);
  }

  protected inRange(s: string): boolean {
    const a = this.checkIn(), b = this.checkOut();
    return !!a && !!b && s > a && s < b;
  }

  private freeBetween(a: string, b: string): boolean {
    const taken = this.takenSet();
    for (let s = a; s < b; s = addDays(s, 1)) if (taken.has(s)) return false;
    return true;
  }

  private nightsBetween(a: string, b: string): number {
    return Math.round((parse(b).getTime() - parse(a).getTime()) / 86_400_000);
  }

  async send(): Promise<void> {
    const r = this.room();
    if (!r || !this.checkIn() || !this.checkOut()) return;
    this.sending.set(true);
    try {
      await firstValueFrom(this.http.post('/api/me/guesthouse/bookings', {
        roomId: r.id, checkIn: this.checkIn(), checkOut: this.checkOut(), guests: this.guests,
        phone: this.phone.trim() || null, note: this.note.trim() || null,
      }));
      this.toast.add({ severity: 'success', summary: 'Request sent', detail: "We'll email you once it is approved.", life: 6000 });
      this.checkIn.set(null);
      this.checkOut.set(null);
      this.note = '';
      this.loadAvailability();
      this.loadBookings();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: this.problem(e) });
      this.loadAvailability();
    } finally {
      this.sending.set(false);
    }
  }

  async pay(b: Booking): Promise<void> {
    this.paying.set(b.id);
    try {
      const res = await firstValueFrom(this.http.post<{ url: string }>(`/api/me/guesthouse/bookings/${b.id}/pay`, {}));
      await openExternal(res.url);
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: this.problem(e) });
      this.loadBookings();
    } finally {
      this.paying.set(null);
    }
  }

  protected status(b: Booking) { return STATUS[b.status]; }

  protected longDate(s: string): string {
    return parse(s).toLocaleDateString('en-US', { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
  }

  protected time(t: string): string {
    const [h, m] = t.split(':').map(Number);
    return `${((h + 11) % 12) + 1}:${String(m).padStart(2, '0')} ${h < 12 ? 'AM' : 'PM'}`;
  }

  private problem(e: unknown): string {
    const err = e as HttpErrorResponse;
    return err.error?.detail ?? (err.error?.errors ? 'Please check the form.' : 'Please try again.');
  }
}
