import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, computed, inject, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { AuthService } from '../../core/auth.service';
import { DatePipe } from '@angular/common';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subject, debounceTime } from 'rxjs';
import { IconField } from 'primeng/iconfield';
import { InputIcon } from 'primeng/inputicon';
import { InputText } from 'primeng/inputtext';
import { Table, TableLazyLoadEvent, TableModule } from 'primeng/table';
import { BrandingService } from '../../core/branding.service';
import { Donation, DonorPage, DonorTotal, Page } from '../../core/models';
import { ContactDetails } from '../../shared/contact-details';
import { Router } from '@angular/router';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { FormsModule } from '@angular/forms';
import { Select } from 'primeng/select';
import { Tag } from 'primeng/tag';
import { TaxLetters } from './tax-letters';
import { DonorHistory } from './donor-history';

/**
 * Total giving per person. Donations are linked to people by email, phone or name when they are recorded.
 * Click a column header to sort by it; click again to reverse.
 */
@Component({
  selector: 'sd-donors',
  imports: [DatePipe, FormsModule, Select, TableModule, IconField, InputIcon, InputText, Dialog, Tag, Button, ContactDetails, TaxLetters, DonorHistory],
  templateUrl: './donors.html',
  styles: `
    .merge-bar { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin: 0 0 10px; flex-wrap: wrap; }
    tr.picked > td { background: var(--sd-soft); }
    .life-tag { margin-left: 6px; font-size: 0.7rem; padding: 1px 7px; border-radius: 999px; background: var(--sd-soft);
      color: var(--sd-primary); white-space: nowrap; }
    .earlier { display: block; font-weight: 400; font-size: 0.72rem; color: var(--sd-ink-soft); }
    .export-year { display: flex; flex-direction: column; gap: 6px; }
    .merge-choices { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin: 12px 0; }
    @media (max-width: 560px) { .merge-choices { grid-template-columns: 1fr; } }
    .merge-choice { display: flex; gap: 10px; align-items: flex-start; padding: 12px; border: 1px solid var(--sd-line);
      border-radius: 10px; cursor: pointer;
      > span { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
      small { overflow-wrap: anywhere; }
      .role { font-weight: 600; color: var(--sd-muted, #777); }
      &.kept { border-color: var(--sd-primary); background: var(--sd-soft); .role { color: var(--sd-primary); } } }
  `,
})
export class Donors {
  private readonly http = inject(HttpClient);
  protected readonly branding = inject(BrandingService);
  protected readonly auth = inject(AuthService);
  private readonly toast = inject(MessageService);

  /** The year-end donation letters dialog */
  protected readonly lettersOpen = signal(false);
  protected readonly historyOpen = signal(false);
  protected readonly exporting = signal(false);
  protected readonly exportOpen = signal(false);
  protected readonly exportYears = signal<number[]>([]);
  protected readonly exportYear = signal(new Date().getFullYear());

  /** Admins tick two rows (the same person under slightly different names) and merge them. */
  protected readonly picked = signal<DonorTotal[]>([]);
  /** The merge dialog: the two rows, and which one is kept */
  protected readonly merging = signal<{ a: DonorTotal; b: DonorTotal } | null>(null);
  protected readonly keepId = signal<string | null>(null);
  protected readonly mergeBusy = signal(false);
  protected readonly mergeError = signal<string | null>(null);
  protected readonly removed = computed(() => {
    const m = this.merging();
    return m ? (m.a.contactId === this.keepId() ? m.b : m.a) : null;
  });

  protected readonly rows = signal<DonorTotal[]>([]);
  protected readonly total = signal(0);
  protected readonly grandTotal = signal(0);
  protected readonly loading = signal(false);

  /** The donor whose donations are shown in the popup */
  protected readonly selected = signal<DonorTotal | null>(null);
  protected readonly donations = signal<Donation[]>([]);
  protected readonly donationsTotal = signal(0);
  protected readonly donationsLoading = signal(false);

  /** The donor whose contact details are shown */
  protected readonly profileOf = signal<DonorTotal | null>(null);
  private readonly router = inject(Router);

  private query = '';
  private lastEvent: TableLazyLoadEvent = { first: 0, rows: 25, sortField: 'total', sortOrder: -1 };
  private readonly search$ = new Subject<string>();

  constructor() {
    this.search$.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((q) => {
      this.query = q;
      this.load({ ...this.lastEvent, first: 0 });
    });
  }

  onSearch(value: string): void {
    this.search$.next(value.trim());
  }

  /** Called by the table on first show, paging and header clicks. */
  load(event: TableLazyLoadEvent = this.lastEvent): void {
    this.lastEvent = event;
    const rows = event.rows ?? 25;
    const page = Math.floor((event.first ?? 0) / rows);
    const sort = (Array.isArray(event.sortField) ? event.sortField[0] : event.sortField) || 'total';
    const dir = event.sortOrder === 1 ? 'asc' : 'desc';
    const q = encodeURIComponent(this.query);
    this.loading.set(true);
    this.http.get<DonorPage>(`/api/donors?q=${q}&page=${page}&size=${rows}&sort=${sort}&dir=${dir}`).subscribe({
      next: (p) => {
        this.rows.set(p.content);
        this.total.set(p.totalDonors);
        this.grandTotal.set(p.grandTotal);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  /** Opens the popup with this donor's complete contact details. */
  openProfile(d: DonorTotal): void {
    this.profileOf.set(d);
  }

  /** From the contact popup to the donations popup for the same person. */
  showDonationsOf(d: DonorTotal): void {
    this.profileOf.set(null);
    this.openDonations(d);
  }

  /** Opens the Contacts page with this person's edit dialog open. */
  editContact(d: DonorTotal): void {
    this.router.navigate(['/admin/contacts'], { queryParams: { edit: d.contactId } });
  }

  /** Opens the popup listing every donation of this person (voided ones included and marked). */
  openDonations(d: DonorTotal): void {
    this.donations.set([]);
    this.donationsTotal.set(0);
    this.selected.set(d);
  }

  loadDonations(event: TableLazyLoadEvent): void {
    const d = this.selected();
    if (!d) return;
    const rows = event.rows ?? 10;
    const page = Math.floor((event.first ?? 0) / rows);
    this.donationsLoading.set(true);
    this.http.get<Page<Donation>>(`/api/donations?contactId=${d.contactId}&page=${page}&size=${rows}`).subscribe({
      next: (p) => {
        this.donations.set(p.content);
        this.donationsTotal.set(p.page.totalElements);
        this.donationsLoading.set(false);
      },
      error: () => this.donationsLoading.set(false),
    });
  }

  /** Asks which year to export; this year is offered straight away, the others once they are loaded. */
  openExport(): void {
    const now = new Date().getFullYear();
    this.exportYears.set([now]);
    this.exportYear.set(now);
    this.exportOpen.set(true);
    this.http.get<number[]>('/api/donors/export/years').subscribe({
      next: (years) => {
        this.exportYears.set(years);
        if (!years.includes(this.exportYear())) this.exportYear.set(years[0]);
      },
      error: () => this.toast.add({ severity: 'error', summary: 'Could not load the earlier years', detail: 'Please close this and try again.' }),
    });
  }

  /** Downloads every donor (whatever is searched for on screen) as an Excel file, highest giving that year first. */
  async exportExcel(): Promise<void> {
    const year = this.exportYear();
    this.exporting.set(true);
    try {
      const blob = await firstValueFrom(this.http.get(`/api/donors/export?year=${year}`, { responseType: 'blob' }));
      const link = document.createElement('a');
      link.href = URL.createObjectURL(blob);
      link.download = `donors-${year}.xlsx`;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
      this.exportOpen.set(false);
    } catch {
      this.toast.add({ severity: 'error', summary: 'Could not export the donors', detail: 'Please try again.' });
    } finally {
      this.exporting.set(false);
    }
  }

  protected isPicked(d: DonorTotal): boolean {
    return this.picked().some((p) => p.contactId === d.contactId);
  }

  /** Ticks or unticks a row; at most two at a time. */
  togglePick(d: DonorTotal): void {
    if (this.isPicked(d)) this.picked.update((l) => l.filter((p) => p.contactId !== d.contactId));
    else if (this.picked().length < 2) this.picked.update((l) => [...l, d]);
  }

  /** Opens the merge dialog; keeps, by default, the record with more donations. */
  openMerge(): void {
    const [a, b] = this.picked();
    if (!a || !b) return;
    this.merging.set({ a, b });
    this.keepId.set(b.gifts > a.gifts || (b.gifts === a.gifts && b.total > a.total) ? b.contactId : a.contactId);
    this.mergeError.set(null);
  }

  async merge(): Promise<void> {
    const keep = this.keepId();
    const other = this.removed();
    if (!keep || !other) return;
    this.mergeBusy.set(true);
    this.mergeError.set(null);
    try {
      const r = await firstValueFrom(
        this.http.post<{ contact: { fullName: string }; donations: number }>(`/api/contacts/${keep}/merge`, { otherId: other.contactId }),
      );
      this.toast.add({ severity: 'success', summary: 'Donors merged',
        detail: `${r.donations} ${r.donations === 1 ? 'donation' : 'donations'} moved to ${r.contact.fullName}.` });
      this.merging.set(null);
      this.picked.set([]);
      this.load();
    } catch (e) {
      this.mergeError.set((e as HttpErrorResponse).error?.detail ?? 'Could not merge these donors. Please try again.');
    } finally {
      this.mergeBusy.set(false);
    }
  }

  protected modeLabel(mode: string): string {
    return this.branding.branding()?.paymentModes?.find((m) => m.value === mode)?.label
      ?? mode.replace('_', ' ').toLowerCase().replace(/^./, (c) => c.toUpperCase());
  }

  /** Back to the default order: biggest givers first. */
  resetSort(table: Table): void {
    table.sortField = 'total';
    table.sortOrder = -1;
    table.first = 0;
    this.load({ ...this.lastEvent, first: 0, sortField: 'total', sortOrder: -1 });
  }

  protected sortedBy(): string {
    const labels: Record<string, string> = {
      name: 'name', email: 'email', gifts: 'number of donations', thisYear: 'this year',
      total: 'total given', lastGift: 'last donation',
    };
    const f = (this.lastEvent.sortField as string) || 'total';
    const asc = this.lastEvent.sortOrder === 1;
    const direction =
      f === 'name' || f === 'email' ? (asc ? 'A–Z' : 'Z–A')
      : f === 'lastGift' ? (asc ? 'oldest first' : 'newest first')
      : asc ? 'lowest first' : 'highest first';
    return `${labels[f] ?? 'total given'} (${direction})`;
  }
}
