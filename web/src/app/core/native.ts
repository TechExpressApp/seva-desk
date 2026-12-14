import { HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { from, switchMap, tap } from 'rxjs';

/**
 * Small differences between the app in a browser and inside the Android / iOS apps (Capacitor).
 *
 * In a browser the app is served by the temple's own address, so "/api/..." and "/site/..." just work and the sign-in
 * is an httpOnly cookie. Inside the phone apps the screens are bundled in the app, so API calls go to the temple's
 * address, and the sign-in is a token the app keeps on the phone and sends as "Authorization: Bearer …".
 */

/** The temple whose app this is (the phone apps are built for one temple). */
export const APP_SITE = 'https://live.iskconsomerset.org';

/** Running inside the Android or iOS app? */
export function isNativeApp(): boolean {
  const cap = (window as unknown as { Capacitor?: { isNativePlatform?: () => boolean } }).Capacitor;
  return !!cap?.isNativePlatform?.();
}

/** A site address such as "/site/logo.png" or "/events/flyer/…": made absolute inside the phone apps. */
export function siteUrl(url: string | null | undefined): string | null {
  if (!url) return null;
  return isNativeApp() && url.startsWith('/') ? APP_SITE + url : url;
}

/**
 * Opens a page outside the app, e.g. Stripe's payment page. In a browser: this tab. In the phone apps: the phone's own
 * browser app (Safari / Chrome), because Apple only lets apps that aren't approved nonprofits collect donations
 * outside the app (App Store guideline 3.2.2).
 */
export async function openExternal(url: string): Promise<void> {
  if (isNativeApp()) {
    const { AppLauncher } = await import('@capacitor/app-launcher');
    await AppLauncher.openUrl({ url });
    return;
  }
  window.location.href = url;
}

// ---- the phone apps' sign-in token ---------------------------------------------------------------------------------

const TOKEN_KEY = 'sevadesk.token';
let cachedToken: string | null | undefined;

async function token(): Promise<string | null> {
  if (cachedToken !== undefined) return cachedToken;
  const { Preferences } = await import('@capacitor/preferences');
  cachedToken = (await Preferences.get({ key: TOKEN_KEY })).value;
  return cachedToken;
}

async function saveToken(value: string | null): Promise<void> {
  cachedToken = value;
  const { Preferences } = await import('@capacitor/preferences');
  if (value) await Preferences.set({ key: TOKEN_KEY, value });
  else await Preferences.remove({ key: TOKEN_KEY });
}

/** Sign-out (or a deleted account) in the phone apps: forget the token. */
export async function forgetSignIn(): Promise<void> {
  if (isNativeApp()) await saveToken(null);
}

/**
 * Inside the phone apps: sends "/api/..." calls to the temple's address with the saved token, asks sign-in calls for
 * a token (X-SevaDesk-App) and keeps the one that comes back (X-Auth-Token). In a browser it changes nothing.
 */
export const nativeApiInterceptor: HttpInterceptorFn = (req, next) => {
  if (!isNativeApp() || !req.url.startsWith('/api/')) return next(req);
  return from(token()).pipe(
    switchMap((t) => {
      let headers = req.headers.set('X-SevaDesk-App', '1');
      if (t && !req.url.startsWith('/api/auth/login')) headers = headers.set('Authorization', `Bearer ${t}`);
      return next(req.clone({ url: APP_SITE + req.url, headers }));
    }),
    tap((event) => {
      if (event instanceof HttpResponse) {
        const issued = event.headers.get('X-Auth-Token');
        if (issued) void saveToken(issued);
        if (req.url === '/api/auth/logout' || req.url === '/api/auth/delete-account') void saveToken(null);
      }
    }),
  );
};

/** Phone-app setup at start: Android's back button goes back a screen (or leaves the app), dark status-bar text. */
export async function initNativeApp(): Promise<void> {
  if (!isNativeApp()) return;
  const [{ App }, { StatusBar, Style }, { SplashScreen }] = await Promise.all([
    import('@capacitor/app'),
    import('@capacitor/status-bar'),
    import('@capacitor/splash-screen'),
  ]);
  await App.addListener('backButton', ({ canGoBack }) => {
    if (canGoBack && !location.pathname.endsWith('/home')) history.back();
    else void App.minimizeApp();
  });
  try {
    await StatusBar.setStyle({ style: Style.Light });
  } catch {
    // not available on every platform
  }
  await SplashScreen.hide();
}
