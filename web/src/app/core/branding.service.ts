import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { PrimeNG } from 'primeng/config';
import { firstValueFrom } from 'rxjs';
import { Branding } from './models';
import { sevaTheme } from './theme';

/**
 * Loads the temple's branding for this address before the first screen paints, then applies it:
 * CSS colour tokens, PrimeNG's primary palette, page title, and vocabulary overrides (Priest → Archaka…).
 */
@Injectable({ providedIn: 'root' })
export class BrandingService {
  private readonly http = inject(HttpClient);
  private readonly translate = inject(TranslateService);
  private readonly primeng = inject(PrimeNG);

  readonly branding = signal<Branding | null>(null);
  readonly error = signal<string | null>(null);

  readonly monogram = computed(() => this.branding()?.shortName ?? '');

  /** Whole amounts without decimals ($4,200); amounts with cents show them ($85.40). */
  private readonly moneyFormats = computed(() => {
    const b = this.branding();
    const locale = b?.currency === 'INR' ? 'en-IN' : undefined;
    const currency = b?.currency ?? 'INR';
    return {
      whole: new Intl.NumberFormat(locale, { style: 'currency', currency, maximumFractionDigits: 0 }),
      cents: new Intl.NumberFormat(locale, { style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 2 }),
    };
  });

  async load(): Promise<void> {
    try {
      const b = await firstValueFrom(this.http.get<Branding>('/api/public/branding'));
      this.branding.set(b);
      this.applyTheme(b);
      await this.applyVocabulary(b);
    } catch {
      this.error.set('This address is not linked to a temple yet.');
      await firstValueFrom(this.translate.use('en'));
    }
  }

  /** After an administrator changed the look: show it at once. */
  async refresh(): Promise<void> {
    const b = await firstValueFrom(this.http.get<Branding>('/api/public/branding'));
    this.branding.set(b);
    this.applyTheme(b);
  }

  money(amount: number | null | undefined): string {
    const value = Number(amount ?? 0);
    const f = this.moneyFormats();
    return Math.round(value * 100) % 100 === 0 ? f.whole.format(value) : f.cents.format(value);
  }

  isEnabled(module: string): boolean {
    return this.branding()?.enabledModules.includes(module) ?? false;
  }

  private applyTheme(b: Branding): void {
    const root = document.documentElement.style;
    root.setProperty('--sd-primary', b.primaryColor);
    root.setProperty('--sd-accent', b.accentColor);
    root.setProperty('--sd-soft', b.softColor);
    const look = b.look;
    setOrClear('--sd-font-display', look?.headingFont && `'${look.headingFont}', Georgia, serif`);
    setOrClear('--sd-font-body', look?.bodyFont && `'${look.bodyFont}', 'Segoe UI', system-ui, sans-serif`);
    setOrClear('--sd-radius', look && look.roundness !== 1 && `${12 * look.roundness}px`);
    setOrClear('font-size', look && look.textPercent !== 100 && `${look.textPercent}%`);
    if (look?.fontsUrl) loadFonts(look.fontsUrl);
    this.primeng.theme.set(sevaTheme(b.primaryColor, look?.roundness));
    document.title = b.name;
    // the name under the icon when the app is added to an iPhone's home screen
    document.querySelector('meta[name="apple-mobile-web-app-title"]')
      ?.setAttribute('content', b.name.length <= 15 || !b.shortName ? b.name : b.shortName);
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', b.primaryColor);
    if (b.logoUrl) {
      document.querySelector<HTMLLinkElement>('link[rel="icon"]')?.setAttribute('href', b.logoUrl);
    }
  }

  /** Terms arrive flat ({"term.priest": "Archaka"}); ngx-translate wants them nested. */
  private async applyVocabulary(b: Branding): Promise<void> {
    const lang = b.locale || 'en';
    await firstValueFrom(this.translate.use(lang));
    type Tree = { [key: string]: string | Tree };
    const nested: Tree = { tenant: { greeting: b.greeting, name: b.name } };
    for (const [key, value] of Object.entries(b.terms ?? {})) {
      const parts = key.split('.');
      let node = nested;
      parts.slice(0, -1).forEach((p) => (node = (node[p] ??= {}) as Tree));
      node[parts[parts.length - 1]] = value;
    }
    this.translate.setTranslation(lang, nested, true);
  }
}

/** A style on the page itself, or back to the stylesheet's own value. */
function setOrClear(name: string, value: string | false | null | undefined): void {
  const root = document.documentElement.style;
  if (value) root.setProperty(name, value);
  else root.removeProperty(name);
}

/** Adds a Google Fonts stylesheet once. */
export function loadFonts(url: string): void {
  if ([...document.querySelectorAll<HTMLLinkElement>('link[rel="stylesheet"]')].some((l) => l.getAttribute('href') === url)) return;
  const link = document.createElement('link');
  link.rel = 'stylesheet';
  link.href = url;
  document.head.append(link);
}
