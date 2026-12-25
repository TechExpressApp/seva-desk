import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { CurrencyPipe, DatePipe } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable, firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { Textarea } from 'primeng/textarea';
import { BrandingService } from '../../core/branding.service';

type Status = 'REQUESTED' | 'APPROVED' | 'CONFIRMED' | 'REJECTED' | 'CANCELLED';
type Tab = 'bookings' | 'calendar' | 'rooms' | 'settings';

interface Room {
  id: string; name: string; description: string | null; pricePerNight: number; maxGuests: number;
  instructions: string | null; active: boolean;
}
interface Settings { instructions: string | null; checkInTime: string; checkOutTime: string }
interface Booking {
  id: string; roomId: string; roomName: string; email: string; guestName: string; phone: string | null; guests: number;
  checkIn: string; checkOut: string; nights: number; amount: number; status: Status; guestNote: string | null;
  staffNote: string | null; paidAt: string | null; refunded: number | null; createdAt: string;
}
interface RoomForm { name: string; description: string; pricePerNight: number | null; maxGuests: number; instructions: string; active: boolean }

const LABEL: Record<Status, string> = {
  REQUESTED: 'Requested', APPROVED: 'Approved, not paid', CONFIRMED: 'Paid', REJECTED: 'Rejected', CANCELLED: 'Cancelled',
};
const FILTERS: { value: Status | 'OPEN' | 'ALL'; label: string }[] = [
  { value: 'REQUESTED', label: 'To approve' },
  { value: 'OPEN', label: 'Upcoming' },
  { value: 'ALL', label: 'All' },
];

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
const CAL_DAYS = 14;

/**
 * The guest house for staff: approve or reject requests (approved guests then pay on Stripe in the app), cancel and
 * refund, see who is in which room on a calendar, set up rooms and prices, and write the check-in instructions that
 * go out in the reminder email at 6 AM the day before arrival.
 */
@Component({
  selector: 'sd-guesthouse-admin',
  imports: [CurrencyPipe, DatePipe, FormsModule, Button, Checkbox, Dialog, InputNumber, InputText, Textarea],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Guest house</h1>
        <p>Devotees request a room in the app. Approve it and they get an email with a link to pay; once paid, the
          booking is confirmed, and the check-in instructions go out at 6 AM the day before they arrive.</p>
      </div>
    </div>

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
                    <b>{{ b.guestName }}</b> <span class="tag" [class]="b.status.toLowerCase()">{{ label(b.status) }}</span>
                    <div>{{ b.roomName }} · {{ day(b.checkIn) }} → {{ day(b.checkOut) }} · {{ b.nights }} {{ b.nights === 1 ? 'night' : 'nights' }}
                      · {{ b.guests }} {{ b.guests === 1 ? 'guest' : 'guests' }} · <b>{{ b.amount | currency: currency() }}</b></div>
                    <small class="sd-muted">{{ b.email }}@if (b.phone) { · {{ b.phone }} } · asked {{ b.createdAt | date: 'MMM d, h:mm a' }}
                      @if (b.paidAt) { · paid {{ b.paidAt | date: 'MMM d' }} }
                      @if (b.refunded) { · refunded {{ b.refunded | currency: currency() }} }</small>
                    @if (b.guestNote) { <small>Guest's note: {{ b.guestNote }}</small> }
                    @if (b.staffNote) { <small class="sd-muted">Staff note: {{ b.staffNote }}</small> }
                  </div>
                  <div class="acts">
                    @if (b.status === 'REQUESTED') {
                      <p-button label="Approve" size="small" icon="pi pi-check" (onClick)="openDecide(b, 'approve')" />
                      <p-button label="Reject" size="small" severity="secondary" [outlined]="true" (onClick)="openDecide(b, 'reject')" />
                    }
                    @if (b.status === 'REQUESTED' || b.status === 'APPROVED' || b.status === 'CONFIRMED') {
                      <p-button label="Cancel" size="small" severity="danger" [text]="true" (onClick)="openCancel(b)" />
                    }
                  </div>
                </li>
              }
            </ul>
          }
        </section>
      }

      @case ('calendar') {
        <section class="sd-card">
          <div class="cal-bar">
            <p-button icon="pi pi-chevron-left" [text]="true" [rounded]="true" ariaLabel="Earlier" (onClick)="shift(-7)" />
            <p-button label="Today" size="small" [text]="true" (onClick)="calStart.set(today); loadCalendar()" />
            <p-button icon="pi pi-chevron-right" [text]="true" [rounded]="true" ariaLabel="Later" (onClick)="shift(7)" />
            <b>{{ day(calStart()) }} – {{ day(calDays()[calDays().length - 1]) }}</b>
            <span class="legend"><i class="requested"></i> requested <i class="approved"></i> approved <i class="confirmed"></i> paid</span>
          </div>
          @if (!rooms().length) {
            <p class="sd-muted">Add rooms first.</p>
          } @else {
            <div class="cal-wrap">
              <table class="cal">
                <thead>
                  <tr><th></th>
                    @for (d of calDays(); track d) { <th [class.today]="d === today"><small>{{ weekday(d) }}</small><br />{{ dayNum(d) }}</th> }
                  </tr>
                </thead>
                <tbody>
                  @for (r of rooms(); track r.id) {
                    <tr>
                      <th class="rn">{{ r.name }}</th>
                      @for (d of calDays(); track d) {
                        @let b = night(r.id, d);
                        <td [class]="b ? b.status.toLowerCase() : ''" [title]="b ? b.guestName + ' · ' + label(b.status) : ''">
                          @if (b && (b.checkIn === d || d === calStart())) { <span>{{ b.guestName }}</span> }
                        </td>
                      }
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        </section>
      }

      @case ('rooms') {
        <section class="sd-card">
          <div class="row-head">
            <h2>Rooms</h2>
            <p-button label="Add room" icon="pi pi-plus" size="small" (onClick)="openRoom(null)" />
          </div>
          @if (!rooms().length) {
            <p class="sd-muted">No rooms yet. Add the rooms devotees can book, with a description and price per night.</p>
          }
          <ul class="bookings">
            @for (r of rooms(); track r.id) {
              <li>
                <div class="main">
                  <b>{{ r.name }}</b> @if (!r.active) { <span class="tag cancelled">Not bookable</span> }
                  <div>{{ r.pricePerNight | currency: currency() }} / night · up to {{ r.maxGuests }} {{ r.maxGuests === 1 ? 'guest' : 'guests' }}</div>
                  @if (r.description) { <small class="pre">{{ r.description }}</small> }
                  @if (r.instructions) { <small class="sd-muted pre">Check-in details: {{ r.instructions }}</small> }
                </div>
                <div class="acts">
                  <p-button icon="pi pi-pencil" [text]="true" [rounded]="true" ariaLabel="Edit room" (onClick)="openRoom(r)" />
                  <p-button icon="pi pi-trash" [text]="true" [rounded]="true" severity="danger" ariaLabel="Delete room" (onClick)="deleteRoom(r)" />
                </div>
              </li>
            }
          </ul>
        </section>
      }

      @case ('settings') {
        <section class="sd-card">
          <h2>Check-in</h2>
          <div class="sd-form">
            <label>Check-in from <input pInputText type="time" [(ngModel)]="s.checkInTime" fluid /></label>
            <label>Check-out by <input pInputText type="time" [(ngModel)]="s.checkOutTime" fluid /></label>
            <label class="full">Instructions for every guest
              <textarea pTextarea [(ngModel)]="s.instructions" rows="7" maxlength="8000" fluid
                placeholder="e.g. Please come to the temple office to collect your key. Parking is behind the temple. Silence after 10 PM."></textarea>
              <small class="sd-muted">Sent in the confirmation email and in the reminder the day before arrival, followed by the room's own details.</small>
            </label>
            <div class="full end"><p-button label="Save" [loading]="saving()" (onClick)="saveSettings()" /></div>
          </div>
        </section>
      }
    }

    <p-dialog [header]="roomEditing() ? 'Edit room' : 'Add room'" [visible]="roomOpen()" (visibleChange)="roomOpen.set($event)"
              [modal]="true" [style]="{ width: 'min(620px, 96vw)' }">
      <div class="sd-form">
        <label class="full">Name <input pInputText [(ngModel)]="rf.name" maxlength="120" placeholder="e.g. Room 1 (two beds)" fluid /></label>
        <label>Price per night <p-inputnumber [(ngModel)]="rf.pricePerNight" mode="currency" [currency]="currency()" [min]="0" fluid /></label>
        <label>Up to how many guests <p-inputnumber [(ngModel)]="rf.maxGuests" [min]="1" [max]="50" [showButtons]="true" fluid /></label>
        <label class="full">Description (devotees see this)
          <textarea pTextarea [(ngModel)]="rf.description" rows="3" maxlength="4000" fluid placeholder="Beds, bathroom, what is provided"></textarea></label>
        <label class="full">Check-in details for this room (only sent to confirmed guests)
          <textarea pTextarea [(ngModel)]="rf.instructions" rows="3" maxlength="4000" fluid placeholder="e.g. Second floor; key code 1234"></textarea></label>
        <label class="full check"><p-checkbox [(ngModel)]="rf.active" [binary]="true" /> Devotees can book this room</label>
        @if (formError()) { <p class="full sd-error" role="alert">{{ formError() }}</p> }
      </div>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="roomOpen.set(false)" />
        <p-button [label]="roomEditing() ? 'Save' : 'Add'" [loading]="saving()" (onClick)="saveRoom()" />
      </ng-template>
    </p-dialog>

    <p-dialog [header]="decideHeader()" [visible]="!!deciding()" (visibleChange)="!$event && deciding.set(null)"
              [modal]="true" [style]="{ width: 'min(520px, 96vw)' }">
      @if (deciding(); as d) {
        <p>{{ d.booking.guestName }} · {{ d.booking.roomName }} · {{ day(d.booking.checkIn) }} → {{ day(d.booking.checkOut) }}
          · {{ d.booking.amount | currency: currency() }}</p>
        @if (d.kind === 'approve') {
          <p class="sd-muted">They'll get an email with a link to pay {{ d.booking.amount | currency: currency() }}. The booking is confirmed once paid.</p>
        }
        @if (d.kind === 'cancel' && d.booking.status === 'CONFIRMED') {
          <label class="field">Refund to their card
            <p-inputnumber [(ngModel)]="refund" mode="currency" [currency]="currency()" [min]="0" [max]="d.booking.amount" fluid />
            <small class="sd-muted">Up to {{ d.booking.amount | currency: currency() }}. Stripe refunds it straight away; 0 for no refund.</small>
          </label>
        }
        <label class="field">{{ d.kind === 'approve' ? 'Note for the guest (optional)' : 'Reason (sent to the guest, optional)' }}
          <textarea pTextarea [(ngModel)]="decisionNote" rows="2" maxlength="1000" fluid></textarea></label>
      }
      <ng-template #footer>
        <p-button label="Back" [text]="true" severity="secondary" (onClick)="deciding.set(null)" />
        <p-button [label]="decideButton()" [severity]="deciding()?.kind === 'approve' ? 'primary' : 'danger'" [loading]="saving()" (onClick)="decide()" />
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
      .main { flex: 1; display: flex; flex-direction: column; gap: 2px; min-width: 0; }
      .acts { display: flex; gap: 6px; flex-wrap: wrap; justify-content: flex-end; } }
    .pre { white-space: pre-line; }
    .tag { font-size: 0.72rem; padding: 1px 8px; border-radius: 999px; margin-left: 4px; white-space: nowrap; }
    .tag.requested { background: #fdf1dc; color: var(--sd-warn); } .tag.approved { background: var(--sd-soft); color: var(--sd-primary); }
    .tag.confirmed { background: #e8f4ec; color: var(--sd-good); } .tag.rejected, .tag.cancelled { background: #f1ece6; color: var(--sd-ink-soft); }
    .row-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; h2 { margin: 0; } }
    .end { display: flex; justify-content: flex-end; }
    .check { flex-direction: row !important; align-items: center; gap: 8px !important; }
    .field { display: flex; flex-direction: column; gap: 4px; margin-top: 10px; font-size: 0.85rem; color: var(--sd-ink-soft); }
    .cal-bar { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-bottom: 10px; }
    .legend { margin-left: auto; font-size: 0.8rem; color: var(--sd-ink-soft); display: flex; align-items: center; gap: 4px;
      i { display: inline-block; width: 12px; height: 12px; border-radius: 3px; margin-left: 8px; } }
    .cal-wrap { overflow-x: auto; }
    .cal { border-collapse: separate; border-spacing: 2px; width: 100%; min-width: 760px; table-layout: fixed;
      th { font-weight: 500; font-size: 0.8rem; text-align: center; &.today { color: var(--sd-primary); font-weight: 700; } }
      th.rn { text-align: left; width: 140px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
      td { height: 34px; background: #f7f2ea; border-radius: 4px; font-size: 0.72rem; overflow: hidden; white-space: nowrap; padding: 0 3px;
        span { display: block; overflow: visible; } } }
    td.requested, .legend i.requested { background: #f6d9a8; }
    td.approved, .legend i.approved { background: color-mix(in srgb, var(--sd-primary) 25%, white); }
    td.confirmed, .legend i.confirmed { background: #b9dfc4; }
  `,
})
export class GuestHouseAdmin implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  private readonly branding = inject(BrandingService);

  protected readonly today = iso(new Date());
  protected readonly tabs: { value: Tab; label: string }[] = [
    { value: 'bookings', label: 'Bookings' }, { value: 'calendar', label: 'Calendar' },
    { value: 'rooms', label: 'Rooms' }, { value: 'settings', label: 'Check-in' },
  ];
  protected readonly filters = FILTERS;

  protected readonly tab = signal<Tab>('bookings');
  protected readonly filter = signal<Status | 'OPEN' | 'ALL'>('REQUESTED');
  protected readonly bookings = signal<Booking[] | null>(null);
  protected readonly waiting = signal(0);
  protected readonly rooms = signal<Room[]>([]);
  protected readonly calStart = signal(this.today);
  protected readonly calBookings = signal<Booking[]>([]);
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);

  protected readonly roomOpen = signal(false);
  protected readonly roomEditing = signal<Room | null>(null);
  protected rf: RoomForm = this.blankRoom();
  protected s: Settings = { instructions: '', checkInTime: '15:00', checkOutTime: '11:00' };

  protected readonly deciding = signal<{ booking: Booking; kind: 'approve' | 'reject' | 'cancel' } | null>(null);
  protected decisionNote = '';
  protected refund: number | null = 0;

  protected readonly currency = computed(() => this.branding.branding()?.currency ?? 'USD');
  protected readonly calDays = computed(() => Array.from({ length: CAL_DAYS }, (_, i) => addDays(this.calStart(), i)));
  /** "roomId|date" → the booking holding that night */
  private readonly nights = computed(() => {
    const map = new Map<string, Booking>();
    for (const b of this.calBookings()) {
      if (b.status !== 'REQUESTED' && b.status !== 'APPROVED' && b.status !== 'CONFIRMED') continue;
      for (let d = b.checkIn; d < b.checkOut; d = addDays(d, 1)) map.set(b.roomId + '|' + d, b);
    }
    return map;
  });
  protected readonly decideHeader = computed(() => {
    const k = this.deciding()?.kind;
    return k === 'approve' ? 'Approve request' : k === 'reject' ? 'Reject request' : 'Cancel booking';
  });
  protected readonly decideButton = computed(() => {
    const k = this.deciding()?.kind;
    return k === 'approve' ? 'Approve and email' : k === 'reject' ? 'Reject' : 'Cancel booking';
  });

  ngOnInit(): void {
    this.loadBookings();
    this.loadRooms();
  }

  protected go(t: Tab): void {
    this.tab.set(t);
    if (t === 'calendar') this.loadCalendar();
    if (t === 'settings') {
      this.http.get<Settings>('/api/guesthouse/settings').subscribe((s) => {
        this.s = { instructions: s.instructions ?? '', checkInTime: s.checkInTime.slice(0, 5), checkOutTime: s.checkOutTime.slice(0, 5) };
      });
    }
  }

  loadBookings(): void {
    const f = this.filter();
    const from = f === 'ALL' ? addDays(this.today, -365) : this.today;
    const params: Record<string, string> = { from, to: addDays(this.today, 400) };
    if (f === 'REQUESTED') params['status'] = 'REQUESTED';
    this.bookings.set(null);
    this.http.get<Booking[]>('/api/guesthouse/bookings', { params }).subscribe({
      next: (list) => {
        const shown = f === 'OPEN' ? list.filter((b) => b.status === 'REQUESTED' || b.status === 'APPROVED' || b.status === 'CONFIRMED') : list;
        this.bookings.set(f === 'ALL' ? [...shown].sort((a, b) => b.checkIn.localeCompare(a.checkIn)) : shown);
        if (f === 'REQUESTED') this.waiting.set(list.length);
      },
      error: () => this.bookings.set([]),
    });
    if (f !== 'REQUESTED') {
      this.http.get<Booking[]>('/api/guesthouse/bookings', { params: { status: 'REQUESTED', from: this.today, to: addDays(this.today, 400) } })
        .subscribe({ next: (l) => this.waiting.set(l.length) });
    }
  }

  private loadRooms(): void {
    this.http.get<Room[]>('/api/guesthouse/rooms').subscribe({ next: (r) => this.rooms.set(r) });
  }

  protected loadCalendar(): void {
    const from = this.calStart();
    this.http.get<Booking[]>('/api/guesthouse/bookings', { params: { from, to: addDays(from, CAL_DAYS) } })
      .subscribe({ next: (b) => this.calBookings.set(b) });
  }

  protected shift(days: number): void {
    this.calStart.set(addDays(this.calStart(), days));
    this.loadCalendar();
  }

  protected night(roomId: string, d: string): Booking | undefined {
    return this.nights().get(roomId + '|' + d);
  }

  // ---- rooms ----

  private blankRoom(): RoomForm {
    return { name: '', description: '', pricePerNight: null, maxGuests: 2, instructions: '', active: true };
  }

  protected openRoom(r: Room | null): void {
    this.roomEditing.set(r);
    this.rf = r
      ? { name: r.name, description: r.description ?? '', pricePerNight: r.pricePerNight, maxGuests: r.maxGuests, instructions: r.instructions ?? '', active: r.active }
      : this.blankRoom();
    this.formError.set(null);
    this.roomOpen.set(true);
  }

  async saveRoom(): Promise<void> {
    if (!this.rf.name.trim()) return this.formError.set('Give the room a name.');
    if (this.rf.pricePerNight === null) return this.formError.set('Enter the price per night.');
    const body = { ...this.rf, name: this.rf.name.trim(), description: this.rf.description.trim() || null, instructions: this.rf.instructions.trim() || null };
    const r = this.roomEditing();
    const ok = await this.run(r ? this.http.put(`/api/guesthouse/rooms/${r.id}`, body) : this.http.post('/api/guesthouse/rooms', body),
      r ? 'Room saved' : 'Room added');
    if (ok) {
      this.roomOpen.set(false);
      this.loadRooms();
    }
  }

  async deleteRoom(r: Room): Promise<void> {
    if (!confirm(`Delete ${r.name}? Rooms with bookings can't be deleted; untick "Devotees can book this room" instead.`)) return;
    if (await this.run(this.http.delete(`/api/guesthouse/rooms/${r.id}`), 'Room deleted')) this.loadRooms();
  }

  // ---- settings ----

  async saveSettings(): Promise<void> {
    await this.run(this.http.put('/api/guesthouse/settings', {
      instructions: this.s.instructions?.trim() || null, checkInTime: this.s.checkInTime, checkOutTime: this.s.checkOutTime,
    }), 'Check-in details saved');
  }

  // ---- decisions ----

  protected openDecide(b: Booking, kind: 'approve' | 'reject'): void {
    this.decisionNote = '';
    this.deciding.set({ booking: b, kind });
  }

  protected openCancel(b: Booking): void {
    this.decisionNote = '';
    this.refund = b.status === 'CONFIRMED' ? b.amount : 0;
    this.deciding.set({ booking: b, kind: 'cancel' });
  }

  async decide(): Promise<void> {
    const d = this.deciding();
    if (!d) return;
    const note = this.decisionNote.trim() || null;
    const url = `/api/guesthouse/bookings/${d.booking.id}/${d.kind}`;
    const body = d.kind === 'cancel' ? { reason: note, refund: d.booking.status === 'CONFIRMED' ? this.refund ?? 0 : 0 } : { note };
    const done = d.kind === 'approve' ? 'Approved; the guest has been emailed a pay link' : d.kind === 'reject' ? 'Request rejected' : 'Booking cancelled';
    if (await this.run(this.http.post(url, body), done)) {
      this.deciding.set(null);
      this.loadBookings();
      if (this.tab() === 'calendar') this.loadCalendar();
    }
  }

  private async run(call: Observable<unknown>, done: string): Promise<boolean> {
    this.saving.set(true);
    this.formError.set(null);
    try {
      await firstValueFrom(call);
      this.toast.add({ severity: 'success', summary: done });
      return true;
    } catch (e) {
      const err = e as HttpErrorResponse;
      const msg = err.error?.detail ?? (err.error?.errors ? 'Please check the form.' : 'Something went wrong. Please try again.');
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: msg });
      return false;
    } finally {
      this.saving.set(false);
    }
  }

  protected label(s: Status): string { return LABEL[s]; }
  protected day(s: string): string { return parse(s).toLocaleDateString('en-US', { weekday: 'short', month: 'short', day: 'numeric' }); }
  protected weekday(s: string): string { return parse(s).toLocaleDateString('en-US', { weekday: 'short' }); }
  protected dayNum(s: string): string { return String(parse(s).getDate()); }
}
