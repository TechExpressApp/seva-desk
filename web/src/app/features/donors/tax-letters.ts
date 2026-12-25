import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, computed, effect, inject, model, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { Select } from 'primeng/select';
import { TableModule } from 'primeng/table';
import { Textarea } from 'primeng/textarea';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';

interface LetterDonor {
  contactId: string;
  name: string;
  email: string | null;
  gifts: number;
  total: number;
  emailedAt: string | null;
}

interface LetterYear {
  year: number;
  donors: LetterDonor[];
  emailEnabled: boolean;
  missing: string[];
}

interface LetterSettings {
  legalName: string | null;
  ein: string | null;
  address: string | null;
  signerName: string | null;
  signerTitle: string | null;
  hasSignature: boolean;
  intro: string;
  taxStatus: string;
  goodsStatement: string;
  missing: string[];
}

/**
 * Year-end donation letters for the Donors page: every donor of a calendar year, each letter as a PDF (or all in
 * one PDF for printing), and email to donors with an email address. Administrators set the wording and signature.
 */
@Component({
  selector: 'sd-tax-letters',
  imports: [DatePipe, FormsModule, Button, Dialog, InputText, Select, TableModule, Textarea],
  template: `
    <p-dialog header="Year-end donation letters" [visible]="visible()" (visibleChange)="visible.set($event)" [modal]="true"
              [style]="{ width: 'min(1040px, 96vw)' }">
      <div class="bar">
        <label>Year
          <p-select [options]="years" [ngModel]="year()" (ngModelChange)="year.set($event); load()" appendTo="body" />
        </label>
        <input pInputText type="search" placeholder="Find a donor" [(ngModel)]="filter" aria-label="Find a donor" />
        <span class="grow"></span>
        @if (auth.hasAnyRole('ADMIN')) {
          <p-button label="Letter settings" icon="pi pi-cog" [outlined]="true" (onClick)="openSettings()" />
        }
        <p-button label="Download all (PDF)" icon="pi pi-download" [outlined]="true" [loading]="busy() === 'all'"
                  [disabled]="!ready() || !data()?.donors?.length" (onClick)="downloadAll()" />
        <p-button [label]="'Email all (' + toEmail() + ')'" icon="pi pi-envelope" [disabled]="!ready() || !data()?.emailEnabled || !withEmail()"
                  (onClick)="confirmAll.set(true)" />
      </div>

      @if (data(); as d) {
        @if (d.missing.length) {
          <p class="sd-error">
            Before letters can be made, fill in the letter settings: {{ d.missing.join(', ') }}.
            @if (!auth.hasAnyRole('ADMIN')) { Ask an administrator. }
          </p>
        }
        @if (!d.emailEnabled) {
          <p class="sd-muted">Email isn't set up on the server, so letters can be downloaded but not emailed.</p>
        }
        <p class="sd-muted small">
          {{ d.donors.length }} donors gave in {{ d.year }}; {{ withEmail() }} have an email address
          ({{ emailed() }} already emailed). Only recorded donations to tax-deductible funds are included.
        </p>
        <p-table [value]="shown()" [paginator]="shown().length > 25" [rows]="25" dataKey="contactId"
                 [tableStyle]="{ 'min-width': '760px' }">
          <ng-template #header>
            <tr><th>Donor</th><th>Email</th><th class="num">Donations</th><th class="num">Total</th><th>Emailed</th><th></th></tr>
          </ng-template>
          <ng-template #body let-r>
            <tr>
              <td>{{ r.name }}</td>
              <td class="sd-muted">{{ r.email || '—' }}</td>
              <td class="num">{{ r.gifts }}</td>
              <td class="num">{{ branding.money(r.total) }}</td>
              <td>{{ r.emailedAt ? (r.emailedAt | date: 'd MMM y, h:mm a') : '—' }}</td>
              <td class="actions">
                <p-button icon="pi pi-file-pdf" [text]="true" severity="secondary" ariaLabel="Download letter" title="Download letter"
                          [disabled]="!ready()" [loading]="busy() === r.contactId + 'pdf'" (onClick)="download(r)" />
                <p-button icon="pi pi-envelope" [text]="true" severity="secondary"
                          [ariaLabel]="r.emailedAt ? 'Email letter again' : 'Email letter'" [title]="r.email ? (r.emailedAt ? 'Email again' : 'Email letter') : 'No email address'"
                          [disabled]="!ready() || !d.emailEnabled || !r.email" [loading]="busy() === r.contactId + 'mail'" (onClick)="email(r)" />
              </td>
            </tr>
          </ng-template>
          <ng-template #emptymessage>
            <tr><td colspan="6" class="sd-muted">No donations in {{ d.year }}.</td></tr>
          </ng-template>
        </p-table>
      } @else {
        <p class="sd-muted">Loading…</p>
      }
    </p-dialog>

    <!-- Email all -->
    <p-dialog header="Email letters" [visible]="confirmAll()" (visibleChange)="confirmAll.set($event)" [modal]="true"
              [style]="{ width: 'min(520px, 94vw)' }">
      <p>Email the {{ year() }} letter to <b>{{ resend ? withEmail() : toEmail() }}</b> donors?</p>
      @if (emailed()) {
        <label class="check"><input type="checkbox" [(ngModel)]="resend" />
          Also send again to the {{ emailed() }} donors already emailed</label>
      }
      <p class="sd-muted small">This can take a minute. Please keep this window open.</p>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="confirmAll.set(false)" />
        <p-button label="Send" icon="pi pi-send" [loading]="busy() === 'mailall'" (onClick)="emailAll()" />
      </ng-template>
    </p-dialog>

    <!-- Settings (administrators) -->
    <p-dialog header="Letter settings" [visible]="!!settings()" (visibleChange)="!$event && settings.set(null)" [modal]="true"
              [style]="{ width: 'min(720px, 96vw)' }">
      @if (settings(); as s) {
        <div class="sd-form">
          <label>Legal name <input pInputText [(ngModel)]="s.legalName" maxlength="200" fluid /></label>
          <label>EIN (tax ID) <input pInputText [(ngModel)]="s.ein" maxlength="20" placeholder="12-3456789" fluid /></label>
          <label class="full">Address (as on the letterhead)
            <textarea pTextarea [(ngModel)]="s.address" rows="2" maxlength="300" fluid></textarea></label>
          <label>Signed by <input pInputText [(ngModel)]="s.signerName" maxlength="120" placeholder="Full name" fluid /></label>
          <label>Title <input pInputText [(ngModel)]="s.signerTitle" maxlength="120" placeholder="Temple President" fluid /></label>
          <div class="full sig">
            <span>Signature</span>
            @if (signatureUrl()) { <img [src]="signatureUrl()" alt="Signature" /> } @else { <span class="sd-muted">None yet</span> }
            <input type="file" accept="image/png,image/jpeg" (change)="uploadSignature($event)" aria-label="Upload signature" />
            <small class="sd-muted">A PNG or JPEG under 1 MB: a scan or photo of the signature in dark ink on white paper, cropped close.</small>
          </div>
          <label class="full">Opening paragraph
            <textarea pTextarea [(ngModel)]="s.intro" rows="3" maxlength="2000" fluid></textarea></label>
          <label class="full">Tax status
            <textarea pTextarea [(ngModel)]="s.taxStatus" rows="2" maxlength="2000" fluid></textarea></label>
          <label class="full">Goods or services statement
            <textarea pTextarea [(ngModel)]="s.goodsStatement" rows="2" maxlength="2000" fluid></textarea></label>
          <p class="full sd-muted small">
            {{ '{' }}legalName{{ '}' }}, {{ '{' }}ein{{ '}' }} and {{ '{' }}year{{ '}' }} are filled in on each letter.
            Please have your treasurer or accountant check this wording before letters go out.
          </p>
          @if (settingsError()) { <p class="full sd-error">{{ settingsError() }}</p> }
        </div>
      }
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="settings.set(null)" />
        <p-button label="Save" [loading]="busy() === 'settings'" (onClick)="saveSettings()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .bar { display: flex; align-items: flex-end; gap: 10px; flex-wrap: wrap; margin-bottom: 10px;
      label { display: flex; flex-direction: column; gap: 4px; font-size: 0.85rem; } }
    .grow { flex: 1; }
    .small { font-size: 0.85rem; }
    .num { text-align: right; }
    .actions { white-space: nowrap; text-align: right; }
    .check { display: flex; gap: 8px; align-items: center; }
    .sig { display: flex; flex-direction: column; gap: 6px;
      img { max-height: 70px; max-width: 280px; border: 1px solid var(--sd-line); border-radius: 6px; padding: 4px; background: #fff; } }
  `,
})
export class TaxLetters {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly auth = inject(AuthService);
  protected readonly branding = inject(BrandingService);

  readonly visible = model(false);

  private readonly thisYear = new Date().getFullYear();
  protected readonly years = [0, 1, 2, 3, 4].map((n) => this.thisYear - n);
  /** January: last year's letters are the ones being sent */
  protected readonly year = signal(new Date().getMonth() === 0 ? this.thisYear - 1 : this.thisYear);
  protected readonly data = signal<LetterYear | null>(null);
  protected readonly busy = signal<string | null>(null);
  protected readonly confirmAll = signal(false);
  protected resend = false;
  protected filter = '';

  protected readonly settings = signal<LetterSettings | null>(null);
  protected readonly settingsError = signal<string | null>(null);
  protected readonly signatureUrl = signal<string | null>(null);

  protected readonly ready = computed(() => !!this.data() && !this.data()!.missing.length);
  protected readonly withEmail = computed(() => this.data()?.donors.filter((d) => d.email).length ?? 0);
  protected readonly emailed = computed(() => this.data()?.donors.filter((d) => d.email && d.emailedAt).length ?? 0);
  protected readonly toEmail = computed(() => this.withEmail() - this.emailed());

  constructor() {
    effect(() => {
      if (this.visible()) this.load();
    });
  }

  protected shown(): LetterDonor[] {
    const q = this.filter.trim().toLowerCase();
    const rows = this.data()?.donors ?? [];
    return q ? rows.filter((r) => r.name.toLowerCase().includes(q) || (r.email ?? '').toLowerCase().includes(q)) : rows;
  }

  load(): void {
    this.data.set(null);
    this.http.get<LetterYear>(`/api/tax-letters/${this.year()}`).subscribe((d) => this.data.set(d));
  }

  async download(r: LetterDonor): Promise<void> {
    await this.saveFile(`/api/tax-letters/${this.year()}/${r.contactId}/pdf`,
      `donation-letter-${this.year()}-${r.name.replace(/[^A-Za-z0-9]+/g, '-')}.pdf`, r.contactId + 'pdf');
  }

  async downloadAll(): Promise<void> {
    await this.saveFile(`/api/tax-letters/${this.year()}/pdf`, `donation-letters-${this.year()}.pdf`, 'all');
  }

  async email(r: LetterDonor): Promise<void> {
    this.busy.set(r.contactId + 'mail');
    try {
      await firstValueFrom(this.http.post(`/api/tax-letters/${this.year()}/${r.contactId}/email`, {}));
      this.toast.add({ severity: 'success', summary: 'Letter emailed', detail: `${r.name} (${r.email})` });
      this.load();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not sent', detail: await this.detail(e), life: 8000 });
    } finally {
      this.busy.set(null);
    }
  }

  async emailAll(): Promise<void> {
    this.busy.set('mailall');
    try {
      const r = await firstValueFrom(this.http.post<{ sent: number; skipped: number; failed: string[] }>(
        `/api/tax-letters/${this.year()}/email-all?resend=${this.resend}`, {}));
      this.confirmAll.set(false);
      this.toast.add({ severity: r.failed.length ? 'warn' : 'success', summary: `${r.sent} letters emailed`,
        detail: r.failed.length ? `${r.failed.length} could not be sent: ${r.failed.join('; ')}` : undefined, life: r.failed.length ? 15000 : 5000 });
      this.load();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not sent', detail: await this.detail(e), life: 8000 });
    } finally {
      this.busy.set(null);
    }
  }

  // ---- settings ----

  openSettings(): void {
    this.settingsError.set(null);
    this.http.get<LetterSettings>('/api/tax-letters/settings').subscribe((s) => {
      this.settings.set({ ...s });
      this.loadSignature(s.hasSignature);
    });
  }

  async saveSettings(): Promise<void> {
    const s = this.settings();
    if (!s) return;
    this.busy.set('settings');
    this.settingsError.set(null);
    try {
      await firstValueFrom(this.http.put('/api/tax-letters/settings', {
        legalName: s.legalName, ein: s.ein, address: s.address, signerName: s.signerName, signerTitle: s.signerTitle,
        intro: s.intro, taxStatus: s.taxStatus, goodsStatement: s.goodsStatement,
      }));
      this.settings.set(null);
      this.toast.add({ severity: 'success', summary: 'Letter settings saved' });
      this.load();
    } catch (e) {
      this.settingsError.set(await this.detail(e));
    } finally {
      this.busy.set(null);
    }
  }

  async uploadSignature(event: Event): Promise<void> {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) return;
    const form = new FormData();
    form.append('file', file);
    try {
      await firstValueFrom(this.http.put('/api/tax-letters/settings/signature', form));
      this.loadSignature(true);
      this.settings.update((s) => (s ? { ...s, hasSignature: true } : s));
      this.toast.add({ severity: 'success', summary: 'Signature saved' });
      this.load();
    } catch (e) {
      this.settingsError.set(await this.detail(e));
    }
  }

  private loadSignature(has: boolean): void {
    const old = this.signatureUrl();
    if (old) URL.revokeObjectURL(old);
    this.signatureUrl.set(null);
    if (!has) return;
    this.http.get('/api/tax-letters/settings/signature', { responseType: 'blob' })
      .subscribe((b) => this.signatureUrl.set(URL.createObjectURL(b)));
  }

  // ---- helpers ----

  private async saveFile(url: string, name: string, key: string): Promise<void> {
    this.busy.set(key);
    try {
      const blob = await firstValueFrom(this.http.get(url, { responseType: 'blob' }));
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = name;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 10_000);
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Could not make the letter', detail: await this.detail(e), life: 8000 });
    } finally {
      this.busy.set(null);
    }
  }

  /** The server's reason; a PDF request's error arrives as a Blob. */
  private async detail(e: unknown): Promise<string> {
    const err = (e as HttpErrorResponse).error;
    try {
      const body = err instanceof Blob ? JSON.parse(await err.text()) : err;
      return body?.detail ?? 'Something went wrong. Please try again.';
    } catch {
      return 'Something went wrong. Please try again.';
    }
  }
}
