import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, computed, inject, input, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { IconField } from 'primeng/iconfield';
import { InputIcon } from 'primeng/inputicon';
import { DatePipe } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Subject, debounceTime, firstValueFrom, switchMap } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { Select, SelectFilterEvent } from 'primeng/select';
import { Table, TableLazyLoadEvent, TableModule } from 'primeng/table';
import { Tag } from 'primeng/tag';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { Contact, Donation, Fund, Page, PaymentMode } from '../../core/models';
import { DonationImport } from './donation-import';

@Component({
  selector: 'sd-donations',
  imports: [ReactiveFormsModule, DatePipe, TableModule, IconField, InputIcon, Button, Dialog, InputNumber, InputText, Select, Tag, DonationImport],
  templateUrl: './donations.html',
  styles: `.search-bar { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin: 0 0 12px; }`,
})
export class Donations implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);
  protected readonly auth = inject(AuthService);

  /** /donations?new=1 opens the entry dialog straight away (from the dashboard button). */
  readonly new = input<string>();

  protected readonly rows = signal<Donation[]>([]);
  protected readonly total = signal(0);
  protected readonly loading = signal(false);
  protected readonly funds = signal<Fund[]>([]);
  protected readonly contacts = signal<Contact[]>([]);
  protected readonly dialogOpen = signal(false);
  /** The donation being corrected (administrators), or null for a new one */
  protected readonly editing = signal<Donation | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly voiding = signal<Donation | null>(null);
  protected readonly importing = signal(false);

  /** Payment modes for this temple's country, from the branding (UPI in India, Zelle and "Check" in the US). */
  protected readonly modes = computed<{ value: PaymentMode; label: string }[]>(() => {
    const b = this.branding.branding();
    if (b?.paymentModes?.length) return b.paymentModes;
    // Fallback if the branding came from an older server or a cached copy: never show an empty list.
    const usa = b?.currency === 'USD';
    const india = b?.currency === 'INR';
    return [
      { value: 'CASH', label: 'Cash' },
      ...(india ? [{ value: 'UPI' as PaymentMode, label: 'UPI' }] : []),
      ...(usa ? [{ value: 'ZELLE' as PaymentMode, label: 'Zelle' }] : []),
      { value: 'CARD', label: 'Card' },
      { value: 'CHEQUE', label: usa ? 'Check' : 'Cheque' },
      { value: 'BANK_TRANSFER', label: 'Bank transfer' },
      { value: 'ONLINE', label: 'Online' },
      { value: 'IN_KIND', label: 'In kind' },
    ];
  });

  /** Example references for the reference field, matching the modes offered. */
  protected readonly referenceHint = computed(() => {
    const values = this.modes().map((m) => m.value);
    const transfer = values.includes('ZELLE') ? 'Zelle' : values.includes('UPI') ? 'UPI' : 'transfer';
    const cheque = this.modes().find((m) => m.value === 'CHEQUE')?.label.toLowerCase() ?? 'cheque';
    return `${transfer} / ${cheque} no.`;
  });

  private readonly fb = inject(FormBuilder);
  protected readonly form = this.fb.group({
    contactId: [null as string | null],
    fundId: [null as string | null, Validators.required],
    amount: [null as number | null, [Validators.required, Validators.min(1)]],
    paymentMode: ['CASH' as PaymentMode, Validators.required],
    /** yyyy-mm-dd; today unless the gift came in earlier */
    donatedOn: ['', Validators.required],
    reference: [''],
    notes: [''],
    // Used when no existing donor is picked: matched by email, phone or name, else a new contact.
    donorFirstName: ['', Validators.maxLength(100)],
    donorLastName: ['', Validators.maxLength(100)],
    donorEmail: ['', [Validators.email, Validators.maxLength(200)]],
    donorPhone: ['', Validators.maxLength(30)],
  });
  protected readonly voidReason = this.fb.nonNullable.control('', Validators.required);

  private lastPage = 0;
  /** Search: donor name, email or phone, receipt number, reference, notes or an exact amount */
  protected readonly query = signal('');
  private readonly search$ = new Subject<string>();
  private readonly table = viewChild<Table>('dt');

  /** The donor dropdown searches all contacts on the server as you type (it only starts with the first 100). */
  private readonly contactSearch$ = new Subject<string>();

  constructor() {
    this.contactSearch$
      .pipe(
        debounceTime(250),
        switchMap((q) => this.http.get<Page<Contact>>(`/api/contacts?q=${encodeURIComponent(q)}&size=50`)),
        takeUntilDestroyed(),
      )
      .subscribe((p) => {
        // keep the chosen donor in the list, or the dropdown would show it blank
        const chosen = this.contacts().find((c) => c.id === this.form.controls.contactId.value);
        this.contacts.set(chosen && !p.content.some((c) => c.id === chosen.id) ? [chosen, ...p.content] : p.content);
      });
    this.search$.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((q) => {
      this.query.set(q);
      this.lastPage = 0;
      const t = this.table();
      if (t) t.first = 0;
      this.load();
    });
  }

  onContactFilter(e: SelectFilterEvent): void {
    this.contactSearch$.next((e.filter ?? '').trim());
  }

  onSearch(value: string): void {
    this.search$.next(value.trim());
  }

  ngOnInit(): void {
    this.http.get<Fund[]>('/api/funds').subscribe((f) => {
      this.funds.set(f);
      // The dialog may already be open (?new=1) before funds arrive: pick the first fund then.
      if (!this.form.controls.fundId.value) this.form.controls.fundId.setValue(f[0]?.id ?? null);
    });
    this.http.get<Page<Contact>>('/api/contacts?size=100').subscribe((p) => this.contacts.set(p.content));
    if (this.new()) this.openNew();
  }

  load(event?: TableLazyLoadEvent): void {
    const rowsPerPage = event?.rows ?? 25;
    this.lastPage = Math.floor((event?.first ?? this.lastPage * rowsPerPage) / rowsPerPage);
    this.loading.set(true);
    this.http.get<Page<Donation>>(`/api/donations?q=${encodeURIComponent(this.query())}&page=${this.lastPage}&size=${rowsPerPage}`).subscribe({
      next: (p) => {
        this.rows.set(p.content);
        this.total.set(p.page.totalElements);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  openNew(): void {
    this.editing.set(null);
    this.form.reset({ paymentMode: 'CASH', fundId: this.funds()[0]?.id ?? null, donatedOn: this.todayIso() });
    this.error.set(null);
    this.dialogOpen.set(true);
  }

  /** Opens the same form filled in with this donation, to correct it. The receipt number stays. */
  openEdit(d: Donation): void {
    // the donor and fund may not be in the dropdowns (first 100 contacts; active funds only): add them
    if (d.contactId && !this.contacts().some((c) => c.id === d.contactId)) {
      this.contacts.update((l) => [{ id: d.contactId, fullName: d.donorName } as Contact, ...l]);
    }
    if (!this.funds().some((f) => f.id === d.fundId)) {
      this.funds.update((l) => [...l, { id: d.fundId, name: d.fundName } as Fund]);
    }
    this.editing.set(d);
    this.form.reset({
      contactId: d.contactId, fundId: d.fundId, amount: d.amount, paymentMode: d.paymentMode,
      donatedOn: this.localDay(d.donatedAt), reference: d.reference ?? '', notes: d.notes ?? '',
    });
    this.error.set(null);
    this.dialogOpen.set(true);
  }

  async save(): Promise<void> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      // Say what is missing; the button used to do nothing at all, which looked like it was broken.
      const c = this.form.controls;
      if (c.fundId.invalid) {
        this.error.set(this.funds().length ? 'Choose a fund.' : 'There are no funds yet. Ask an admin to add one, then try again.');
      } else if (c.amount.invalid) {
        this.error.set('Enter an amount of at least 1.');
      } else if (c.donatedOn.invalid) {
        this.error.set('Choose the donation date.');
      } else if (c.paymentMode.invalid) {
        this.error.set('Choose a payment mode.');
      } else if (c.donorEmail.invalid) {
        this.error.set('Enter a valid email address, or leave it empty.');
      } else {
        this.error.set('Please check the highlighted fields.');
      }
      return;
    }
    const { donatedOn, ...v } = this.form.getRawValue();
    if (donatedOn! > this.todayIso()) {
      this.error.set('The donation date cannot be in the future.');
      return;
    }
    this.saving.set(true);
    this.error.set(null);
    try {
      const blankToNull = (x: string | null) => (x && x.trim() ? x.trim() : null);
      const editing = this.editing();
      // editing: an unchanged day keeps the exact time it was recorded at
      const donatedAt = editing && donatedOn === this.localDay(editing.donatedAt) ? editing.donatedAt
        : editing ? this.noon(donatedOn!) : this.donatedAt(donatedOn!);
      const body = v.contactId
        ? { ...v, donatedAt, donorFirstName: null, donorLastName: null, donorEmail: null, donorPhone: null }
        : { ...v, donatedAt, donorFirstName: blankToNull(v.donorFirstName), donorLastName: blankToNull(v.donorLastName),
            donorEmail: blankToNull(v.donorEmail), donorPhone: blankToNull(v.donorPhone) };
      const d = await firstValueFrom(editing
        ? this.http.put<Donation>(`/api/donations/${editing.id}`, body)
        : this.http.post<Donation>('/api/donations', body));
      this.dialogOpen.set(false);
      this.toast.add({ severity: 'success', summary: editing ? 'Donation updated' : 'Donation saved', detail: `Receipt ${d.receiptNo} · ${this.branding.money(d.amount)}` });
      if (d.donorLink) {
        const how: Record<string, string> = { EMAIL: 'same email', PHONE: 'same phone number', NAME: 'same name' };
        this.toast.add({
          severity: 'info',
          summary: d.donorLink.matchedBy === 'CREATED' ? 'New contact created' : 'Linked to existing contact',
          detail: d.donorLink.matchedBy === 'CREATED' ? d.donorLink.name : `${d.donorLink.name} (${how[d.donorLink.matchedBy]})`,
        });
        this.http.get<Page<Contact>>('/api/contacts?size=100').subscribe((p) => this.contacts.set(p.content));
      }
      this.load();
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save the donation. Please try again.');
    } finally {
      this.saving.set(false);
    }
  }

  async confirmVoid(): Promise<void> {
    const d = this.voiding();
    if (!d || this.voidReason.invalid) return;
    await firstValueFrom(this.http.post(`/api/donations/${d.id}/void`, { reason: this.voidReason.value }));
    this.toast.add({ severity: 'info', summary: 'Donation voided', detail: d.receiptNo });
    this.voiding.set(null);
    this.voidReason.reset();
    this.load();
  }

  protected modeLabel(mode: PaymentMode): string {
    return this.modes().find((m) => m.value === mode)?.label ?? mode;
  }

  /** The browser's local date as yyyy-mm-dd. */
  protected todayIso(): string {
    const d = new Date();
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  /** Today: left to the server, which records the time now. An earlier day: noon that day, as the CSV import does. */
  private donatedAt(day: string): string | null {
    return day === this.todayIso() ? null : this.noon(day);
  }

  private noon(day: string): string {
    const [y, m, d] = day.split('-').map(Number);
    return new Date(y, m - 1, d, 12).toISOString();
  }

  /** An instant as the browser's local yyyy-mm-dd. */
  private localDay(instant: string): string {
    const d = new Date(instant);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

}
