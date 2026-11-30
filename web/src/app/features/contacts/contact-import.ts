import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, inject, model, output, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';

interface ImportResult {
  saved: boolean;
  rows: number;
  created: number;
  updated: number;
  unchanged: number;
  skipped: number;
  problems: { row: number; message: string }[];
  ignoredColumns: string[];
}

/**
 * Bulk import from a CSV file: download the template, choose the filled-in file, check the preview
 * (nothing is saved yet), then import.
 */
@Component({
  selector: 'sd-contact-import',
  imports: [Button, Dialog],
  templateUrl: './contact-import.html',
})
export class ContactImport {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  readonly visible = model(false);
  readonly imported = output<void>();

  protected readonly file = signal<File | null>(null);
  protected readonly preview = signal<ImportResult | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  async downloadTemplate(): Promise<void> {
    const blob = await firstValueFrom(this.http.get('/api/contacts/import/template', { responseType: 'blob' }));
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'sevadesk-contacts-template.csv';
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

  reset(): void {
    this.file.set(null);
    this.preview.set(null);
    this.error.set(null);
  }

  close(): void {
    this.visible.set(false);
    this.reset();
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
      const result = await firstValueFrom(this.http.post<ImportResult>(`/api/contacts/import?save=${save}`, data));
      if (save) {
        this.toast.add({
          severity: 'success',
          summary: 'Contacts imported',
          detail: `${result.created} new, ${result.updated} updated` + (result.skipped ? `, ${result.skipped} rows skipped` : ''),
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
