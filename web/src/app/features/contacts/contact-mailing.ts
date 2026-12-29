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

const FLYER_TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/gif'];

/**
 * Contacts → Send email: choose who gets it (core devotees, life members, donors… only people who agreed to email),
 * write a subject and text, add a flyer image and a button with a link, preview, test, then send in the background.
 */
@Component({
  selector: 'sd-contact-mailing',
  imports: [FormsModule, DatePipe, Button, Checkbox, Dialog, InputText, MultiSelect, ProgressBar, Tag, Textarea],
  templateUrl: './contact-mailing.html',
})
export class ContactMailing implements OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  private readonly sanitizer = inject(DomSanitizer);
  private readonly auth = inject(AuthService);

  readonly visible = model(false);

  protected readonly options = signal<Options | null>(null);
  protected readonly count = signal<number | null>(null);
  protected readonly history = signal<Mailing[]>([]);
  protected readonly preview = signal<{ subject: string; html: SafeHtml } | null>(null);
  protected readonly confirming = signal(false);
  protected readonly busy = signal(false);
  protected readonly uploading = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly flyer = signal<{ id: string; url: string; name: string } | null>(null);

  protected everyone = false;
  protected coreDevotees = false;
  protected lifeMembers = false;
  protected statuses: string[] = [];
  protected donors = false;
  protected shopCustomers = false;
  protected eventNames: string[] = [];
  protected subject = '';
  protected message = '';
  protected buttonLabel = '';
  protected buttonUrl = '';
  protected testTo = '';

  protected readonly sending = computed(() => this.history().some((m) => m.status === 'SENDING'));

  private countTimer: ReturnType<typeof setTimeout> | undefined;
  private poll: ReturnType<typeof setInterval> | undefined;

  constructor() {
    effect(() => {
      const open = this.visible();
      clearInterval(this.poll);
      if (!open) return;
      this.reset();
      this.testTo = this.auth.user()?.email ?? '';
      this.http.get<Options>('/api/mailings/audience-options').subscribe((o) => this.options.set(o));
      this.loadHistory();
      this.poll = setInterval(() => this.sending() && this.loadHistory(), 5000);
    });
  }

  ngOnDestroy(): void {
    clearInterval(this.poll);
    clearTimeout(this.countTimer);
  }

  close(): void {
    this.visible.set(false);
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

  protected contentChanged(): void {
    this.confirming.set(false);
  }

  protected async chooseFlyer(input: HTMLInputElement): Promise<void> {
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    this.error.set(null);
    if (!FLYER_TYPES.includes(file.type)) {
      this.error.set('Please choose a JPEG, PNG, WebP or GIF image. For a PDF flyer, save or export it as an image first.');
      return;
    }
    if (file.size > 4 * 1024 * 1024) {
      this.error.set('That image is larger than 4 MB. Please use a smaller one.');
      return;
    }
    const body = new FormData();
    body.append('file', file);
    this.uploading.set(true);
    try {
      const r = await firstValueFrom(this.http.post<{ id: string; url: string }>('/api/mailings/flyers', body));
      this.flyer.set({ ...r, name: file.name });
      this.contentChanged();
    } catch (err) {
      this.error.set(this.problem(err, 'Could not upload the flyer.'));
    } finally {
      this.uploading.set(false);
    }
  }

  protected removeFlyer(): void {
    this.flyer.set(null);
    this.contentChanged();
  }

  protected hasContent(): boolean {
    return !!this.subject.trim() && (!!this.message.trim() || !!this.flyer());
  }

  async showPreview(): Promise<void> {
    this.error.set(null);
    try {
      const r = await firstValueFrom(this.http.post<{ subject: string; html: string }>('/api/mailings/render', this.content()));
      this.preview.set({ subject: r.subject, html: this.sanitizer.bypassSecurityTrustHtml(r.html) });
    } catch (err) {
      this.error.set(this.problem(err, 'Could not build the preview.'));
    }
  }

  async sendTest(): Promise<void> {
    if (!this.testTo.trim()) return;
    this.busy.set(true);
    this.error.set(null);
    try {
      await firstValueFrom(this.http.post('/api/mailings/test', { content: this.content(), to: this.testTo.trim() }));
      this.toast.add({ severity: 'success', summary: 'Test email sent', detail: `Check the inbox of ${this.testTo.trim()}.` });
    } catch (err) {
      this.error.set(this.problem(err, 'Could not send the test email.'));
    } finally {
      this.busy.set(false);
    }
  }

  async send(): Promise<void> {
    if (!this.confirming()) {
      this.confirming.set(true);
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    try {
      const m = await firstValueFrom(this.http.post<Mailing>('/api/mailings', { audience: this.audience(), content: this.content() }));
      this.toast.add({
        severity: 'success',
        summary: `Sending to ${m.total} people`,
        detail: 'Emails go out a few per minute in the background. You can close this window.',
        life: 8000,
      });
      this.confirming.set(false);
      this.loadHistory();
    } catch (err) {
      this.error.set(this.problem(err, 'Could not start sending.'));
      this.confirming.set(false);
    } finally {
      this.busy.set(false);
    }
  }

  async stop(m: Mailing): Promise<void> {
    await firstValueFrom(this.http.post(`/api/mailings/${m.id}/cancel`, {}));
    this.loadHistory();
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

  private content() {
    return {
      subject: this.subject,
      message: this.message,
      flyerId: this.flyer()?.id ?? null,
      buttonLabel: this.buttonLabel,
      buttonUrl: this.buttonUrl,
    };
  }

  private audience() {
    const all = this.everyone;
    return {
      everyone: all,
      coreDevotees: !all && this.coreDevotees,
      lifeMembers: !all && this.lifeMembers,
      statuses: all ? [] : this.statuses,
      donors: !all && this.donors,
      eventNames: all ? [] : this.eventNames,
      shopCustomers: !all && this.shopCustomers,
    };
  }

  private problem(err: unknown, fallback: string): string {
    const e = err as HttpErrorResponse;
    return e.error?.detail ?? (e.status === 413 ? 'That image is too large. Please use one under 4 MB.' : fallback);
  }

  private loadHistory(): void {
    this.http.get<Mailing[]>('/api/mailings').subscribe((h) => this.history.set(h));
  }

  private reset(): void {
    this.everyone = false;
    this.coreDevotees = false;
    this.lifeMembers = false;
    this.statuses = [];
    this.donors = false;
    this.shopCustomers = false;
    this.eventNames = [];
    this.subject = '';
    this.message = '';
    this.buttonLabel = '';
    this.buttonUrl = '';
    this.flyer.set(null);
    this.count.set(null);
    this.preview.set(null);
    this.confirming.set(false);
    this.error.set(null);
    this.history.set([]);
  }
}
