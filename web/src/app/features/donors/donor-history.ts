import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { Component, computed, effect, inject, model, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputText } from 'primeng/inputtext';
import { Select } from 'primeng/select';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';

interface YearTotal { year: number; source: 'IMPORT' | 'ARCHIVE'; donors: number; amount: number }
interface ImportResult {
  saved: boolean; rows: number; totals: number; amount: number; newContacts: number; replaced: number;
  byYear: Record<string, number>; overlapping: number[]; skipped: number;
  problems: { row: number; message: string }[]; ignoredColumns: string[];
}
interface Archived {
  id: string; year: number; donations: number; voided: number; total: number; donors: number; anonymousTotal: number;
  fileName: string; fileOnServer: boolean; archivedAt: string; archivedBy: string | null;
}
interface Preview {
  year: number; donations: number; voided: number; total: number; donors: number; anonymousTotal: number; taxLettersEmailed: number;
}

/**
 * Giving from earlier years, on the Donors page: load donors' totals from before SevaDesk (a CSV, one row per donor
 * and year), see the totals by year, and (administrators) archive a finished year: its donations are saved as a CSV
 * in the server's backup folder, each donor's total for the year is kept, and the donations are deleted.
 */
@Component({
  selector: 'sd-donor-history',
  imports: [DatePipe, FormsModule, Button, Dialog, InputText, Select],
  template: `
    <p-dialog header="Earlier years" [visible]="visible()" (visibleChange)="visible.set($event)" [modal]="true"
              [style]="{ width: 'min(900px, 96vw)' }">
      <section>
        <h3>Totals from before SevaDesk</h3>
        <p class="sd-muted">Upload a CSV with one row per donor and year: <b>Year</b>, <b>Amount</b>, and the donor's
          <b>Name</b> (or First name and Last name), <b>Email</b> and/or <b>Phone</b>. Donors are matched to contacts by email,
          then phone, then name; anyone not found is added as a new contact. The totals count in "Total given".
          Uploading a year again replaces that year's loaded totals.
          <button type="button" class="link" (click)="template()">Download the template</button></p>
        <div class="upload">
          <input type="file" accept=".csv,text/csv" (change)="pick($event)" aria-label="CSV file of earlier totals" />
          <p-button label="Preview" [outlined]="true" [disabled]="!file()" [loading]="busy() === 'preview'" (onClick)="send(false)" />
          <p-button label="Load totals" icon="pi pi-upload" [disabled]="!preview() || !preview()!.totals" [loading]="busy() === 'save'" (onClick)="send(true)" />
        </div>
        @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
        @if (preview(); as p) {
          <div class="result">
            <p><b>{{ p.totals }}</b> donor {{ p.totals === 1 ? 'total' : 'totals' }}, <b>{{ branding.money(p.amount) }}</b>
              from {{ p.rows }} {{ p.rows === 1 ? 'row' : 'rows' }}@if (p.newContacts) {; {{ p.newContacts }} new {{ p.newContacts === 1 ? 'contact' : 'contacts' }}}
              @if (p.replaced) {; {{ p.replaced }} replace totals loaded before}.</p>
            <p class="years">@for (y of years(p); track y.year) { <span>{{ y.year }}: {{ branding.money(y.amount) }}</span> }</p>
            @if (p.overlapping.length) {
              <p class="warn">SevaDesk already has donations in {{ p.overlapping.join(', ') }}. These totals are added on top of them,
                so leave out any gifts that were also recorded here.</p>
            }
            @if (p.ignoredColumns.length) { <p class="sd-muted">Columns not used: {{ p.ignoredColumns.join(', ') }}</p> }
            @if (p.skipped) {
              <p class="warn">{{ p.skipped }} {{ p.skipped === 1 ? 'row is' : 'rows are' }} skipped:</p>
              <ul class="problems">@for (x of p.problems; track $index) { <li>Row {{ x.row }}: {{ x.message }}</li> }</ul>
            }
          </div>
        }
      </section>

      <section>
        <h3>Earlier-year totals</h3>
        @if (!totals().length) {
          <p class="sd-muted">None yet.</p>
        } @else {
          <table class="grid">
            <thead><tr><th>Year</th><th>From</th><th class="num">Donors</th><th class="num">Total</th><th></th></tr></thead>
            <tbody>
              @for (t of totals(); track t.year + t.source) {
                <tr>
                  <td>{{ t.year }}</td>
                  <td>{{ t.source === 'IMPORT' ? 'Loaded' : 'Archived year' }}</td>
                  <td class="num">{{ t.donors }}</td>
                  <td class="num">{{ branding.money(t.amount) }}</td>
                  <td class="num">
                    @if (t.source === 'IMPORT' && isAdmin()) {
                      <p-button icon="pi pi-trash" [text]="true" [rounded]="true" severity="danger" size="small"
                                [ariaLabel]="'Remove the totals loaded for ' + t.year" [loading]="busy() === 'rm' + t.year" (onClick)="removeImported(t.year)" />
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        }
      </section>

      <section>
        <h3>Archived years</h3>
        @if (!archives().length) {
          <p class="sd-muted">No year has been archived.</p>
        } @else {
          <table class="grid">
            <thead><tr><th>Year</th><th class="num">Donations</th><th class="num">Total</th><th>Archived</th><th></th></tr></thead>
            <tbody>
              @for (a of archives(); track a.id) {
                <tr>
                  <td>{{ a.year }}</td>
                  <td class="num">{{ a.donations }}@if (a.voided) { <small class="sd-muted"> + {{ a.voided }} voided</small> }</td>
                  <td class="num">{{ branding.money(a.total) }}</td>
                  <td><small>{{ a.archivedAt | date: 'd MMM y, h:mm a' }}@if (a.archivedBy) { · {{ a.archivedBy }} }</small></td>
                  <td class="num">
                    @if (a.fileOnServer) {
                      <p-button label="CSV" icon="pi pi-download" [text]="true" size="small" [loading]="busy() === 'csv' + a.year" (onClick)="download(a)" />
                    } @else { <small class="sd-muted">file not on server</small> }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        }

        @if (isAdmin()) {
          <div class="archive">
            <h4>Archive a year</h4>
            <p class="sd-muted">Saves every donation of the year (voided ones too) as a CSV in the server's backup folder
              (an encrypted copy goes to the cloud backup with the database backups within 15 minutes),
              keeps each donor's total for the year, then <b>permanently deletes</b> the year's donations from SevaDesk.
              Receipts and year-end letters can't be made for that year afterwards, so send the letters first.</p>
            <div class="upload">
              <p-select [options]="archivable()" [(ngModel)]="year" placeholder="Choose a year" appendTo="body" (onChange)="loadPreview()" />
            </div>
            @if (archivePreview(); as p) {
              @if (!p.donations && !p.voided) {
                <p class="sd-muted">There are no donations in {{ p.year }}.</p>
              } @else {
                <p>{{ p.year }}: <b>{{ p.donations }}</b> {{ p.donations === 1 ? 'donation' : 'donations' }} from {{ p.donors }}
                  {{ p.donors === 1 ? 'donor' : 'donors' }}, <b>{{ branding.money(p.total) }}</b>
                  @if (p.anonymousTotal) { (incl. {{ branding.money(p.anonymousTotal) }} anonymous, kept only in the year's total) }
                  @if (p.voided) {, plus {{ p.voided }} voided }.</p>
                @if (!p.taxLettersEmailed) {
                  <p class="warn">No year-end letters were emailed for {{ p.year }}. Download or email them before archiving.</p>
                }
                <div class="upload">
                  <label>Type {{ p.year }} to confirm <input pInputText [(ngModel)]="confirmText" inputmode="numeric" maxlength="4" /></label>
                  <p-button [label]="'Archive ' + p.year" icon="pi pi-box" severity="danger" [disabled]="confirmText !== '' + p.year"
                            [loading]="busy() === 'archive'" (onClick)="archive(p.year)" />
                </div>
              }
            }
          </div>
        }
      </section>
    </p-dialog>
  `,
  styles: `
    section { margin-bottom: 18px; }
    h3 { margin: 0 0 6px; color: var(--sd-primary); font-size: 1.05rem; }
    h4 { margin: 12px 0 4px; }
    .upload { display: flex; gap: 8px; align-items: flex-end; flex-wrap: wrap; margin: 8px 0;
      label { display: flex; flex-direction: column; gap: 4px; font-size: 0.85rem; color: var(--sd-ink-soft); input { width: 120px; } } }
    .result { border: 1px solid var(--sd-line); border-radius: 10px; padding: 10px 12px; p { margin: 4px 0; } }
    .years { display: flex; gap: 12px; flex-wrap: wrap; font-size: 0.9rem; }
    .warn { color: var(--sd-warn); }
    .problems { margin: 4px 0; padding-left: 18px; max-height: 160px; overflow: auto; font-size: 0.85rem; }
    .grid { width: 100%; border-collapse: collapse; font-size: 0.92rem;
      th, td { padding: 6px 8px; border-bottom: 1px solid var(--sd-line); text-align: left; }
      th { font-weight: 600; color: var(--sd-ink-soft); }
      .num { text-align: right; } }
    .archive { border-top: 1px dashed var(--sd-line); margin-top: 12px; }
    .link { background: none; border: 0; padding: 0; color: var(--sd-primary); text-decoration: underline; cursor: pointer; font: inherit; }
  `,
})
export class DonorHistory {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);
  private readonly auth = inject(AuthService);

  readonly visible = model(false);
  /** Totals changed (loaded, removed or archived): the Donors list reloads. */
  readonly changed = output<void>();

  protected readonly isAdmin = computed(() => this.auth.hasAnyRole('ADMIN'));
  protected readonly file = signal<File | null>(null);
  protected readonly preview = signal<ImportResult | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal<string | null>(null);
  protected readonly totals = signal<YearTotal[]>([]);
  protected readonly archives = signal<Archived[]>([]);
  protected readonly archivePreview = signal<Preview | null>(null);
  protected year: number | null = null;
  protected confirmText = '';

  /** The last 15 finished years that aren't archived yet. */
  protected readonly archivable = computed(() => {
    const done = new Set(this.archives().map((a) => a.year));
    const now = new Date().getFullYear();
    return Array.from({ length: 15 }, (_, i) => now - 1 - i).filter((y) => !done.has(y));
  });

  constructor() {
    effect(() => {
      if (this.visible()) this.refresh();
    });
  }

  private refresh(): void {
    this.http.get<YearTotal[]>('/api/donor-history/years').subscribe((t) => this.totals.set(t));
    this.http.get<Archived[]>('/api/donor-history/archives').subscribe((a) => this.archives.set(a));
  }

  protected years(p: ImportResult): { year: string; amount: number }[] {
    return Object.entries(p.byYear).map(([year, amount]) => ({ year, amount })).sort((a, b) => b.year.localeCompare(a.year));
  }

  protected pick(e: Event): void {
    this.file.set((e.target as HTMLInputElement).files?.[0] ?? null);
    this.preview.set(null);
    this.error.set(null);
  }

  async send(save: boolean): Promise<void> {
    const f = this.file();
    if (!f) return;
    if (f.size > 4 * 1024 * 1024) return this.error.set('The file is larger than 4 MB. Please split it into smaller files.');
    const data = new FormData();
    data.append('file', f);
    this.busy.set(save ? 'save' : 'preview');
    this.error.set(null);
    try {
      const r = await firstValueFrom(this.http.post<ImportResult>(`/api/donor-history/import?save=${save}`, data));
      if (save) {
        this.toast.add({ severity: 'success', summary: 'Earlier totals loaded',
          detail: `${r.totals} donor totals, ${this.branding.money(r.amount)}` + (r.newContacts ? `, ${r.newContacts} new contacts` : ''), life: 8000 });
        this.preview.set(null);
        this.file.set(null);
        this.refresh();
        this.changed.emit();
      } else {
        this.preview.set(r);
      }
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not read the file. Please check it is a CSV file.');
      this.preview.set(null);
    } finally {
      this.busy.set(null);
    }
  }

  async removeImported(year: number): Promise<void> {
    if (!confirm(`Remove the totals loaded for ${year}? Archived totals stay.`)) return;
    this.busy.set('rm' + year);
    try {
      const r = await firstValueFrom(this.http.delete<{ removed: number }>(`/api/donor-history/import/${year}`));
      this.toast.add({ severity: 'info', summary: `Removed ${r.removed} loaded totals for ${year}` });
      this.refresh();
      this.changed.emit();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not removed', detail: await this.detail(e) });
    } finally {
      this.busy.set(null);
    }
  }

  protected loadPreview(): void {
    this.archivePreview.set(null);
    this.confirmText = '';
    if (!this.year) return;
    this.http.get<Preview>(`/api/donor-history/archives/${this.year}/preview`).subscribe({
      next: (p) => this.archivePreview.set(p),
      error: async (e) => this.toast.add({ severity: 'error', summary: 'Sorry', detail: await this.detail(e) }),
    });
  }

  async archive(year: number): Promise<void> {
    this.busy.set('archive');
    try {
      const a = await firstValueFrom(this.http.post<Archived>(`/api/donor-history/archives/${year}?confirm=${year}`, {}));
      this.toast.add({ severity: 'success', summary: `${year} archived`,
        detail: `${a.donations} donations (${this.branding.money(a.total)}) saved to ${a.fileName} and removed.`, life: 10000 });
      this.archivePreview.set(null);
      this.year = null;
      this.confirmText = '';
      this.refresh();
      this.changed.emit();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not archived', detail: await this.detail(e), life: 10000 });
    } finally {
      this.busy.set(null);
    }
  }

  async template(): Promise<void> {
    await this.save('/api/donor-history/import/template', 'sevadesk-previous-years-template.csv', 'template');
  }

  async download(a: Archived): Promise<void> {
    await this.save(`/api/donor-history/archives/${a.year}/csv`, a.fileName, 'csv' + a.year);
  }

  private async save(url: string, name: string, key: string): Promise<void> {
    this.busy.set(key);
    try {
      const blob = await firstValueFrom(this.http.get(url, { responseType: 'blob' }));
      const link = document.createElement('a');
      link.href = URL.createObjectURL(blob);
      link.download = name;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Could not download', detail: await this.detail(e) });
    } finally {
      this.busy.set(null);
    }
  }

  private async detail(e: unknown): Promise<string> {
    const err = (e as HttpErrorResponse).error;
    try {
      if (err instanceof Blob) return JSON.parse(await err.text()).detail ?? 'Please try again.';
      return err?.detail ?? 'Please try again.';
    } catch {
      return 'Please try again.';
    }
  }
}
