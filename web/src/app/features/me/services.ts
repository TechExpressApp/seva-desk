import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, input, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';

interface MyService {
  id: string; name: string; qualificationLabel: string; date: string; startTime: string; endTime: string;
  notes: string | null; canWithdraw: boolean;
}
interface OpenService {
  id: string; name: string; date: string; startTime: string; endTime: string; notes: string | null;
  needed: number; taken: number; joined: boolean;
}

/**
 * My services: what the temple has given me, and services open to anyone that I can join (or leave) myself.
 * ?join=<id> (the Join button on the website's /volunteer page) highlights that service and scrolls to it.
 */
@Component({
  selector: 'sd-my-services',
  imports: [Button],
  template: `
    <section class="sd-card">
      <h2>My services</h2>
      @if (upcoming() === null) {
        <p class="sd-muted">Loading…</p>
      } @else if (!upcoming()!.length) {
        <p class="sd-muted">You have no services coming up. You can join a service below.</p>
      } @else {
        <ul class="list">
          @for (s of upcoming()!; track s.id) {
            <li>
              <span class="date"><b>{{ day(s.date) }}</b><small>{{ month(s.date) }}</small></span>
              <span class="what">
                <b>{{ s.name }}</b>
                <small class="sd-muted">{{ weekday(s.date) }}, {{ time(s.startTime) }} – {{ time(s.endTime) }} · {{ s.qualificationLabel }}</small>
                @if (s.notes) { <small>{{ s.notes }}</small> }
              </span>
              @if (s.canWithdraw) {
                <p-button label="Leave" size="small" [text]="true" severity="secondary" [loading]="busy() === s.id" (onClick)="leave(s.id, s.name)" />
              }
            </li>
          }
        </ul>
      }
    </section>

    <section class="sd-card">
      <h2>Services you can join</h2>
      <p class="sd-muted">Anyone can do these. The next 60 days are shown.</p>
      @if (missing()) {
        <p class="notice">Sorry, that service is full or no longer open. Here are the others you can join.</p>
      }
      @if (open() === null) {
        <p class="sd-muted">Loading…</p>
      } @else if (!open()!.length) {
        <p class="sd-muted">No services need help right now. Please check back soon.</p>
      } @else {
        <ul class="list">
          @for (s of open()!; track s.id) {
            <li [id]="'service-' + s.id" [class.chosen]="s.id === join()">
              <span class="date"><b>{{ day(s.date) }}</b><small>{{ month(s.date) }}</small></span>
              <span class="what">
                <b>{{ s.name }}</b>
                <small class="sd-muted">{{ weekday(s.date) }}, {{ time(s.startTime) }} – {{ time(s.endTime) }}
                  · {{ s.needed - s.taken }} of {{ s.needed }} {{ s.needed === 1 ? 'place' : 'places' }} left</small>
                @if (s.notes) { <small>{{ s.notes }}</small> }
              </span>
              @if (s.joined) {
                <span class="tag">Joined</span>
              } @else {
                <p-button label="Join" size="small" [loading]="busy() === s.id" (onClick)="signUp(s.id, s.name)" />
              }
            </li>
          }
        </ul>
      }
    </section>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 14px; max-width: 760px; }
    h2 { margin: 0 0 8px; }
    .list { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px;
      li { display: flex; align-items: center; gap: 12px; padding: 8px; border-radius: 10px; border: 1px solid var(--sd-line); } }
    .date { flex: none; width: 46px; text-align: center; border-radius: 10px; padding: 4px 0; background: var(--sd-soft);
      color: var(--sd-primary); display: flex; flex-direction: column; line-height: 1.1;
      b { font-size: 1.2rem; } small { text-transform: uppercase; font-size: 0.7rem; } }
    .what { flex: 1; display: flex; flex-direction: column; min-width: 0; gap: 2px; }
    .list li.chosen { border-color: var(--sd-primary); box-shadow: 0 0 0 2px color-mix(in srgb, var(--sd-primary) 25%, transparent); }
    .notice { margin: 0 0 10px; padding: 8px 10px; border-radius: 8px; background: #fff4e5; color: #8a5300; }
    .tag { font-size: 0.72rem; padding: 2px 8px; border-radius: 999px; background: #e8f4ec; color: #2f7a45; white-space: nowrap; }
  `,
})
export class MyServices implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly upcoming = signal<MyService[] | null>(null);
  protected readonly open = signal<OpenService[] | null>(null);
  protected readonly busy = signal<string | null>(null);
  /** ?join=<service id> from the website */
  readonly join = input<string>();
  protected readonly missing = signal(false);
  private shown = false;

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.http.get<{ upcoming: MyService[]; open: OpenService[] }>('/api/me/services').subscribe({
      next: (r) => { this.upcoming.set(r.upcoming); this.open.set(r.open); this.showChosen(r.open); },
      error: () => { this.upcoming.set([]); this.open.set([]); },
    });
  }

  /** Once, after the first load: scroll to the service picked on the website, or say it is no longer open. */
  private showChosen(open: OpenService[]): void {
    const id = this.join();
    if (!id || this.shown) return;
    this.shown = true;
    if (!open.some((s) => s.id === id)) { this.missing.set(true); return; }
    setTimeout(() => document.getElementById('service-' + id)?.scrollIntoView({ behavior: 'smooth', block: 'center' }));
  }

  async signUp(id: string, name: string): Promise<void> {
    await this.act(id, () => this.http.post(`/api/me/services/${id}/signup`, {}), 'Thank you! You joined ' + name);
  }

  async leave(id: string, name: string): Promise<void> {
    await this.act(id, () => this.http.delete(`/api/me/services/${id}/signup`), 'You left ' + name);
  }

  private async act(id: string, call: () => import('rxjs').Observable<unknown>, done: string): Promise<void> {
    this.busy.set(id);
    try {
      await firstValueFrom(call());
      this.toast.add({ severity: 'success', summary: done });
      this.load();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Sorry', detail: (e as HttpErrorResponse).error?.detail ?? 'Please try again.' });
    } finally {
      this.busy.set(null);
    }
  }

  protected day(iso: string): string { return String(Number(iso.slice(8, 10))); }
  protected month(iso: string): string { return this.parse(iso).toLocaleDateString('en-US', { month: 'short' }); }
  protected weekday(iso: string): string { return this.parse(iso).toLocaleDateString('en-US', { weekday: 'long' }); }
  protected time(t: string): string {
    const [h, m] = t.split(':').map(Number);
    return `${((h + 11) % 12) + 1}:${String(m).padStart(2, '0')} ${h < 12 ? 'AM' : 'PM'}`;
  }
  private parse(iso: string): Date {
    const [y, m, d] = iso.split('-').map(Number);
    return new Date(y, m - 1, d);
  }
}
