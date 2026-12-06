import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, inject, model, output, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { BrandingService } from '../../core/branding.service';

interface ImportResult {
  saved: boolean;
  rows: number;
  recorded: number;
  total: number;
  newContacts: number;
  newFunds: string[];
  duplicates: number;
  skipped: number;
  problems: { row: number; message: string }[];
  ignoredColumns: string[];
}

/**
 * Record many donations at once from a CSV file: download the template, choose the filled-in file, check the
 * preview (nothing is saved yet), then import. Each donation gets its own receipt number.
 */
@Component({
  selector: 'sd-donation-import',
  imports: [Button, Dialog],
  templateUrl: './donation-import.html',
})
export class DonationImport {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);

  readonly visible = model(false);
  readonly imported = output<void>();

  protected readonly file = signal<File | null>(null);
  protected readonly preview = signal<ImportResult | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  async downloadTemplate(): Promise<void> {
    const blob = await firstValueFrom(this.http.get('/api/donations/import/template', { responseType: 'blob' }));
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'sevadesk-donations-template.csv';
    a.click();
    URL.revokeObjectURL(url);
  }

  async choose(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const f = input.files?.[0] ?? null;
    input.value = '';
    this.file.set(f);
    this.preview.set(null);
    this.error.set(null);
    if (f) await this.send(false);
  }

  async importNow(): Promise<void> {
    await this.send(true);
  }

  close(): void {
    this.visible.set(false);
    this.file.set(null);
    this.preview.set(null);
    this.error.set(null);
  }

  private async send(save: boolean): Promise<void> {
    const f = this.file();
    if (!f) return;
    if (f.size > 4 * 1024 * 1024) {
      this.error.set('The file is larger than 4 MB. Please split it into smaller files.');
      return;
    }
    const data = new FormData();
    data.append('file', f);
    this.busy.set(true);
    this.error.set(null);
    try {
      const result = await firstValueFrom(this.http.post<ImportResult>(`/api/donations/import?save=${save}`, data));
      if (save) {
        this.toast.add({
          severity: 'success',
          summary: 'Donations imported',
          detail: `${result.recorded} recorded, ${this.branding.money(result.total)}`
            + (result.duplicates ? `, ${result.duplicates} already recorded` : '')
            + (result.skipped ? `, ${result.skipped} ${result.skipped === 1 ? 'row' : 'rows'} skipped` : ''),
          life: 8000,
        });
        this.imported.emit();
        this.close();
      } else {
        this.preview.set(result);
      }
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not read the file. Please check it is a CSV file.');
      this.preview.set(null);
    } finally {
      this.busy.set(false);
    }
  }
}
