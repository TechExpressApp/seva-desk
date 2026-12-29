import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnDestroy, computed, effect, inject, model, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { DomSanitizer, SafeHtml } from '@angular/platform-browser';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Checkbox } from 'primeng/checkbox';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { MultiSelect } from 'primeng/multiselect';
import { ProgressBar } from 'primeng/progressbar';
import { Tag } from 'primeng/tag';
import { Textarea } from 'primeng/textarea';
import { AuthService } from '../../core/auth.service';
import { TempleEvent } from '../../core/models';

interface Option {
  value: string;
  label: string;
  people: number;
}
interface Options {
  everyone: number;
  statuses: Option[];
  donors: number;
  events: Option[];
  shopCustomers: number;
  coreDevotees: number;
  lifeMembers: number;
}
interface Mailing {
  id: string;
  subject: string;
  audience: string;
  status: 'SENDING' | 'DONE' | 'CANCELLED';
  createdAt: string;
  createdBy: string;
  total: number;
  sent: number;
  waiting: number;
  failed: number;
  skipped: number;
  failures: string[];
}

/**
 * Email an event to contacts: choose the audience (only people who agreed to email), add an optional note,
 * preview, send a test to yourself, then send. Sending is paced in the background; progress shows below.
 */
@Component({
  selector: 'sd-event-mailing',
  imports: [FormsModule, DatePipe, Button, Checkbox, Dialog, InputText, MultiSelect, ProgressBar, Tag, Textarea],
  templateUrl: './event-mailing.html',
})
export class EventMailing implements OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  private readonly sanitizer = inject(DomSanitizer);
  private readonly auth = inject(AuthService);

  /** The event being emailed; null closes the dialog. */
  readonly event = model<TempleEvent | null>(null);

  protected readonly options = signal<Options | null>(null);
  protected readonly count = signal<number | null>(null);
  protected readonly history = signal<Mailing[]>([]);
  protected readonly preview = signal<{ subject: string; html: SafeHtml } | null>(null);
  protected readonly confirming = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected everyone = false;
  protected statuses: string[] = [];
  protected donors = false;
  protected shopCustomers = false;
  protected coreDevotees = false;
  protected lifeMembers = false;
  protected eventNames: string[] = [];
  protected message = '';
  protected testTo = '';

  protected readonly sending = computed(() => this.history().some((m) => m.status === 'SENDING'));

  private countTimer: ReturnType<typeof setTimeout> | undefined;
  private poll: ReturnType<typeof setInterval> | undefined;

  constructor() {
    effect(() => {
      const e = this.event();
      clearInterval(this.poll);
      if (!e) return;
      this.reset();
      this.testTo = this.auth.user()?.email ?? '';
      this.http.get<Options>('/api/mailings/audience-options').subscribe((o) => this.options.set(o));
      this.loadHistory(e.id);
      this.poll = setInterval(() => this.sending() && this.loadHistory(e.id), 5000);
    });
  }

  ngOnDestroy(): void {
    clearInterval(this.poll);
    clearTimeout(this.countTimer);
  }

  close(): void {
    this.event.set(null);
  }

  protected toggleStatus(value: string, on: boolean): void {
    this.statuses = on ? [...this.statuses, value] : this.statuses.filter((s) => s !== value);
    this.audienceChanged();
  }

  protected audienceChanged(): void {
    this.confirming.set(false);
    clearTimeout(this.countTimer);
    this.countTimer = setTimeout(async () => {
      if (!this.hasAudience()) {
        this.count.set(null);
        return;
      }
      const p = await firstValueFrom(this.http.post<{ people: number }>('/api/mailings/audience-count', this.audience()));
      this.count.set(p.people);
    }, 250);
  }

  protected hasAudience(): boolean {
    return (
      this.everyone ||
      this.coreDevotees ||
      this.lifeMembers ||
      this.statuses.length > 0 ||
      this.donors ||
      this.shopCustomers ||
      this.eventNames.length > 0
    );
  }

  async showPreview(): Promise<void> {
    const e = this.event();
    if (!e) return;
    this.error.set(null);
    try {
      const r = await firstValueFrom(
        this.http.post<{ subject: string; html: string }>(`/api/events/${e.id}/mailings/render`, { message: this.message }),
      );
      this.preview.set({ subject: r.subject, html: this.sanitizer.bypassSecurityTrustHtml(r.html) });
    } catch (err) {
      this.error.set((err as HttpErrorResponse).error?.detail ?? 'Could not build the preview.');
    }
  }

  async sendTest(): Promise<void> {
    const e = this.event();
    if (!e || !this.testTo.trim()) return;
    this.busy.set(true);
    this.error.set(null);
    try {
      await firstValueFrom(this.http.post(`/api/events/${e.id}/mailings/test`, { message: this.message, to: this.testTo.trim() }));
      this.toast.add({ severity: 'success', summary: 'Test email sent', detail: `Check the inbox of ${this.testTo.trim()}.` });
    } catch (err) {
      this.error.set((err as HttpErrorResponse).error?.detail ?? 'Could not send the test email.');
    } finally {
      this.busy.set(false);
    }
  }

  async send(): Promise<void> {
    const e = this.event();
    if (!e) return;
    if (!this.confirming()) {
      this.confirming.set(true);
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    try {
      const m = await firstValueFrom(
        this.http.post<Mailing>(`/api/events/${e.id}/mailings`, { audience: this.audience(), message: this.message }),
      );
      this.toast.add({
        severity: 'success',
        summary: `Sending to ${m.total} people`,
        detail: 'Emails go out a few per minute in the background. You can close this window.',
        life: 8000,
      });
      this.confirming.set(false);
      this.loadHistory(e.id);
    } catch (err) {
      this.error.set((err as HttpErrorResponse).error?.detail ?? 'Could not start sending.');
      this.confirming.set(false);
    } finally {
      this.busy.set(false);
    }
  }

  async stop(m: Mailing): Promise<void> {
    await firstValueFrom(this.http.post(`/api/mailings/${m.id}/cancel`, {}));
    const e = this.event();
    if (e) this.loadHistory(e.id);
  }

  protected percent(m: Mailing): number {
    const done = m.sent + m.failed + m.skipped;
    return m.total ? Math.round((done / m.total) * 100) : 100;
  }

  /** About how long the remaining emails take at the paced rate (~10 a minute, ~400 a day). */
  protected eta(waiting: number): string {
    if (waiting <= 0) return '';
    if (waiting > 400) return `about ${Math.ceil(waiting / 400)} days (Gmail allows about 400 a day)`;
    const minutes = Math.ceil(waiting / 10);
    return minutes <= 1 ? 'about a minute' : `about ${minutes} minutes`;
  }

  private audience() {
    return {
      everyone: this.everyone,
      statuses: this.everyone ? [] : this.statuses,
      donors: !this.everyone && this.donors,
      eventNames: this.everyone ? [] : this.eventNames,
      shopCustomers: !this.everyone && this.shopCustomers,
      coreDevotees: !this.everyone && this.coreDevotees,
      lifeMembers: !this.everyone && this.lifeMembers,
    };
  }

  private loadHistory(eventId: string): void {
    this.http.get<Mailing[]>(`/api/events/${eventId}/mailings`).subscribe((h) => this.history.set(h));
  }

  private reset(): void {
    this.everyone = false;
    this.statuses = [];
    this.donors = false;
    this.shopCustomers = false;
    this.coreDevotees = false;
    this.lifeMembers = false;
    this.eventNames = [];
    this.message = '';
    this.count.set(null);
    this.preview.set(null);
    this.confirming.set(false);
    this.error.set(null);
    this.history.set([]);
  }
}
