import { Component, inject } from '@angular/core';
import { BrandingService } from '../core/branding.service';
import { SiteUrlPipe } from '../core/site-url.pipe';

/**
 * "Privacy policy": the page on the temple's website, when it has one. Opens in a new tab, or in the phone's browser
 * from the Android / iOS apps (the app stores require the link inside the app).
 */
@Component({
  selector: 'sd-privacy-link',
  imports: [SiteUrlPipe],
  template: `
    @if (branding.branding()?.privacyUrl; as url) {
      <a [href]="url | siteUrl" target="_blank" rel="noopener">Privacy policy</a>
    }
  `,
  styles: `a { font-size: 0.9rem; color: var(--sd-primary); }`,
})
export class PrivacyLink {
  protected readonly branding = inject(BrandingService);
}
