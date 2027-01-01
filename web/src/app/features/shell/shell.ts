import { Component, computed, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { SiteUrlPipe } from '../../core/site-url.pipe';
import { filter } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AuthService } from '../../core/auth.service';
import { BrandingService } from '../../core/branding.service';

interface NavItem {
  label: string;
  icon: string;
  link: string;
  /** Temple has this module switched on (tenant settings) */
  module?: string;
  /** This person's roles open this area (see Role.java) */
  access?: string;
}

/** For everyone who signs in. The first four are the phone's bottom tabs. */
const MINE: NavItem[] = [
  { label: 'nav.home', icon: 'pi pi-home', link: '/home' },
  { label: 'nav.myEvents', icon: 'pi pi-calendar', link: '/events' },
  { label: 'nav.donate', icon: 'pi pi-gift', link: '/donate' },
  { label: 'nav.ask', icon: 'pi pi-comments', link: '/ask' },
  { label: 'nav.services', icon: 'pi pi-sparkles', link: '/services', module: 'volunteers' },
  { label: 'nav.guesthouse', icon: 'pi pi-building', link: '/guesthouse', module: 'guesthouse' },
  { label: 'nav.orders', icon: 'pi pi-shopping-bag', link: '/orders', module: 'shop' },
  { label: 'nav.songs', icon: 'pi pi-book', link: '/songs' },
  { label: 'nav.profile', icon: 'pi pi-user', link: '/profile' },
];

/** Staff only, and only the areas their roles open. */
const ADMIN: NavItem[] = [
  { label: 'nav.dashboard', icon: 'pi pi-chart-bar', link: '/admin/dashboard', access: 'dashboard' },
  { label: 'nav.contacts', icon: 'pi pi-users', link: '/admin/contacts', module: 'contacts', access: 'contacts' },
  { label: 'nav.donations', icon: 'pi pi-heart-fill', link: '/admin/donations', module: 'donors', access: 'donations' },
  { label: 'nav.donors', icon: 'pi pi-star', link: '/admin/donors', module: 'donors', access: 'donors' },
  { label: 'nav.events', icon: 'pi pi-calendar-plus', link: '/admin/events', module: 'events', access: 'events' },
  { label: 'nav.registrations', icon: 'pi pi-ticket', link: '/admin/registrations', module: 'events', access: 'registrations' },
  { label: 'nav.seva', icon: 'pi pi-sun', link: '/admin/seva', module: 'seva', access: 'seva' },
  { label: 'nav.guesthouse', icon: 'pi pi-building', link: '/admin/guesthouse', module: 'guesthouse', access: 'guesthouse' },
  { label: 'nav.members', icon: 'pi pi-id-card', link: '/admin/members', module: 'members', access: 'members' },
  { label: 'nav.volunteers', icon: 'pi pi-sparkles', link: '/admin/volunteers', module: 'volunteers', access: 'volunteers' },
  { label: 'nav.sadhana', icon: 'pi pi-list-check', link: '/admin/sadhana', access: 'sadhana' },
  { label: 'nav.expenses', icon: 'pi pi-wallet', link: '/admin/expenses', module: 'finance', access: 'finance' },
  { label: 'nav.payees', icon: 'pi pi-briefcase', link: '/admin/payees', module: 'finance', access: 'finance' },
  { label: 'nav.shopOrders', icon: 'pi pi-shopping-bag', link: '/admin/shop-orders', module: 'shop', access: 'shop' },
  { label: 'nav.shopProducts', icon: 'pi pi-box', link: '/admin/shop-products', module: 'shop', access: 'shop' },
  { label: 'nav.shopCoupons', icon: 'pi pi-percentage', link: '/admin/shop-coupons', module: 'shop', access: 'shop' },
  { label: 'nav.website', icon: 'pi pi-globe', link: '/admin/website', access: 'website' },
  { label: 'nav.users', icon: 'pi pi-shield', link: '/admin/users', access: 'users' },
];

/**
 * The app's frame. Desktop: a sidebar with "My temple" for everyone and "Admin" for staff. Phone: a bottom tab bar
 * (Home, Events, Donate, Ask Prabhuji, More); "More" opens the rest, including the Admin areas for staff.
 */
@Component({
  selector: 'sd-shell',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, TranslatePipe, SiteUrlPipe],
  templateUrl: './shell.html',
  styleUrl: './shell.scss',
})
export class Shell {
  protected readonly branding = inject(BrandingService);
  protected readonly auth = inject(AuthService);

  /** "My orders" only where the temple has the gift shop turned on. */
  protected readonly mine = computed(() => MINE.filter((item) => !item.module || this.branding.isEnabled(item.module)));
  protected readonly tabs = computed(() => this.mine().slice(0, 4));
  protected readonly more = computed(() => this.mine().slice(4));
  protected readonly admin = computed(() =>
    this.auth.user()?.staff
      ? ADMIN.filter((item) => (!item.module || this.branding.isEnabled(item.module)) && this.auth.can(item.access!))
      : [],
  );

  /** The phone's "More" sheet */
  protected readonly moreOpen = signal(false);
  /** A "More" page is showing, so its tab is highlighted */
  protected readonly onMore = signal(false);

  constructor() {
    inject(Router).events.pipe(filter((e) => e instanceof NavigationEnd), takeUntilDestroyed()).subscribe((e) => {
      this.moreOpen.set(false);
      const url = (e as NavigationEnd).urlAfterRedirects;
      this.onMore.set(!this.tabs().some((t) => url.startsWith(t.link)));
    });
  }

  /** Vocabulary for "{{priestPair}} service": "Priest / Pujari service" (just "Priest service" with no local term). */
  protected readonly terms = computed(() => {
    const t = this.branding.branding()?.terms ?? {};
    const priest = t['term.priest'] ?? 'Priest';
    const priestPair = priest.toLowerCase() === 'priest' ? 'Priest' : `Priest / ${priest}`;
    return { seva: t['term.seva'] ?? 'Seva', priest, priestPair };
  });

  protected readonly today = new Intl.DateTimeFormat(undefined, {
    weekday: 'long',
    day: 'numeric',
    month: 'long',
    year: 'numeric',
  }).format(new Date());
}
