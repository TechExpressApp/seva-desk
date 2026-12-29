import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subject, debounceTime, firstValueFrom, switchMap } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { Select } from 'primeng/select';
import { BrandingService } from '../../core/branding.service';
import { Contact, Page } from '../../core/models';

interface Member {
  contactId: string; name: string; email: string | null; phone: string | null; memberSince: string;
  source: 'AUTO' | 'MANUAL'; status: string; welcome: 'PENDING' | 'SENT' | 'NOT_SENT'; welcomedAt: string | null;
  totalGiven: number; note: string | null; addedBy: string | null;
}

/**
 * ISKCON life members: donors whose total giving reached the limit ($3,333) are added automatically, with the date
 * they got there, and get a welcome email. Staff can add someone by hand or remove a member.
 */
@Component({
  selector: 'sd-life-members',
  imports: [DatePipe, FormsModule, Button, Dialog, InputText, Select],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Life members</h1>
        <p>Donors become ISKCON life members automatically once their total giving (including earlier years) reaches
          <b>{{ branding.money(limit()) }}</b>, and get a welcome email. Membership stays even if a gift is later voided.</p>
      </div>
      <div class="head-actions">
        <input pInputText type="search" placeholder="Search name, email or phone" aria-label="Search life members"
               (input)="search$.next($any($event.target).value)" />
        <p-button label="Add member" icon="pi pi-plus" (onClick)="openAdd()" />
      </div>
    </div>

    <div class="tabs">
      <button type="button" [class.on]="!removed()" (click)="removed.set(false); load()">Members @if (!removed()) { ({{ rows().length }}) }</button>
      <button type="button" [class.on]="removed()" (click)="removed.set(true); load()">Removed</button>
    </div>

    <section class="sd-card">
      @if (loading()) {
        <p class="sd-muted">Loading…</p>
      } @else if (!rows().length) {
        <p class="sd-muted">{{ removed() ? 'Nobody has been removed.' : 'No life members yet.' }}</p>
      } @else {
        <table class="grid">
          <thead><tr><th>Name</th><th>Contact</th><th>Member since</th><th class="num">Total given</th><th>Welcome email</th><th></th></tr></thead>
          <tbody>
            @for (m of rows(); track m.contactId) {
              <tr>
                <td><b>{{ m.name }}</b>
                  @if (m.source === 'MANUAL') { <small class="tag">added by hand</small> }
                  @if (m.note) { <br /><small class="sd-muted">{{ m.note }}</small> }</td>
                <td class="sd-muted small">{{ m.email }}@if (m.email && m.phone) { <br /> }{{ m.phone }}</td>
                <td>{{ day(m.memberSince) }}</td>
                <td class="num">{{ branding.money(m.totalGiven) }}</td>
                <td class="small">
                  @switch (m.welcome) {
                    @case ('SENT') { Sent {{ m.welcomedAt | date: 'd MMM y' }} }
                    @case ('NOT_SENT') { <span class="sd-muted">Not sent (no email or no consent)</span> }
                    @default { <span class="sd-muted">Waiting to send</span> }
                  }
                </td>
                <td class="num">
                  @if (removed()) {
                    <p-button label="Restore" size="small" [text]="true" [loading]="busy() === m.contactId" (onClick)="restore(m)" />
                  } @else {
                    <p-button icon="pi pi-times" size="small" [text]="true" [rounded]="true" severity="danger"
                              [ariaLabel]="'Remove ' + m.name + ' as a life member'" [loading]="busy() === m.contactId" (onClick)="remove(m)" />
                  }
                </td>
              </tr>
            }
          </tbody>
        </table>
      }
    </section>

    <p-dialog header="Add life member" [visible]="adding()" (visibleChange)="adding.set($event)" [modal]="true"
              [style]="{ width: 'min(520px, 96vw)' }">
      <div class="sd-form">
        <label class="full">Contact
          <p-select [options]="contacts()" [(ngModel)]="contactId" optionLabel="fullName" optionValue="id" [filter]="true"
                    filterBy="fullName,email,phone" (onFilter)="contactSearch$.next($event.filter)" placeholder="Search contacts…"
                    appendTo="body" fluid />
        </label>
        <label>Member since <input pInputText type="date" [(ngModel)]="since" [max]="today" fluid /></label>
        <label class="full">Note (optional) <input pInputText [(ngModel)]="note" maxlength="500" placeholder="e.g. Paid at the desk in 2019" fluid /></label>
        <p class="full sd-muted">They get the welcome email if they have an email address and agreed to emails.</p>
      </div>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="adding.set(false)" />
        <p-button label="Add" [disabled]="!contactId" [loading]="busy() === 'add'" (onClick)="add()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .head-actions { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
    .tabs { display: flex; gap: 6px; margin-bottom: 12px;
      button { border: 1px solid var(--sd-line); background: var(--sd-surface); border-radius: 999px; padding: 5px 14px; cursor: pointer;
        font: inherit; color: inherit; &.on { background: var(--sd-primary); border-color: var(--sd-primary); color: #fff; } } }
    .grid { width: 100%; border-collapse: collapse; font-size: 0.92rem;
      th, td { padding: 8px; border-bottom: 1px solid var(--sd-line); text-align: left; vertical-align: top; }
      th { font-weight: 600; color: var(--sd-ink-soft); }
      .num { text-align: right; } .small { font-size: 0.85rem; } }
    .tag { font-size: 0.7rem; padding: 1px 6px; border-radius: 999px; background: var(--sd-soft); color: var(--sd-primary); margin-left: 4px; }
  `,
})
export class LifeMembers implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);

  protected readonly rows = signal<Member[]>([]);
  protected readonly limit = signal(3333);
  protected readonly loading = signal(true);
  protected readonly removed = signal(false);
  protected readonly busy = signal<string | null>(null);
  protected readonly adding = signal(false);
  protected readonly contacts = signal<Contact[]>([]);
  protected readonly search$ = new Subject<string>();
  protected readonly contactSearch$ = new Subject<string>();
  protected readonly today = new Date().toISOString().slice(0, 10);
  protected contactId: string | null = null;
  protected since = this.today;
  protected note = '';
  private query = '';

  constructor() {
    this.search$.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((q) => {
      this.query = q.trim();
      this.load();
    });
    this.contactSearch$.pipe(debounceTime(250), switchMap((q) =>
      this.http.get<Page<Contact>>('/api/contacts', { params: { q: (q ?? '').trim(), size: 50 } })), takeUntilDestroyed())
      .subscribe((p) => {
        const chosen = this.contacts().find((c) => c.id === this.contactId);
        this.contacts.set(chosen && !p.content.some((c) => c.id === chosen.id) ? [chosen, ...p.content] : p.content);
      });
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.http.get<{ members: Member[]; limit: number }>('/api/life-members', { params: { q: this.query, removed: this.removed() } })
      .subscribe({
        next: (r) => { this.rows.set(r.members); this.limit.set(r.limit); this.loading.set(false); },
        error: () => { this.rows.set([]); this.loading.set(false); },
      });
  }

  protected openAdd(): void {
    this.contactId = null;
    this.since = this.today;
    this.note = '';
    this.contactSearch$.next('');
    this.adding.set(true);
  }

  async add(): Promise<void> {
    if (!this.contactId) return;
    if (await this.run('add', this.http.post('/api/life-members', { contactId: this.contactId, memberSince: this.since || null, note: this.note.trim() || null }),
      'Life member added')) this.adding.set(false);
  }

  async remove(m: Member): Promise<void> {
    if (!confirm(`Remove ${m.name} as a life member? They won't be added back automatically; you can restore them later.`)) return;
    await this.run(m.contactId, this.http.delete(`/api/life-members/${m.contactId}`), `${m.name} removed`);
  }

  async restore(m: Member): Promise<void> {
    await this.run(m.contactId, this.http.post('/api/life-members', { contactId: m.contactId }), `${m.name} is a life member again`);
  }

  private async run(key: string, call: import('rxjs').Observable<unknown>, done: string): Promise<boolean> {
    this.busy.set(key);
    try {
      await firstValueFrom(call);
      this.toast.add({ severity: 'success', summary: done });
      this.load();
      return true;
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: (e as HttpErrorResponse).error?.detail ?? 'Please try again.' });
      return false;
    } finally {
      this.busy.set(null);
    }
  }

  protected day(iso: string): string {
    const [y, m, d] = iso.split('-').map(Number);
    return new Date(y, m - 1, d).toLocaleDateString('en-US', { day: 'numeric', month: 'short', year: 'numeric' });
  }
}
