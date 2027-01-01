import { Routes } from '@angular/router';
import { authGuard, homeRedirect, moduleGuard, staffGuard } from './core/auth.guard';

/**
 * The SevaDesk app, served at /app on the temple's address (and inside the Android and iOS apps).
 * Everyone who signs in gets the devotee screens (home, events, donate, profile, Ask Prabhuji, songs).
 * Staff also get the Admin section, /admin/..., showing only the areas their roles open (see Role.java).
 */
export const routes: Routes = [
  { path: 'login', loadComponent: () => import('./features/login/login').then((m) => m.Login) },
  { path: 'signup', loadComponent: () => import('./features/signup/signup').then((m) => m.SignUp) },
  { path: 'verify-email', loadComponent: () => import('./features/signup/verify-email').then((m) => m.VerifyEmail) },
  {
    path: 'forgot-password',
    loadComponent: () => import('./features/password/forgot-password').then((m) => m.ForgotPassword),
  },
  {
    path: 'reset-password',
    loadComponent: () => import('./features/password/reset-password').then((m) => m.ResetPassword),
  },
  {
    path: '',
    canActivate: [authGuard],
    loadComponent: () => import('./features/shell/shell').then((m) => m.Shell),
    children: [
      { path: '', pathMatch: 'full', canActivate: [homeRedirect], children: [] },

      // ---- for everyone who signs in ----
      { path: 'home', loadComponent: () => import('./features/me/home').then((m) => m.Home) },
      { path: 'events', loadComponent: () => import('./features/me/my-events').then((m) => m.MyEvents) },
      { path: 'orders', loadComponent: () => import('./features/me/orders').then((m) => m.Orders) },
      { path: 'donate', loadComponent: () => import('./features/me/donate').then((m) => m.Donate) },
      { path: 'profile', loadComponent: () => import('./features/me/profile').then((m) => m.Profile) },
      { path: 'ask', loadComponent: () => import('./features/me/ask').then((m) => m.Ask) },
      { path: 'songs', loadComponent: () => import('./features/me/songs').then((m) => m.Songs) },
      { path: 'services', loadComponent: () => import('./features/me/services').then((m) => m.MyServices) },
      { path: 'guesthouse', loadComponent: () => import('./features/me/guesthouse').then((m) => m.GuestHouse) },
      {
        path: 'account/password',
        loadComponent: () => import('./features/password/change-password').then((m) => m.ChangePassword),
      },

      // ---- staff: each area only for roles that include it; others land on their own home page ----
      {
        path: 'admin',
        canActivate: [staffGuard],
        canActivateChild: [moduleGuard],
        children: [
          { path: '', pathMatch: 'full', canActivate: [homeRedirect], children: [] },
          {
            path: 'dashboard',
            data: { module: 'dashboard' },
            loadComponent: () => import('./features/dashboard/dashboard').then((m) => m.Dashboard),
          },
          {
            path: 'contacts',
            data: { module: 'contacts' },
            loadComponent: () => import('./features/contacts/contacts').then((m) => m.Contacts),
          },
          {
            path: 'events',
            data: { module: 'events' },
            loadComponent: () => import('./features/events/events').then((m) => m.Events),
          },
          {
            path: 'registrations',
            data: { module: 'registrations' },
            loadComponent: () => import('./features/registrations/registrations').then((m) => m.Registrations),
          },
          {
            path: 'donors',
            data: { module: 'donors' },
            loadComponent: () => import('./features/donors/donors').then((m) => m.Donors),
          },
          {
            path: 'donations',
            data: { module: 'donations' },
            loadComponent: () => import('./features/donations/donations').then((m) => m.Donations),
          },
          {
            path: 'expenses',
            data: { module: 'finance' },
            loadComponent: () => import('./features/expenses/expenses').then((m) => m.Expenses),
          },
          {
            path: 'volunteers',
            data: { module: 'volunteers' },
            loadComponent: () => import('./features/volunteers/volunteers').then((m) => m.Volunteers),
          },
          {
            path: 'sadhana',
            data: { module: 'sadhana' },
            loadComponent: () => import('./features/sadhana/sadhana').then((m) => m.SadhanaReports),
          },
          {
            path: 'members',
            data: { module: 'members' },
            loadComponent: () => import('./features/members/life-members').then((m) => m.LifeMembers),
          },
          {
            path: 'seva',
            data: { module: 'seva' },
            loadComponent: () => import('./features/seva/seva-admin').then((m) => m.SevaAdmin),
          },
          {
            path: 'guesthouse',
            data: { module: 'guesthouse' },
            loadComponent: () => import('./features/guesthouse/guesthouse-admin').then((m) => m.GuestHouseAdmin),
          },
          {
            path: 'payees',
            data: { module: 'finance' },
            loadComponent: () => import('./features/payees/payees').then((m) => m.Payees),
          },
          {
            path: 'shop-orders',
            data: { module: 'shop' },
            loadComponent: () => import('./features/shop/shop-orders').then((m) => m.ShopOrders),
          },
          {
            path: 'shop-products',
            data: { module: 'shop' },
            loadComponent: () => import('./features/shop/shop-products').then((m) => m.ShopProducts),
          },
          {
            path: 'shop-coupons',
            data: { module: 'shop' },
            loadComponent: () => import('./features/shop/shop-coupons').then((m) => m.ShopCoupons),
          },
          {
            path: 'website',
            data: { module: 'website' },
            loadComponent: () => import('./features/website/website-settings').then((m) => m.WebsiteSettings),
          },
          {
            path: 'users',
            data: { module: 'users' },
            loadComponent: () => import('./features/users/users').then((m) => m.Users),
          },
          {
            path: 'soon/:module',
            loadComponent: () => import('./features/coming-soon/coming-soon').then((m) => m.ComingSoon),
          },
        ],
      },
      // addresses from before the app had an Admin section (bookmarks, emails)
      ...['dashboard', 'contacts', 'registrations', 'donors', 'donations', 'expenses', 'payees', 'shop-orders',
        'shop-products', 'shop-coupons', 'users'].map((p) => ({ path: p, redirectTo: 'admin/' + p })),
    ],
  },
  { path: '**', redirectTo: '' },
];
