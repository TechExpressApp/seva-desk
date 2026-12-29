import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, input, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Subject, debounceTime, firstValueFrom } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { IconField } from 'primeng/iconfield';
import { InputIcon } from 'primeng/inputicon';
import { InputText } from 'primeng/inputtext';
import { TableLazyLoadEvent, TableModule } from 'primeng/table';
import { Contact, DonorTotal, Page } from '../../core/models';
import { DEVOTEE_STATUSES, DevoteeStatus, devoteeStatusLabel } from '../../core/devotee-status';
import { Select } from 'primeng/select';
import { Tag } from 'primeng/tag';
import { BrandingService } from '../../core/branding.service';
import { DatePipe } from '@angular/common';
import { AuthService } from '../../core/auth.service';
import { ContactMailing } from './contact-mailing';
import { ContactImport } from './contact-import';

/** What a contact is linked to; only a contact with none of these can be deleted. */
interface ContactLinks {
  donations: number;
  expenses: number;
  orders: number;
  registrations: number;
  canDelete: boolean;
  reason: string | null;
}

@Component({
  selector: 'sd-contacts',
  imports: [ReactiveFormsModule, DatePipe, Select, Tag, TableModule, Button, Checkbox, Dialog, IconField, InputIcon, InputText, ContactImport, ContactMailing],
  templateUrl: './contacts.html',
})
export class Contacts implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly statuses = DEVOTEE_STATUSES;
  protected readonly statusLabel = devoteeStatusLabel;

  /** /contacts?edit=<id> opens that person's edit dialog (used from the Donors screen). */
  readonly edit = input<string>();

  protected readonly rows = signal<Contact[]>([]);
  protected readonly total = signal(0);
  protected readonly loading = signal(false);
  protected readonly editing = signal<Contact | 'new' | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  /** Lifetime giving of the contact being edited (all donations linked to them, voided excluded). */
  protected readonly giving = signal<DonorTotal | null>(null);
  protected readonly branding = inject(BrandingService);
  protected readonly auth = inject(AuthService);
  /** Bulk CSV import (administrators only) */
  protected readonly importing = signal(false);
  protected readonly mailing = signal(false);
  /** Delete confirmation (administrators only): the contact and what it is linked to. */
  protected readonly deleting = signal<{ contact: Contact; links: ContactLinks } | null>(null);
  protected readonly deleteBusy = signal(false);

  private query = '';
  private page = 0;
  private readonly search$ = new Subject<string>();

  protected readonly form = inject(FormBuilder).group({
    firstName: ['', [Validators.required, Validators.maxLength(100)]],
    lastName: [''],
    phone: [''],
    email: ['', Validators.email],
    addressLine1: ['', Validators.maxLength(200)],
    addressLine2: ['', Validators.maxLength(200)],
    city: [''],
    state: ['', Validators.maxLength(100)],
    zip: ['', Validators.maxLength(20)],
    country: ['', Validators.maxLength(100)],
    gotra: [''],
    nakshatra: [''],
    birthDate: [null as string | null],
    consentEmail: [true],
    consentWhatsapp: [true],
    coreDevotee: [false],
    initiatedName: ['', Validators.maxLength(100)],
    spiritualMaster: ['', Validators.maxLength(100)],
    devoteeStatus: [null as DevoteeStatus | null],
    // Family birthdays (optional): spouse and up to three children
    spouseName: ['', Validators.maxLength(100)],
    spouseBirthDate: [null as string | null],
    child1Name: ['', Validators.maxLength(100)],
    child1BirthDate: [null as string | null],
    child2Name: ['', Validators.maxLength(100)],
    child2BirthDate: [null as string | null],
    child3Name: ['', Validators.maxLength(100)],
    child3BirthDate: [null as string | null],
  });

  constructor() {
    this.search$.pipe(debounceTime(300), takeUntilDestroyed()).subscribe((q) => {
      this.query = q;
      this.page = 0;
      this.load();
    });
  }

  ngOnInit(): void {
    const id = this.edit();
    if (id) {
      this.http.get<Contact>(`/api/contacts/${id}`).subscribe({
        next: (c) => this.open(c),
        error: () => this.toast.add({ severity: 'warn', summary: 'Contact not found' }),
      });
    }
  }

  onSearch(value: string): void {
    this.search$.next(value.trim());
  }

  load(event?: TableLazyLoadEvent): void {
    if (event) this.page = Math.floor((event.first ?? 0) / (event.rows ?? 25));
    this.loading.set(true);
    const q = encodeURIComponent(this.query);
    this.http.get<Page<Contact>>(`/api/contacts?q=${q}&page=${this.page}&size=25`).subscribe({
      next: (p) => {
        this.rows.set(p.content);
        this.total.set(p.page.totalElements);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  open(contact: Contact | 'new'): void {
    this.error.set(null);
    this.giving.set(null);
    // giving totals: only for roles that open the Donors page (not front desk or coordinators)
    if (contact !== 'new' && this.auth.can('donors')) {
      this.http.get<DonorTotal>(`/api/donors/${contact.id}`).subscribe({ next: (g) => this.giving.set(g), error: () => {} });
    }
    if (contact === 'new') {
      this.form.reset({ consentEmail: true, consentWhatsapp: true, devoteeStatus: null, coreDevotee: false });
    } else {
      const kids = contact.family?.children ?? [];
      const extra = contact.customFields ?? {};
      const text = (k: string) => (typeof extra[k] === 'string' ? (extra[k] as string) : '');
      this.form.reset({
        ...contact,
        addressLine1: text('addressLine1'),
        addressLine2: text('addressLine2'),
        state: text('state'),
        zip: text('zip'),
        country: text('country'),
        initiatedName: contact.initiatedName ?? '',
        spiritualMaster: contact.spiritualMaster ?? '',
        devoteeStatus: contact.devoteeStatus ?? null,
        coreDevotee: contact.coreDevotee ?? false,
        spouseName: contact.family?.spouse?.name ?? '',
        spouseBirthDate: contact.family?.spouse?.birthDate ?? null,
        child1Name: kids[0]?.name ?? '',
        child1BirthDate: kids[0]?.birthDate ?? null,
        child2Name: kids[1]?.name ?? '',
        child2BirthDate: kids[1]?.birthDate ?? null,
        child3Name: kids[2]?.name ?? '',
        child3BirthDate: kids[2]?.birthDate ?? null,
      });
    }
    this.editing.set(contact);
  }

  /** Checks what the contact is linked to, then asks to confirm (or explains why it can't be deleted). */
  async askDelete(): Promise<void> {
    const c = this.editing();
    if (!c || c === 'new') return;
    this.deleteBusy.set(true);
    try {
      const links = await firstValueFrom(this.http.get<ContactLinks>(`/api/contacts/${c.id}/links`));
      this.deleting.set({ contact: c, links });
    } catch {
      this.toast.add({ severity: 'error', summary: 'Could not check this contact. Please try again.' });
    } finally {
      this.deleteBusy.set(false);
    }
  }

  async confirmDelete(): Promise<void> {
    const d = this.deleting();
    if (!d) return;
    this.deleteBusy.set(true);
    try {
      await firstValueFrom(this.http.delete(`/api/contacts/${d.contact.id}`));
      this.toast.add({ severity: 'info', summary: 'Contact deleted', detail: d.contact.fullName });
      this.deleting.set(null);
      this.editing.set(null);
      this.load();
    } catch (e) {
      const detail = (e as HttpErrorResponse).error?.detail ?? 'Could not delete the contact.';
      this.deleting.set({ contact: d.contact, links: { ...d.links, canDelete: false, reason: detail } });
    } finally {
      this.deleteBusy.set(false);
    }
  }

  async save(): Promise<void> {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const target = this.editing();
    const {
      spouseName, spouseBirthDate, child1Name, child1BirthDate,
      child2Name, child2BirthDate, child3Name, child3BirthDate,
      addressLine1, addressLine2, state, zip, country, ...rest
    } = this.form.getRawValue();
    const trim = (s: string | null | undefined) => s?.trim() || null;
    const address = { addressLine1: trim(addressLine1), addressLine2: trim(addressLine2), state: trim(state), zip: trim(zip), country: trim(country) };
    const member = (name: string | null, birthDate: string | null) => ({ name: name?.trim() || null, birthDate: birthDate || null });
    const body = {
      ...rest,
      initiatedName: rest.initiatedName?.trim() || null,
      spiritualMaster: rest.spiritualMaster?.trim() || null,
      city: rest.city?.trim() || null,
      address,
      family: {
        spouse: member(spouseName, spouseBirthDate),
        children: [member(child1Name, child1BirthDate), member(child2Name, child2BirthDate), member(child3Name, child3BirthDate)]
          .filter((c) => c.name || c.birthDate),
      },
    };
    this.saving.set(true);
    try {
      if (target === 'new') {
        await firstValueFrom(this.http.post<Contact>('/api/contacts', body));
      } else if (target) {
        await firstValueFrom(this.http.put<Contact>(`/api/contacts/${target.id}`, body));
      }
      this.toast.add({ severity: 'success', summary: 'Contact saved', detail: `${body.firstName} ${body.lastName ?? ''}` });
      this.editing.set(null);
      this.load();
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save. Please check the fields and try again.');
    } finally {
      this.saving.set(false);
    }
  }
}
