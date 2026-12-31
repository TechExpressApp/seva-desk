import { HttpClient } from '@angular/common/http';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { Select } from 'primeng/select';
import { TableModule } from 'primeng/table';
import { devoteeStatusLabel } from '../../core/devotee-status';
import { ContactDetails } from '../../shared/contact-details';

interface SadhanaReport {
  id: string;
  contactId: string | null;
  firstName: string;
  lastName: string;
  initiatedName: string | null;
  devoteeStatus: string;
  email: string;
  phone: string;
  rounds: number;
  makesUpRounds: boolean;
  followsPrinciples: boolean;
  principlesDifficulty: string | null;
  offersBhoga: boolean;
  bhogaDifficulty: string | null;
  readsDaily: boolean;
  readingDifficulty: string | null;
  feelsBliss: boolean;
  assistance: string | null;
  sentAt: string;
}

/** Monthly sadhana reports sent from the website's /sadhana form. Administrators only. */
@Component({
  selector: 'sd-sadhana',
  imports: [DatePipe, FormsModule, Button, Checkbox, Dialog, Select, TableModule, ContactDetails],
  templateUrl: './sadhana.html',
  styleUrl: './sadhana.scss',
})
export class SadhanaReports implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly statusLabel = devoteeStatusLabel;

  private readonly now = new Date();
  protected readonly months = Array.from({ length: 12 }, (_, i) => ({
    value: i + 1,
    label: new Intl.DateTimeFormat('en-US', { month: 'long' }).format(new Date(2000, i, 1)),
  }));
  protected readonly years = Array.from({ length: Math.max(2, this.now.getFullYear() - 2024) }, (_, i) => this.now.getFullYear() - i);
  protected month = this.now.getMonth() + 1;
  protected year = this.now.getFullYear();

  protected readonly rows = signal<SadhanaReport[]>([]);
  protected readonly loading = signal(false);
  protected readonly error = signal(false);
  protected readonly helpOnly = signal(false);
  protected readonly shown = computed(() => (this.helpOnly() ? this.rows().filter((r) => r.assistance) : this.rows()));
  protected readonly helpCount = computed(() => this.rows().filter((r) => r.assistance).length);
  protected readonly profileOf = signal<SadhanaReport | null>(null);
  protected readonly deleting = signal<SadhanaReport | null>(null);
  private request = 0;

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    const mine = ++this.request; // a slower answer for a month chosen earlier must not replace this one
    this.loading.set(true);
    this.error.set(false);
    this.http.get<SadhanaReport[]>(`/api/sadhana-reports?year=${this.year}&month=${this.month}`).subscribe({
      next: (r) => {
        if (mine !== this.request) return;
        this.rows.set(r);
        this.loading.set(false);
      },
      error: () => {
        if (mine !== this.request) return;
        this.rows.set([]);
        this.error.set(true);
        this.loading.set(false);
      },
    });
  }

  async confirmDelete(): Promise<void> {
    const r = this.deleting();
    if (!r) return;
    try {
      await firstValueFrom(this.http.delete(`/api/sadhana-reports/${r.id}`));
      this.toast.add({ severity: 'info', summary: 'Report removed', detail: `${r.firstName} ${r.lastName}` });
      this.deleting.set(null);
      this.load();
    } catch {
      this.toast.add({ severity: 'error', summary: 'Could not remove the report', detail: 'Please try again.' });
    }
  }
}
