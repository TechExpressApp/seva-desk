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
  contactId: string; memberId: string | null; name: string; email: string | null; phone: string | null; memberSince: string;
  source: 'AUTO' | 'MANUAL'; status: string; welcome: 'PENDING' | 'SENT' | 'NOT_SENT'; welcomedAt: string | null;
  totalGiven: number; note: string | null; addedBy: string | null;
}

/**
 * ISKCON life members: donors whose total giving reached the limit ($3,333) are added automatically, with the date
 * they got there, an ID such as IS/2026/1000, and a welcome email. Staff can add someone by hand or correct an ID.
 * Membership is for life: members can't be removed.
 */
@Component({
  selector: 'sd-life-members',
  imports: [DatePipe, FormsModule, Button, Dialog, InputText, Select],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Life members</h1>
        <p>Donors become ISKCON life members automatically once their total giving (including earlier years) reaches
          <b>{{ branding.money(limit()) }}</b>, get a member ID and a welcome email. Membership is for life: it stays even if a
          gift is later voided.</p>
      </div>
      <div class="head-actions">
        <input pInputText type="search" placeholder="Search name, ID, email or phone" aria-label="Search life members"
               (input)="search$.next($any($event.target).value)" />
        <p-button label="Add member" icon="pi pi-plus" (onClick)="openAdd()" />
      </div>
    </div>

    <p class="count sd-muted">{{ rows().length }} {{ rows().length === 1 ? 'member' : 'members' }}</p>

    <section class="sd-card">
      @if (loading()) {
        <p class="sd-muted">Loading…</p>
      } @else if (!rows().length) {
        <p class="sd-muted">No life members yet.</p>
      } @else {
        <table class="grid">
          <thead><tr><th>Member ID</th><th>Name</th><th>Contact</th><th>Member since</th><th class="num">Total given</th><th>Welcome email</th><th></th></tr></thead>
          <tbody>
            @for (m of rows(); track m.contactId) {
              <tr>
                <td class="mid">
                  @if (editingId() === m.contactId) {
                    <span class="id-edit">
                      <input pInputText [(ngModel)]="idDraft" maxlength="30" aria-label="Member ID" (keydown.enter)="saveId(m)"
                             (keydown.escape)="editingId.set(null)" />
                      <p-button icon="pi pi-check" size="small" [text]="true" ariaLabel="Save ID" [loading]="busy() === m.contactId" (onClick)="saveId(m)" />
                      <p-button icon="pi pi-times" size="small" [text]="true" severity="secondary" ariaLabel="Cancel" (onClick)="editingId.set(null)" />
                    </span>
                  } @else {
                    <b>{{ m.memberId ?? '—' }}</b>
                    <p-button icon="pi pi-pencil" size="small" [text]="true" [rounded]="true" severity="secondary"
                              [ariaLabel]="'Change the member ID of ' + m.name" (onClick)="editId(m)" />
                  }
                </td>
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
        <p class="full sd-muted">They get the next member ID, and the welcome email if they have an email address and
          agreed to emails. Life membership can't be removed later.</p>
      </div>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="adding.set(false)" />
        <p-button label="Add" [disabled]="!contactId" [loading]="busy() === 'add'" (onClick)="add()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .head-actions { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
    .count { margin: 0 0 8px; }
    .mid { white-space: nowrap; }
    .id-edit { display: inline-flex; align-items: center; gap: 2px; input { width: 150px; } }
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
  protected readonly editingId = signal<string | null>(null);
  protected idDraft = '';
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
    this.http.get<{ members: Member[]; limit: number }>('/api/life-members', { params: { q: this.query } })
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

  protected editId(m: Member): void {
    this.idDraft = m.memberId ?? '';
    this.editingId.set(m.contactId);
  }

  async saveId(m: Member): Promise<void> {
    if (await this.run(m.contactId, this.http.put(`/api/life-members/${m.contactId}/member-id`, { memberId: this.idDraft.trim() }),
      `Member ID saved for ${m.name}`)) this.editingId.set(null);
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
