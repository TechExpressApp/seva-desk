import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { SiteUrlPipe } from '../../core/site-url.pipe';
import { MyProfile, MyRegistration, UpcomingEvent } from './me.models';

/** Upcoming events with one-tap registration, and the events I've registered for. */
@Component({
  selector: 'sd-my-events',
  imports: [DatePipe, ReactiveFormsModule, Button, Dialog, InputNumber, InputText, SiteUrlPipe],
  template: `
    <div class="sd-page-head"><div><h1>Events</h1><p>Festivals, classes and programs at the temple.</p></div></div>

    @if (events() === null) {
      <p class="sd-muted">Loading…</p>
    } @else if (!events()!.length) {
      <div class="sd-card sd-muted">No upcoming events right now. Please check back soon.</div>
    }
    <div class="list">
      @for (e of events(); track e.id) {
        <article class="sd-card event" [id]="e.id">
          @if (e.pictureUrl) { <img [src]="e.pictureUrl | siteUrl" alt="" loading="lazy" /> }
          <div class="body">
            <p class="when">{{ e.startsAt | date: 'EEEE, d MMMM y · h:mm a' }}</p>
            <h2>{{ e.title }}</h2>
            @if (e.location) { <p class="sd-muted where"><i class="pi pi-map-marker" aria-hidden="true"></i> {{ e.location }}</p> }
            @if (e.summary) { <p>{{ e.summary }}</p> }
            @if (e.registered) {
              <p class="done"><i class="pi pi-check-circle" aria-hidden="true"></i> You're registered</p>
            } @else {
              <p-button label="Register" icon="pi pi-ticket" (onClick)="open(e)" />
            }
          </div>
        </article>
      }
    </div>

    @if (mine().length) {
      <section class="sd-card">
        <h2>My registrations</h2>
        <ul class="mine">
          @for (r of mine(); track $index) {
            <li><b>{{ r.eventName }}</b>
              <span class="sd-muted">{{ (r.eventStartsAt ?? r.registeredAt) | date: 'd MMM y' }}</span></li>
          }
        </ul>
      </section>
    }

    <p-dialog [header]="'Register for ' + (choosing()?.title ?? '')" [visible]="!!choosing()"
              (visibleChange)="!$event && choosing.set(null)" [modal]="true" [style]="{ width: 'min(480px, 96vw)' }">
      <form [formGroup]="form" (ngSubmit)="register()" class="sd-form" id="reg-form">
        <label class="full">Phone (WhatsApp) <input pInputText type="tel" formControlName="phone" autocomplete="tel" fluid /></label>
        <label>City <input pInputText formControlName="city" autocomplete="address-level2" fluid /></label>
        <label>State <input pInputText formControlName="state" autocomplete="address-level1" fluid /></label>
        <label>Age <p-inputnumber formControlName="age" [min]="0" [max]="120" [useGrouping]="false" inputId="age" fluid /></label>
        @if (error()) { <p class="sd-error full" role="alert">{{ error() }}</p> }
      </form>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="choosing.set(null)" />
        <p-button label="Register" icon="pi pi-check" (onClick)="register()" [loading]="saving()" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .list { display: flex; flex-direction: column; gap: 14px; margin-bottom: 14px; max-width: 760px; }
    .event { display: grid; grid-template-columns: 180px 1fr; gap: 16px; padding: 0; overflow: hidden;
      img { width: 100%; height: 100%; object-fit: cover; min-height: 140px; }
      .body { padding: 16px 16px 16px 0; } h2 { margin: 2px 0 6px; } p { margin: 0 0 8px; } }
    .event:not(:has(img)) { grid-template-columns: 1fr; .body { padding: 16px; } }
    @media (max-width: 600px) { .event { grid-template-columns: 1fr; img { max-height: 200px; } .body { padding: 0 16px 16px; } } }
    .when { color: var(--sd-primary); font-weight: 600; font-size: 0.88rem; }
    .done { color: #2f7a45; font-weight: 600; }
    .mine { list-style: none; padding: 0; margin: 0; li { display: flex; justify-content: space-between; gap: 10px; padding: 8px 0;
      border-bottom: 1px solid var(--sd-line); } li:last-child { border: 0; } }
    section.sd-card { max-width: 760px; }
  `,
})
export class MyEvents implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly events = signal<UpcomingEvent[] | null>(null);
  protected readonly mine = signal<MyRegistration[]>([]);
  protected readonly choosing = signal<UpcomingEvent | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  private profile: MyProfile | null = null;

  protected readonly form = inject(FormBuilder).group({
    phone: ['', [Validators.required, Validators.pattern(/^\+?[0-9 ()\-.]{7,30}$/)]],
    city: ['', Validators.required],
    state: ['', Validators.required],
    age: [null as number | null, [Validators.required, Validators.min(0), Validators.max(120)]],
  });

  ngOnInit(): void {
    this.load();
    this.http.get<MyProfile>('/api/me/profile').subscribe((p) => (this.profile = p));
  }

  private load(): void {
    this.http.get<UpcomingEvent[]>('/api/me/events').subscribe({ next: (e) => this.events.set(e), error: () => this.events.set([]) });
    this.http.get<MyRegistration[]>('/api/me/registrations').subscribe((r) => this.mine.set(r));
  }

  open(e: UpcomingEvent): void {
    const p = this.profile;
    let age: number | null = null;
    if (p?.birthDate) age = Math.floor((Date.now() - new Date(p.birthDate).getTime()) / (365.25 * 24 * 3600 * 1000));
    this.form.reset({ phone: p?.phone ?? '', city: p?.city ?? '', state: p?.state ?? '', age });
    this.error.set(null);
    this.choosing.set(e);
  }

  async register(): Promise<void> {
    const e = this.choosing();
    if (!e) return;
    const c = this.form.controls;
    if (c.phone.invalid) return this.error.set('Please enter your phone number, e.g. +1 732 555 0100.');
    if (c.city.invalid || c.state.invalid) return this.error.set('Please enter your city and state.');
    if (c.age.invalid) return this.error.set('Please enter your age.');
    this.saving.set(true);
    this.error.set(null);
    try {
      await firstValueFrom(this.http.post(`/api/me/events/${e.id}/register`, this.form.getRawValue()));
      this.toast.add({ severity: 'success', summary: "You're registered", detail: e.title });
      this.choosing.set(null);
      this.load();
    } catch (err) {
      this.error.set((err as HttpErrorResponse).error?.detail ?? 'Could not register. Please try again.');
    } finally {
      this.saving.set(false);
    }
  }
}
