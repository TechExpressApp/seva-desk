import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';
import { MessageService } from 'primeng/api';
import { Button } from 'primeng/button';
import { Select } from 'primeng/select';
import { BrandingService, loadFonts } from '../../core/branding.service';

interface Look {
  primaryColor: string;
  accentColor: string;
  softColor: string;
  headingFont: string | null;
  bodyFont: string | null;
  corners: 'SQUARE' | 'STANDARD' | 'ROUND';
  textSize: 'STANDARD' | 'LARGE' | 'LARGEST';
}

interface Theme {
  name: string;
  primaryColor: string;
  accentColor: string;
  softColor: string;
}

interface Settings {
  look: Look;
  changed: boolean;
  themes: Theme[];
  headingFonts: string[];
  bodyFonts: string[];
  fontsUrl: string;
}

const ROUNDNESS = { SQUARE: 0, STANDARD: 1, ROUND: 1.6 };
const TEXT = { STANDARD: 1, LARGE: 1.08, LARGEST: 1.16 };

/** Colours, fonts, corners and text size of the website and the app, with a preview. Nothing changes until Save. */
@Component({
  selector: 'sd-look-settings',
  imports: [FormsModule, Button, Select],
  template: `
    <form class="sd-card" (ngSubmit)="save()">
      <h2>Look and feel</h2>
      <p class="sd-muted">For the website and this app. Emails from the temple use the colors too. Nothing changes until you save.</p>

      @if (look(); as l) {
        <h3>Color theme</h3>
        <div class="themes" role="group" aria-label="Color theme">
          @for (t of settings()!.themes; track t.name) {
            <button type="button" class="theme" [class.on]="isTheme(t)" [attr.aria-pressed]="isTheme(t)" (click)="useTheme(t)">
              <span class="dots" aria-hidden="true">
                <i [style.background]="t.primaryColor"></i><i [style.background]="t.accentColor"></i><i [style.background]="t.softColor"></i>
              </span>
              {{ t.name }}
            </button>
          }
        </div>

        <h3>Or choose your own colors</h3>
        <div class="colors">
          @for (c of colors; track c.key) {
            <label>
              <input type="color" [name]="c.key" [ngModel]="l[c.key]" (ngModelChange)="set(c.key, $event)" />
              <span><b>{{ c.label }}</b><small class="sd-muted">{{ c.hint }}</small></span>
            </label>
          }
        </div>

        <h3>Fonts and shape</h3>
        <div class="sd-form">
          <label>Headings
            <p-select name="headingFont" [options]="headingFonts()" optionLabel="label" optionValue="value" [ngModel]="l.headingFont"
                      (ngModelChange)="set('headingFont', $event)" ariaLabel="Heading font" appendTo="body" fluid>
              <ng-template #item let-f><span [style.font-family]="css(f.value)">{{ f.label }}</span></ng-template>
            </p-select>
          </label>
          <label>Text
            <p-select name="bodyFont" [options]="bodyFonts()" optionLabel="label" optionValue="value" [ngModel]="l.bodyFont"
                      (ngModelChange)="set('bodyFont', $event)" ariaLabel="Text font" appendTo="body" fluid>
              <ng-template #item let-f><span [style.font-family]="css(f.value)">{{ f.label }}</span></ng-template>
            </p-select>
          </label>
          <label>Corners
            <p-select name="corners" [options]="corners" optionLabel="label" optionValue="value" [ngModel]="l.corners"
                      (ngModelChange)="set('corners', $event)" ariaLabel="Corners" appendTo="body" fluid />
          </label>
          <label>Text size
            <p-select name="textSize" [options]="textSizes" optionLabel="label" optionValue="value" [ngModel]="l.textSize"
                      (ngModelChange)="set('textSize', $event)" ariaLabel="Text size" appendTo="body" fluid />
          </label>
        </div>

        <h3>Preview</h3>
        <div class="preview" aria-hidden="true" [style.--p]="l.primaryColor" [style.--a]="l.accentColor" [style.--s]="l.softColor"
             [style.--r]="roundness(l)" [style.--b]="l.corners === 'SQUARE' ? '4px' : '999px'"
             [style.font-family]="css(l.bodyFont ?? 'Montserrat')" [style.font-size.px]="15 * textScale(l)">
          <div class="banner">
            <small>Welcome</small>
            <strong [style.font-family]="css(l.headingFont ?? 'Marcellus')">{{ branding.branding()?.name }}</strong>
            <span class="btn gold">Donate</span>
          </div>
          <div class="strip">Hare Krishna Hare Krishna</div>
          <div class="body">
            <div class="box">
              <strong [style.font-family]="css(l.headingFont ?? 'Marcellus')">Sunday Love Feast</strong>
              <p>Join us for kirtan, class and prasadam with the whole family.</p>
              <span class="btn">Register</span>
            </div>
          </div>
        </div>

        @if (error()) { <p class="sd-error" role="alert">{{ error() }}</p> }
        <div class="actions">
          <p-button type="submit" label="Save" icon="pi pi-check" [loading]="saving()" [disabled]="!dirty()" />
          @if (dirty()) { <p-button label="Undo changes" [text]="true" severity="secondary" (onClick)="look.set(settings()!.look)" /> }
          @if (settings()!.changed) {
            <p-button label="Back to the original look" [text]="true" severity="secondary" [disabled]="saving()" (onClick)="reset()" />
          }
          <a href="/" target="_blank" rel="noopener">Open the website</a>
        </div>
      } @else if (error()) {
        <p class="sd-error" role="alert">{{ error() }}</p>
      }
    </form>
  `,
  styles: `
    form { max-width: 720px; margin-top: 16px; }
    form > p { margin: 0 0 4px; }
    h3 { font-family: var(--sd-font-body); font-size: 0.95rem; font-weight: 600; margin: 18px 0 8px; }
    .themes { display: flex; flex-wrap: wrap; gap: 8px; }
    .theme { display: flex; align-items: center; gap: 8px; font: inherit; font-size: 0.9rem; padding: 7px 12px; cursor: pointer;
      color: var(--sd-ink); background: var(--sd-surface); border: 1px solid var(--sd-line); border-radius: var(--sd-radius); }
    .theme.on { border-color: var(--sd-primary); box-shadow: 0 0 0 1px var(--sd-primary); }
    .dots { display: flex; }
    .dots i { width: 18px; height: 18px; border-radius: 50%; border: 1px solid rgb(0 0 0 / 0.15); margin-left: -5px; }
    .dots i:first-child { margin-left: 0; }
    .colors { display: grid; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); gap: 12px; }
    .colors label { display: flex; align-items: center; gap: 10px; cursor: pointer; font-size: 0.9rem; }
    .colors small { display: block; }
    .colors input { width: 44px; height: 44px; flex: none; padding: 2px; border: 1px solid var(--sd-line); border-radius: 8px; background: none; cursor: pointer; }
    .preview { border: 1px solid var(--sd-line); overflow: hidden; border-radius: calc(12px * var(--r)); background: #fff; color: #22222c; }
    .preview strong { font-weight: 400; }
    .banner { background: linear-gradient(160deg, var(--p), color-mix(in srgb, var(--p) 65%, black)); color: #fff; padding: 1.4em; display: flex;
      flex-direction: column; align-items: flex-start; gap: 0.5em; }
    .banner small { color: var(--a); text-transform: uppercase; letter-spacing: 0.14em; font-weight: 600; }
    .banner strong { font-size: 1.9em; line-height: 1.2; }
    .strip { background: var(--s); color: var(--p); font-weight: 700; padding: 0.6em 1.4em; }
    .preview .body { padding: 1.4em; }
    .box { border: 1px solid color-mix(in srgb, var(--p) 14%, #ececf0); border-radius: calc(14px * var(--r)); padding: 1em 1.2em; }
    .box strong { font-size: 1.3em; color: var(--p); }
    .box p { margin: 0.3em 0 0.8em; }
    .btn { display: inline-block; background: var(--p); color: #fff; font-weight: 600; font-size: 0.9em; padding: 0.5em 1.2em; border-radius: var(--b); }
    .btn.gold { background: var(--a); color: #1a1a22; }
    .sd-error { margin: 12px 0 0; }
    .actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; margin-top: 16px; }
  `,
})
export class LookSettings {
  private readonly http = inject(HttpClient);
  private readonly toast = inject(MessageService);
  protected readonly branding = inject(BrandingService);

  protected readonly settings = signal<Settings | null>(null);
  /** What the form shows, saved or not */
  protected readonly look = signal<Look | null>(null);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly dirty = computed(() => JSON.stringify(this.look()) !== JSON.stringify(this.settings()?.look));

  protected readonly headingFonts = computed(() => fontOptions(this.settings()?.headingFonts));
  protected readonly bodyFonts = computed(() => fontOptions(this.settings()?.bodyFonts));

  protected readonly colors = [
    { key: 'primaryColor', label: 'Main color', hint: 'Headings, buttons, banner' },
    { key: 'accentColor', label: 'Accent', hint: 'Donate button, highlights' },
    { key: 'softColor', label: 'Background tint', hint: 'Bands and badges' },
  ] as const;
  protected readonly corners = [
    { label: 'Square', value: 'SQUARE' },
    { label: 'Standard', value: 'STANDARD' },
    { label: 'Extra round', value: 'ROUND' },
  ];
  protected readonly textSizes = [
    { label: 'Standard', value: 'STANDARD' },
    { label: 'Large', value: 'LARGE' },
    { label: 'Largest', value: 'LARGEST' },
  ];

  constructor() {
    this.load().catch(() => this.error.set('Could not load the look and feel. Please try again.'));
  }

  set<K extends keyof Look>(key: K, value: Look[K]): void {
    this.error.set(null);
    this.look.update((l) => ({ ...l!, [key]: value }));
  }

  useTheme(t: Theme): void {
    this.error.set(null);
    this.look.update((l) => ({ ...l!, primaryColor: t.primaryColor, accentColor: t.accentColor, softColor: t.softColor }));
  }

  isTheme(t: Theme): boolean {
    const l = this.look()!;
    return (['primaryColor', 'accentColor', 'softColor'] as const).every((k) => l[k].toLowerCase() === t[k].toLowerCase());
  }

  save(): Promise<void> {
    return this.change(() => firstValueFrom(this.http.put('/api/website-settings/look', this.look())), 'Look and feel saved');
  }

  reset(): Promise<void> {
    return this.change(() => firstValueFrom(this.http.delete('/api/website-settings/look')), 'Original look restored');
  }

  protected css(font: string | null): string | null {
    return font && `'${font}', sans-serif`;
  }
  protected roundness(l: Look): number {
    return ROUNDNESS[l.corners];
  }
  protected textScale(l: Look): number {
    return TEXT[l.textSize];
  }

  private async load(): Promise<void> {
    const s = await firstValueFrom(this.http.get<Settings>('/api/website-settings/look'));
    loadFonts(s.fontsUrl);
    this.settings.set(s);
    this.look.set(s.look);
  }

  private async change(call: () => Promise<unknown>, done: string): Promise<void> {
    this.saving.set(true);
    this.error.set(null);
    try {
      await call();
      await Promise.all([this.load(), this.branding.refresh()]);
      this.toast.add({ severity: 'success', summary: done, detail: 'The website and app now use it.' });
    } catch (e) {
      this.error.set((e as HttpErrorResponse).error?.detail ?? 'Could not save. Please try again.');
    } finally {
      this.saving.set(false);
    }
  }
}

function fontOptions(fonts: string[] | undefined): { label: string; value: string | null }[] {
  return [{ label: 'Standard', value: null }, ...(fonts ?? []).map((f) => ({ label: f, value: f }))];
}
