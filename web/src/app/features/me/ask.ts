import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, ElementRef, OnInit, inject, signal, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { Button } from 'primeng/button';
import { AuthService } from '../../core/auth.service';

interface Source { title: string; url: string }
interface Turn { role: 'user' | 'assistant'; text: string; sources?: Source[] }

/**
 * Ask Prabhuji in the app: the website's question box, already knowing who you are (your app name and email), so
 * there's no "before we begin" form.
 */
@Component({
  selector: 'sd-ask',
  imports: [FormsModule, Button],
  template: `
    <div class="sd-page-head"><div><h1>Ask Prabhuji</h1>
      <p>Questions about Krishna consciousness, the Bhagavad-gita and the temple, answered from Srila Prabhupada's books.</p></div></div>

    <section class="sd-card chat">
      @if (unavailable()) {
        <p class="sd-muted">{{ unavailable() }}</p>
      } @else {
        <div class="log" #log aria-live="polite">
          @if (!turns().length) {
            <p class="sd-muted hello">Hare Krishna! What would you like to ask?</p>
          }
          @for (t of turns(); track $index) {
            <div class="msg" [class.me]="t.role === 'user'">
              <p>{{ t.text }}</p>
              @if (t.sources?.length) {
                <ul class="sources">
                  @for (s of t.sources; track s.url) { <li><a [href]="s.url" target="_blank" rel="noopener">{{ s.title }}</a></li> }
                </ul>
              }
            </div>
          }
          @if (busy()) { <div class="msg"><p class="sd-muted">Prabhuji is thinking…</p></div> }
        </div>
        @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
        <form class="ask" (ngSubmit)="send()">
          <textarea [(ngModel)]="question" name="q" rows="2" maxlength="600" placeholder="Type your question…"
                    aria-label="Your question" (keydown.enter)="onEnter($event)"></textarea>
          <p-button type="submit" icon="pi pi-send" ariaLabel="Ask" [loading]="busy()" [disabled]="!question.trim()" />
        </form>
        @if (left() !== null) { <p class="sd-muted small">{{ left() }} questions left today</p> }
      }
    </section>
  `,
  styles: `
    .chat { max-width: 760px; display: flex; flex-direction: column; gap: 10px; }
    .log { display: flex; flex-direction: column; gap: 10px; max-height: 60vh; overflow-y: auto; padding: 4px; }
    .msg { align-self: flex-start; max-width: 88%; padding: 10px 14px; border-radius: 14px 14px 14px 4px; background: var(--sd-soft);
      p { margin: 0; white-space: pre-line; line-height: 1.5; }
      &.me { align-self: flex-end; background: var(--sd-primary); color: #fff; border-radius: 14px 14px 4px 14px; } }
    .sources { margin: 8px 0 0; padding-left: 1.1em; font-size: 0.85rem; a { color: var(--sd-primary); } }
    .ask { display: flex; gap: 8px; align-items: flex-end;
      textarea { flex: 1; font: inherit; padding: 10px 12px; border: 1px solid var(--sd-line); border-radius: 10px; resize: vertical; } }
    .small { font-size: 0.8rem; margin: 0; text-align: right; }
    .hello { margin: 6px 0; }
  `,
})
export class Ask implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly log = viewChild<ElementRef<HTMLElement>>('log');

  protected readonly turns = signal<Turn[]>([]);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly unavailable = signal<string | null>(null);
  protected readonly left = signal<number | null>(null);
  protected question = '';
  private visitor: string | null = null;

  async ngOnInit(): Promise<void> {
    const me = this.auth.user();
    try {
      const w = await firstValueFrom(this.http.post<{ visitor: string; questionsLeft: number }>('/api/public/chat/visitor', {
        fullName: me?.displayName, email: me?.email, updates: false,
      }));
      this.visitor = w.visitor;
      this.left.set(w.questionsLeft);
    } catch (e) {
      this.unavailable.set((e as HttpErrorResponse).error?.message ?? "Ask Prabhuji isn't available right now.");
    }
  }

  async send(): Promise<void> {
    const q = this.question.trim();
    if (!q || this.busy() || !this.visitor) return;
    this.question = '';
    this.turns.update((t) => [...t, { role: 'user', text: q }]);
    this.busy.set(true);
    this.error.set(null);
    this.scroll();
    try {
      const a = await firstValueFrom(this.http.post<{ answer: string; sources: Source[]; questionsLeft: number | null }>(
        '/api/public/chat', { visitor: this.visitor, messages: this.turns().map(({ role, text }) => ({ role, text })) }));
      this.turns.update((t) => [...t, { role: 'assistant', text: a.answer, sources: a.sources }]);
      if (a.questionsLeft !== null) this.left.set(a.questionsLeft);
    } catch (e) {
      // don't keep a question that got no answer, so the conversation stays visitor / Prabhuji / visitor …
      this.turns.update((t) => t.slice(0, -1));
      this.question = q;
      this.error.set((e as HttpErrorResponse).error?.answer ?? "Forgive me, I can't answer right now. Please try again.");
    } finally {
      this.busy.set(false);
      this.scroll();
    }
  }

  /** Enter sends; Shift+Enter starts a new line. */
  onEnter(e: Event): void {
    if ((e as KeyboardEvent).shiftKey) return;
    e.preventDefault();
    this.send();
  }

  private scroll(): void {
    setTimeout(() => this.log()?.nativeElement.scrollTo({ top: 1e6, behavior: 'smooth' }));
  }
}
