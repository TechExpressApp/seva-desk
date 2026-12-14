import { HttpClient } from '@angular/common/http';
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';
import { Giving, MyProfile, UpcomingEvent } from './me.models';

/** The app's home: what's coming up, this year's giving, and quick ways in. */
@Component({
  selector: 'sd-home',
  imports: [DatePipe, RouterLink],
  template: `
    @if (welcome()) {
      <div class="sd-card welcome" role="status">
        <b>Welcome, {{ auth.firstName() }}!</b> Your email is confirmed and you're signed in.
        @if (!profile()?.phone) {
          <a routerLink="/profile">Add your phone and address</a> so the temple can reach you.
        }
      </div>
    }

    <section class="sd-card">
      <div class="head">
        <h2>Coming up</h2>
        <a routerLink="/events">All events →</a>
      </div>
      @if (events() === null) {
        <p class="sd-muted">Loading…</p>
      } @else if (!events()!.length) {
        <p class="sd-muted">No upcoming events right now. Please check back soon.</p>
      } @else {
        <ul class="events">
          @for (e of events()!.slice(0, 3); track e.id) {
            <li>
              <a routerLink="/events" [fragment]="e.id">
                <span class="date">
                  <b>{{ e.startsAt | date: 'd' }}</b>
                  <small>{{ e.startsAt | date: 'MMM' }}</small>
                </span>
                <span class="what">
                  <b>{{ e.title }}</b>
                  <small class="sd-muted">{{ e.startsAt | date: 'EEE, h:mm a' }}@if (e.location) { · {{ e.location }} }</small>
                </span>
                @if (e.registered) { <span class="tag">Registered</span> }
              </a>
            </li>
          }
        </ul>
      }
    </section>

    <section class="sd-card">
      <div class="head">
        <h2>My giving</h2>
        <a routerLink="/giving">History & receipts →</a>
      </div>
      @if (thisYear(); as y) {
        <p class="big">{{ branding.money(y.total) }}</p>
        <p class="sd-muted">{{ y.gifts }} {{ y.gifts === 1 ? 'gift' : 'gifts' }} in {{ y.year }}. Thank you for your seva!</p>
      } @else {
        <p class="sd-muted">No donations recorded under {{ auth.user()?.email }} this year yet.</p>
      }
    </section>

    <nav class="tiles" aria-label="Quick links">
      <a routerLink="/donate"><i class="pi pi-gift" aria-hidden="true"></i>Donate</a>
      <a routerLink="/ask"><i class="pi pi-comments" aria-hidden="true"></i>Ask Prabhuji</a>
      <a routerLink="/songs"><i class="pi pi-book" aria-hidden="true"></i>Songs</a>
      <a routerLink="/profile"><i class="pi pi-user" aria-hidden="true"></i>My profile</a>
      @if (auth.adminHome(); as admin) {
        <a [routerLink]="admin"><i class="pi pi-shield" aria-hidden="true"></i>Admin</a>
      }
    </nav>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 14px; max-width: 760px; }
    .welcome { background: var(--sd-soft); a { color: var(--sd-primary); } }
    .head { display: flex; justify-content: space-between; align-items: baseline; gap: 8px;
      h2 { margin: 0 0 8px; } a { color: var(--sd-primary); text-decoration: none; font-size: 0.9rem; white-space: nowrap; } }
    .events { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 6px;
      a { display: flex; align-items: center; gap: 12px; padding: 8px; border-radius: 10px; color: inherit; text-decoration: none;
        &:hover { background: var(--sd-soft); } } }
    .date { flex: none; width: 46px; text-align: center; border-radius: 10px; padding: 4px 0; background: var(--sd-soft);
      color: var(--sd-primary); display: flex; flex-direction: column; line-height: 1.1;
      b { font-size: 1.2rem; } small { text-transform: uppercase; font-size: 0.7rem; } }
    .what { flex: 1; display: flex; flex-direction: column; min-width: 0; }
    .tag { font-size: 0.72rem; padding: 2px 8px; border-radius: 999px; background: #e8f4ec; color: #2f7a45; white-space: nowrap; }
    .big { font-family: var(--sd-font-display); font-size: 2rem; color: var(--sd-primary); margin: 0; }
    .tiles { display: grid; grid-template-columns: repeat(auto-fill, minmax(140px, 1fr)); gap: 10px;
      a { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 18px 10px; border-radius: var(--sd-radius, 14px);
        background: var(--sd-surface); border: 1px solid var(--sd-line); color: var(--sd-ink); text-decoration: none; font-weight: 500;
        i { font-size: 1.4rem; color: var(--sd-primary); } &:hover { border-color: var(--sd-primary); } } }
  `,
})
export class Home implements OnInit {
  private readonly http = inject(HttpClient);
  protected readonly auth = inject(AuthService);
  protected readonly branding = inject(BrandingService);

  /** ?welcome=1 right after confirming the email */
  readonly welcome = input<string>();

  protected readonly events = signal<UpcomingEvent[] | null>(null);
  protected readonly giving = signal<Giving | null>(null);
  protected readonly profile = signal<MyProfile | null>(null);
  protected readonly thisYear = computed(() => {
    const y = this.giving()?.years[0];
    return y && y.year === new Date().getFullYear() ? y : null;
  });

  ngOnInit(): void {
    this.http.get<UpcomingEvent[]>('/api/me/events').subscribe({ next: (e) => this.events.set(e), error: () => this.events.set([]) });
    this.http.get<Giving>('/api/me/donations').subscribe((g) => this.giving.set(g));
    if (this.welcome()) this.http.get<MyProfile>('/api/me/profile').subscribe((p) => this.profile.set(p));
  }
}
