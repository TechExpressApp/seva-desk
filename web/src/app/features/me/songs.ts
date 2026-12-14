import { HttpClient } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { Song } from './me.models';

/** The temple's Vaishnava songs (from the website), to read along during arati and kirtan. */
@Component({
  selector: 'sd-songs',
  template: `
    @if (open(); as s) {
      <button type="button" class="back" (click)="open.set(null)"><i class="pi pi-arrow-left" aria-hidden="true"></i> All songs</button>
      <article class="sd-card song">
        <h1>{{ s.title }}</h1>
        <!-- song text from the temple's own website settings -->
        <div class="words" [innerHTML]="s.body"></div>
      </article>
    } @else {
      <div class="sd-page-head"><div><h1>Songs</h1><p>Read along during arati and kirtan.</p></div></div>
      @if (songs() === null) {
        <p class="sd-muted">Loading…</p>
      } @else if (!songs()!.length) {
        <div class="sd-card sd-muted">No songs yet.</div>
      } @else {
        <ul class="list">
          @for (s of songs(); track s.key) {
            <li><button type="button" class="sd-card" (click)="open.set(s)">
              <i class="pi pi-book" aria-hidden="true"></i><span>{{ s.title }}</span><i class="pi pi-angle-right" aria-hidden="true"></i>
            </button></li>
          }
        </ul>
      }
    }
  `,
  styles: `
    .list { list-style: none; padding: 0; margin: 0; display: flex; flex-direction: column; gap: 8px; max-width: 640px;
      button { width: 100%; display: flex; align-items: center; gap: 12px; text-align: left; font: inherit; cursor: pointer;
        span { flex: 1; font-weight: 500; } i:first-child { color: var(--sd-primary); } &:hover { border-color: var(--sd-primary); } } }
    .back { background: none; border: 0; padding: 6px 0; margin-bottom: 8px; font: inherit; color: var(--sd-primary); cursor: pointer; }
    .song { max-width: 760px; h1 { margin-top: 0; } }
    .words { line-height: 1.7; font-size: 1.05rem; }
  `,
})
export class Songs implements OnInit {
  private readonly http = inject(HttpClient);
  protected readonly songs = signal<Song[] | null>(null);
  protected readonly open = signal<Song | null>(null);

  ngOnInit(): void {
    this.http.get<Song[]>('/api/me/songs').subscribe({ next: (s) => this.songs.set(s), error: () => this.songs.set([]) });
  }
}
