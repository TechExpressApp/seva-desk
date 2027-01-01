import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { InputText } from 'primeng/inputtext';
import { LookSettings } from './look-settings';

interface CalendarSettings {
  calendarUrl: string | null;
  changedAt: string | null;
}

/** What administrators can change on the public website themselves: the year's calendar link, and the look and feel. */
@Component({
  selector: 'sd-website-settings',
  imports: [DatePipe, FormsModule, Button, InputText, LookSettings],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Website settings</h1>
        <p>Changes appear on the temple’s website right away.</p>
      </div>
    </div>

    <form class="sd-card" (ngSubmit)="save()">
      <h2>Temple calendar</h2>
      <p class="sd-muted">
        The website menu’s “Temple Calendar” opens this link. Each year, upload the new calendar (for example to
        OneDrive), copy its sharing link and paste it here. Set the sharing to <b>anyone with the link can view</b>.
      </p>
      <div class="sd-form">
        <label class="full">Calendar link
          <input pInputText type="text" inputmode="url" name="calendarUrl" [(ngModel)]="url" maxlength="1000"
                 placeholder="https://…" autocomplete="off" [disabled]="!current()" fluid />
        </label>
      </div>
      @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
      <div class="actions">
        <p-button type="submit" label="Save" icon="pi pi-check" [loading]="saving()"
                  [disabled]="!current() || url.trim() === (current()?.calendarUrl ?? '')" />
        @if (current()?.calendarUrl; as link) {
          <a [href]="link" target="_blank" rel="noopener">Open the calendar now on the website</a>
        }
        @if (current()?.changedAt; as at) { <span class="sd-muted">Last changed {{ at | date: 'd MMM y' }}</span> }
      </div>
    </form>

    <sd-look-settings />
  `,
  styles: `
    form { max-width: 720px; }
    form p { margin: 0 0 14px; }
    .sd-error { margin: 10px 0 0; }
    .actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 18px; margin-top: 14px; }
  `,
})
export class WebsiteSettings {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  /** What the website uses now; null until loaded */
  protected readonly current = signal<CalendarSettings | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected url = '';

  constructor() {
    this.http.get<CalendarSettings>('/api/website-settings').subscribe({
      next: (s) => this.show(s),
      error: () => this.error.set('Could not load the settings. Please try again.'),
    });
  }

  async save(): Promise<void> {
    this.saving.set(true);
    this.error.set(null);
    try {
      this.show(await firstValueFrom(
        this.http.put<CalendarSettings>('/api/website-settings/calendar', { calendarUrl: this.url.trim() })));
      this.toast.add({ severity: 'success', summary: 'Calendar link saved', detail: 'The website now opens the new calendar.' });
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save the link. Please try again.');
    } finally {
      this.saving.set(false);
    }
  }

  private show(s: CalendarSettings): void {
    this.current.set(s);
    this.url = s.calendarUrl ?? '';
  }
}
