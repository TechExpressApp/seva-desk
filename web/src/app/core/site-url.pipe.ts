import { Pipe, PipeTransform } from '@angular/core';
import { siteUrl } from './native';

/** {{ logoUrl | siteUrl }}: a temple-site image address that also works inside the phone apps. */
@Pipe({ name: 'siteUrl' })
export class SiteUrlPipe implements PipeTransform {
  transform(url: string | null | undefined): string | null {
    return siteUrl(url);
  }
}
