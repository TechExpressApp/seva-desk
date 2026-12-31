import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { TitleCasePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subject, debounceTime, firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Dialog } from 'primeng/dialog';
import { InputNumber } from 'primeng/inputnumber';
import { InputText } from 'primeng/inputtext';
import { Select } from 'primeng/select';
import { Tag } from 'primeng/tag';

type Qualification = 'SECOND_INITIATION' | 'FIRST_INITIATION' | 'CORE_DEVOTEE' | 'ANYONE';
type Status = 'VISITOR' | 'PRACTICING' | 'SHELTER' | 'FIRST_INITIATED' | 'SECOND_INITIATED' | null;

interface Assignee { contactId: string; name: string; email: string | null; selfSignup: boolean }
interface Service {
  id: string; name: string; qualification: Qualification; qualificationLabel: string; date: string;
  startTime: string; endTime: string; needed: number; notes: string | null; seriesId: string | null; assigned: Assignee[];
}
interface Devotee { contactId: string; name: string; email: string | null; phone: string | null; status: Status; coreDevotee: boolean }

const QUALIFICATIONS: { value: Qualification; label: string; who: string }[] = [
  { value: 'SECOND_INITIATION', label: 'Second Initiation', who: 'Second initiated devotees' },
  { value: 'FIRST_INITIATION', label: 'First Initiation', who: 'First or second initiated devotees' },
  { value: 'CORE_DEVOTEE', label: 'Core Devotee', who: 'Core devotees' },
  { value: 'ANYONE', label: 'Anyone', who: 'Any devotee' },
];
const DAYS = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'];

/** Who may do a service (as on the server): second initiated also counts as first initiated. */
function allows(q: Qualification, s: Status, core: boolean): boolean {
  switch (q) {
    case 'SECOND_INITIATION': return s === 'SECOND_INITIATED';
    case 'FIRST_INITIATION': return s === 'FIRST_INITIATED' || s === 'SECOND_INITIATED';
    case 'CORE_DEVOTEE': return core;
    default: return true;
  }
}

/**
 * Volunteer services for coordinators: a week of services on the right, devotees on the left. Drag a devotee onto a
 * service to assign them (or tap a devotee, then "Assign" on a service, on a phone). Only qualified devotees can go
 * on Second Initiation, First Initiation and Core Devotee services; anyone can do Anyone services, and devotees can
 * also join those in the app.
 */
@Component({
  selector: 'sd-volunteers',
  imports: [FormsModule, TitleCasePipe, Button, Dialog, InputNumber, InputText, Select, Tag],
  template: `
    <div class="sd-page-head">
      <div>
        <h1>Volunteer services</h1>
        <p>Drag a devotee onto a service to assign them. Second Initiation: second initiated; First Initiation: first or
          second initiated; Core Devotee: core devotees; Anyone: any devotee (devotees can also join these in the app).</p>
      </div>
      <p-button label="Add service" icon="pi pi-plus" (onClick)="openNew()" />
    </div>

    <div class="week-bar">
      <p-button icon="pi pi-chevron-left" [text]="true" ariaLabel="Previous week" (onClick)="moveWeek(-7)" />
      <b>{{ weekLabel() }}</b>
      <p-button icon="pi pi-chevron-right" [text]="true" ariaLabel="Next week" (onClick)="moveWeek(7)" />
      <p-button label="This week" [text]="true" size="small" (onClick)="goToday()" />
      <input pInputText type="date" [ngModel]="weekStart()" (ngModelChange)="jumpTo($event)" aria-label="Go to date" />
    </div>

    <div class="layout">
      <aside class="sd-card devotees">
        <div class="tabs" role="tablist">
          @for (f of filters; track f.value) {
            <button type="button" role="tab" [class.on]="filter() === f.value" [attr.aria-selected]="filter() === f.value"
                    (click)="setFilter(f.value)">{{ f.label }}</button>
          }
        </div>
        <input pInputText type="search" placeholder="Search devotees" aria-label="Search devotees"
               (input)="search$.next($any($event.target).value)" fluid />
        <p class="sd-muted hint">{{ filterHint() }}</p>
        <ul>
          @for (d of devotees(); track d.contactId) {
            <li draggable="true" (dragstart)="dragStart($event, d)" (dragend)="dragging.set(null)"
                [class.picked]="picked()?.contactId === d.contactId" (click)="pick(d)" tabindex="0" (keydown.enter)="pick(d)"
                [title]="'Drag onto a service, or tap then choose Assign'">
              <i class="pi pi-bars grip" aria-hidden="true"></i>
              <span class="who"><b>{{ d.name }}</b><small class="sd-muted">{{ statusLabel(d.status) }}</small></span>
              @if (d.coreDevotee) { <p-tag value="Core" severity="info" /> }
            </li>
          } @empty {
            <li class="sd-muted empty">No devotees here. Set a devotee's status (first or second initiated) or tick
              "Core devotee" on the Contacts page.</li>
          }
        </ul>
      </aside>

      <section class="days">
        @for (day of days(); track day.date) {
          <div class="day">
            <h3>{{ day.label }}</h3>
            @for (s of day.services; track s.id) {
              <div class="sd-card service" [class.full]="s.assigned.length >= s.needed"
                   [class.can-drop]="dragging() && canDrop(s, dragging()!)" [class.no-drop]="dragging() && !canDrop(s, dragging()!)"
                   (dragover)="dragOver($event, s)" (drop)="drop($event, s)">
                <div class="top">
                  <div>
                    <b>{{ s.name }}</b>
                    <small class="sd-muted">{{ time(s.startTime) }} – {{ time(s.endTime) }}</small>
                  </div>
                  <p-tag [value]="s.qualificationLabel" [severity]="s.qualification === 'SECOND_INITIATION' ? 'warn' : s.qualification === 'FIRST_INITIATION' ? 'success' : s.qualification === 'CORE_DEVOTEE' ? 'info' : 'secondary'" />
                </div>
                @if (s.notes) { <p class="sd-muted notes">{{ s.notes }}</p> }
                <div class="assigned">
                  @for (a of s.assigned; track a.contactId) {
                    <span class="chip" [title]="a.selfSignup ? 'Signed up in the app' : ''">
                      {{ a.name }}@if (a.selfSignup) { <i class="pi pi-mobile" aria-label="signed up in the app"></i> }
                      <button type="button" (click)="unassign(s, a)" [attr.aria-label]="'Remove ' + a.name">×</button>
                    </span>
                  }
                  @for (n of open(s); track $index) { <span class="slot">Open</span> }
                </div>
                <div class="foot">
                  <small class="sd-muted">{{ s.assigned.length }} of {{ s.needed }}</small>
                  <span>
                    @if (picked(); as p) {
                      @if (s.assigned.length < s.needed && canDrop(s, p)) {
                        <p-button [label]="'Assign ' + first(p.name)" size="small" [text]="true" (onClick)="assign(s, p)" />
                      }
                    }
                    <p-button icon="pi pi-pencil" [text]="true" severity="secondary" size="small" ariaLabel="Edit service" (onClick)="openEdit(s)" />
                    <p-button icon="pi pi-trash" [text]="true" severity="secondary" size="small" ariaLabel="Delete service" (onClick)="deleting.set(s)" />
                  </span>
                </div>
              </div>
            } @empty {
              <p class="sd-muted none">No services</p>
            }
          </div>
        }
      </section>
    </div>

    <!-- Add / edit a service -->
    <p-dialog [header]="editing() ? 'Edit service' : 'Add service'" [visible]="formOpen()" (visibleChange)="formOpen.set($event)"
              [modal]="true" [style]="{ width: 'min(620px, 96vw)' }">
      <div class="sd-form">
        <label class="full">Service name <input pInputText [(ngModel)]="f.name" maxlength="120" placeholder="e.g. Mangala Arati" fluid /></label>
        <label class="full">Qualification
          <p-select [(ngModel)]="f.qualification" [options]="qualifications" optionLabel="label" optionValue="value" appendTo="body" fluid>
            <ng-template #item let-q><span>{{ q.label }} <small class="sd-muted">· {{ q.who }}</small></span></ng-template>
          </p-select>
        </label>
        <label>{{ editing() ? 'Date' : 'First date' }} <input pInputText type="date" [(ngModel)]="f.date" fluid /></label>
        <label>Devotees needed <p-inputnumber [(ngModel)]="f.needed" [min]="1" [max]="100" [showButtons]="true" fluid /></label>
        <label>Start time <input pInputText type="time" [(ngModel)]="f.startTime" fluid /></label>
        <label>End time <input pInputText type="time" [(ngModel)]="f.endTime" fluid /></label>
        @if (!editing()) {
          <label>Repeat
            <p-select [(ngModel)]="f.repeat" [options]="repeats" optionLabel="label" optionValue="value" appendTo="body" fluid />
          </label>
          @if (f.repeat !== 'NONE') {
            <label>Until <input pInputText type="date" [(ngModel)]="f.until" fluid /></label>
          }
          @if (f.repeat === 'WEEKLY') {
            <div class="full weekdays">
              @for (d of dayNames; track d) {
                <label><input type="checkbox" [checked]="f.days.includes(d)" (change)="toggleDay(d)" /> {{ d.slice(0, 3) | titlecase }}</label>
              }
            </div>
          }
        }
        <label class="full">Notes <input pInputText [(ngModel)]="f.notes" maxlength="500" placeholder="e.g. Bring dhoti; meet at the altar" fluid /></label>
        @if (formError()) { <p class="full sd-error" role="alert">{{ formError() }}</p> }
      </div>
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="formOpen.set(false)" />
        <p-button [label]="editing() ? 'Save' : 'Add'" [loading]="saving()" (onClick)="save()" />
      </ng-template>
    </p-dialog>

    <!-- Delete -->
    <p-dialog header="Delete service" [visible]="!!deleting()" (visibleChange)="!$event && deleting.set(null)" [modal]="true"
              [style]="{ width: 'min(480px, 94vw)' }">
      @if (deleting(); as s) {
        <p>Delete <b>{{ s.name }}</b> on {{ dayLabel(s.date) }}?
          @if (s.assigned.length) { The {{ s.assigned.length }} devotee(s) on it will be emailed that it is cancelled. }</p>
      }
      <ng-template #footer>
        <p-button label="Cancel" [text]="true" severity="secondary" (onClick)="deleting.set(null)" />
        @if (deleting()?.seriesId) {
          <p-button label="This and following" severity="danger" [outlined]="true" (onClick)="remove(true)" />
        }
        <p-button [label]="deleting()?.seriesId ? 'Only this one' : 'Delete'" severity="danger" (onClick)="remove(false)" />
      </ng-template>
    </p-dialog>
  `,
  styles: `
    .week-bar { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-bottom: 12px; input { width: 160px; } }
    .layout { display: grid; grid-template-columns: 280px 1fr; gap: 14px; align-items: start; }
    @media (max-width: 860px) { .layout { grid-template-columns: 1fr; } }
    .devotees { position: sticky; top: 12px; display: flex; flex-direction: column; gap: 8px; max-height: calc(100vh - 40px);
      ul { list-style: none; margin: 0; padding: 0; overflow: auto; display: flex; flex-direction: column; gap: 4px; }
      li { display: flex; align-items: center; gap: 8px; padding: 6px 8px; border: 1px solid var(--sd-line); border-radius: 8px;
        cursor: grab; background: var(--sd-surface); &.picked { border-color: var(--sd-primary); background: var(--sd-soft); }
        &.empty { cursor: default; border-style: dashed; font-size: 0.85rem; } }
      .grip { color: var(--sd-muted, #999); font-size: 0.8rem; }
      .who { flex: 1; display: flex; flex-direction: column; min-width: 0; small { font-size: 0.75rem; } } }
    .tabs { display: flex; gap: 4px; flex-wrap: wrap;
      button { border: 1px solid var(--sd-line); background: none; border-radius: 999px; padding: 3px 10px; cursor: pointer; font-size: 0.8rem;
        &.on { background: var(--sd-primary); color: #fff; border-color: var(--sd-primary); } } }
    .hint { font-size: 0.78rem; margin: 0; }
    .days { display: flex; flex-direction: column; gap: 14px; }
    .day h3 { margin: 0 0 6px; font-size: 1rem; }
    .day .none { margin: 0; font-size: 0.85rem; }
    .day { display: flex; flex-direction: column; gap: 8px; }
    .service { padding: 10px 12px; border: 2px solid transparent; transition: border-color 0.1s;
      &.can-drop { border-color: var(--sd-primary); background: var(--sd-soft); }
      &.no-drop { opacity: 0.55; }
      .top { display: flex; justify-content: space-between; gap: 8px; align-items: flex-start; div { display: flex; flex-direction: column; } }
      .notes { margin: 4px 0 0; font-size: 0.82rem; }
      .assigned { display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0 4px; }
      .chip { display: inline-flex; align-items: center; gap: 4px; padding: 2px 4px 2px 10px; border-radius: 999px; background: #e8f4ec;
        color: #2f7a45; font-size: 0.85rem;
        button { border: none; background: none; cursor: pointer; color: inherit; font-size: 1rem; line-height: 1; padding: 0 4px; } }
      .slot { padding: 2px 10px; border-radius: 999px; border: 1px dashed var(--sd-line); color: var(--sd-muted, #999); font-size: 0.8rem; }
      .foot { display: flex; justify-content: space-between; align-items: center; } }
    .weekdays { display: flex; gap: 10px; flex-wrap: wrap; label { display: flex; gap: 4px; align-items: center; flex-direction: row; } }
  `,
})
export class Volunteers implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);

  protected readonly qualifications = QUALIFICATIONS;
  protected readonly dayNames = DAYS;
  protected readonly repeats = [
    { value: 'NONE', label: 'Does not repeat' },
    { value: 'DAILY', label: 'Every day' },
    { value: 'WEEKLY', label: 'Every week on…' },
  ];
  protected readonly filters = [
    { value: 'SECOND_INITIATION', label: 'Second initiated' },
    { value: 'FIRST_INITIATION', label: 'Initiated' },
    { value: 'CORE_DEVOTEE', label: 'Core' },
    { value: 'ALL', label: 'Everyone' },
  ];

  protected readonly weekStart = signal(this.monday(new Date()));
  protected readonly services = signal<Service[]>([]);
  protected readonly filter = signal('FIRST_INITIATION');
  protected readonly devotees = signal<Devotee[]>([]);
  protected readonly dragging = signal<Devotee | null>(null);
  protected readonly picked = signal<Devotee | null>(null);
  protected readonly search$ = new Subject<string>();
  private query = '';

  protected readonly formOpen = signal(false);
  protected readonly editing = signal<Service | null>(null);
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);
  protected readonly deleting = signal<Service | null>(null);
  protected f = this.blankForm();

  protected readonly days = computed(() => {
    const start = this.parse(this.weekStart());
    return Array.from({ length: 7 }, (_, i) => {
      const d = new Date(start);
      d.setDate(start.getDate() + i);
      const iso = this.iso(d);
      return { date: iso, label: this.dayLabel(iso), services: this.services().filter((s) => s.date === iso) };
    });
  });
  protected readonly weekLabel = computed(() => {
    const d = this.days();
    return `${this.dayLabel(d[0].date, true)} – ${this.dayLabel(d[6].date, true)}`;
  });
  protected readonly filterHint = computed(() => ({
    SECOND_INITIATION: 'Second initiated: can do Second Initiation, First Initiation and Anyone services.',
    FIRST_INITIATION: 'First and second initiated: can do First Initiation and Anyone services.',
    CORE_DEVOTEE: 'Core devotees (a label on the contact): can do Core Devotee services, plus what their initiation allows.',
    ALL: 'Everyone: anyone can do Anyone services.',
  })[this.filter()] ?? '');

  constructor() {
    this.search$.pipe(debounceTime(250), takeUntilDestroyed()).subscribe((q) => {
      this.query = q.trim();
      this.loadDevotees();
    });
  }

  ngOnInit(): void {
    this.load();
    this.loadDevotees();
  }

  load(): void {
    const d = this.days();
    this.http.get<Service[]>(`/api/volunteer-services?from=${d[0].date}&to=${d[6].date}`).subscribe((s) => this.services.set(s));
  }

  loadDevotees(): void {
    this.http.get<Devotee[]>(`/api/volunteer-services/devotees?filter=${this.filter()}&q=${encodeURIComponent(this.query)}`)
      .subscribe((d) => this.devotees.set(d));
  }

  setFilter(f: string): void {
    this.filter.set(f);
    this.loadDevotees();
  }

  moveWeek(days: number): void {
    const d = this.parse(this.weekStart());
    d.setDate(d.getDate() + days);
    this.weekStart.set(this.iso(d));
    this.load();
  }

  goToday(): void {
    this.weekStart.set(this.monday(new Date()));
    this.load();
  }

  jumpTo(date: string): void {
    if (!date) return;
    this.weekStart.set(this.monday(this.parse(date)));
    this.load();
  }

  // ---- drag and drop, or tap ----

  dragStart(e: DragEvent, d: Devotee): void {
    e.dataTransfer?.setData('text/plain', d.contactId);
    if (e.dataTransfer) e.dataTransfer.effectAllowed = 'copy';
    this.dragging.set(d);
  }

  dragOver(e: DragEvent, s: Service): void {
    const d = this.dragging();
    if (d && this.canDrop(s, d) && s.assigned.length < s.needed) e.preventDefault();
  }

  drop(e: DragEvent, s: Service): void {
    e.preventDefault();
    const d = this.dragging();
    this.dragging.set(null);
    if (d) this.assign(s, d);
  }

  pick(d: Devotee): void {
    this.picked.set(this.picked()?.contactId === d.contactId ? null : d);
  }

  canDrop(s: Service, d: Devotee): boolean {
    return allows(s.qualification, d.status, d.coreDevotee) && !s.assigned.some((a) => a.contactId === d.contactId);
  }

  async assign(s: Service, d: Devotee): Promise<void> {
    try {
      const updated = await firstValueFrom(this.http.post<Service>(`/api/volunteer-services/${s.id}/assignments`, { contactId: d.contactId }));
      this.replace(updated);
      this.toast.add({ severity: 'success', summary: `${d.name} assigned`, detail: `${s.name}, ${this.dayLabel(s.date)}${d.email ? ' · emailed' : ''}` });
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not assigned', detail: this.detail(e), life: 7000 });
    }
  }

  async unassign(s: Service, a: Assignee): Promise<void> {
    try {
      this.replace(await firstValueFrom(this.http.delete<Service>(`/api/volunteer-services/${s.id}/assignments/${a.contactId}`)));
      this.toast.add({ severity: 'info', summary: `${a.name} removed`, detail: s.name });
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not removed', detail: this.detail(e) });
    }
  }

  // ---- add / edit / delete ----

  openNew(): void {
    this.editing.set(null);
    this.f = this.blankForm();
    this.formError.set(null);
    this.formOpen.set(true);
  }

  openEdit(s: Service): void {
    this.editing.set(s);
    this.f = { name: s.name, qualification: s.qualification, date: s.date, startTime: s.startTime.slice(0, 5),
      endTime: s.endTime.slice(0, 5), needed: s.needed, notes: s.notes ?? '', repeat: 'NONE', until: '', days: [] };
    this.formError.set(null);
    this.formOpen.set(true);
  }

  toggleDay(d: string): void {
    this.f.days = this.f.days.includes(d) ? this.f.days.filter((x) => x !== d) : [...this.f.days, d];
  }

  async save(): Promise<void> {
    const f = this.f;
    if (!f.name.trim() || !f.date || !f.startTime || !f.endTime) return this.formError.set('Fill in the name, date and times.');
    if (f.endTime <= f.startTime) return this.formError.set('The end time must be after the start time.');
    if (f.repeat !== 'NONE' && !f.until) return this.formError.set('Choose the date it repeats until.');
    this.saving.set(true);
    this.formError.set(null);
    const body = { ...f, notes: f.notes || null, until: f.repeat === 'NONE' ? null : f.until, days: f.repeat === 'WEEKLY' ? f.days : [] };
    try {
      const s = this.editing();
      if (s) {
        await firstValueFrom(this.http.put(`/api/volunteer-services/${s.id}`, body));
        this.toast.add({ severity: 'success', summary: 'Service saved' });
      } else {
        const r = await firstValueFrom(this.http.post<{ created: number }>('/api/volunteer-services', body));
        this.toast.add({ severity: 'success', summary: r.created === 1 ? 'Service added' : `${r.created} services added` });
        this.jumpTo(f.date);
      }
      this.formOpen.set(false);
      this.load();
    } catch (e) {
      this.formError.set(this.detail(e));
    } finally {
      this.saving.set(false);
    }
  }

  async remove(following: boolean): Promise<void> {
    const s = this.deleting();
    if (!s) return;
    try {
      const r = await firstValueFrom(this.http.delete<{ deleted: number }>(`/api/volunteer-services/${s.id}?following=${following}`));
      this.toast.add({ severity: 'info', summary: r.deleted === 1 ? 'Service deleted' : `${r.deleted} services deleted` });
      this.deleting.set(null);
      this.load();
    } catch (e) {
      this.toast.add({ severity: 'error', summary: 'Not deleted', detail: this.detail(e) });
    }
  }

  // ---- helpers ----

  protected open(s: Service): number[] {
    return Array(Math.max(0, s.needed - s.assigned.length)).fill(0);
  }

  protected statusLabel(s: Status): string {
    return s === 'SECOND_INITIATED' ? 'Second initiated' : s === 'FIRST_INITIATED' ? 'First initiated'
      : s === 'SHELTER' ? 'Shelter' : s === 'PRACTICING' ? 'Practicing' : s === 'VISITOR' ? 'Visitor' : 'Status not set';
  }

  protected first(name: string): string {
    return name.split(' ')[0];
  }

  protected time(t: string): string {
    const [h, m] = t.split(':').map(Number);
    return `${((h + 11) % 12) + 1}:${String(m).padStart(2, '0')} ${h < 12 ? 'AM' : 'PM'}`;
  }

  protected dayLabel(iso: string, short = false): string {
    return this.parse(iso).toLocaleDateString('en-US', short ? { month: 'short', day: 'numeric' } : { weekday: 'long', month: 'short', day: 'numeric' });
  }

  private replace(s: Service): void {
    this.services.update((l) => l.map((x) => (x.id === s.id ? s : x)));
  }

  private blankForm() {
    return { name: '', qualification: 'FIRST_INITIATION' as Qualification, date: this.weekStartOr(), startTime: '', endTime: '', needed: 1,
      notes: '', repeat: 'NONE', until: '', days: [] as string[] };
  }

  private weekStartOr(): string {
    return this.iso(new Date());
  }

  private monday(d: Date): string {
    const x = new Date(d.getFullYear(), d.getMonth(), d.getDate());
    x.setDate(x.getDate() - ((x.getDay() + 6) % 7));
    return this.iso(x);
  }

  private parse(iso: string): Date {
    const [y, m, d] = iso.split('-').map(Number);
    return new Date(y, m - 1, d);
  }

  private iso(d: Date): string {
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  private detail(e: unknown): string {
    return (e as HttpErrorResponse).error?.detail ?? 'Something went wrong. Please try again.';
  }
}
