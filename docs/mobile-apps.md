# SevaDesk app: web, Android and iOS

One app for everyone who signs in, built from `web/` (Angular):

- **On the web:** `https://<temple address>/app` (the old `/admin` addresses redirect there).
- **On Android and iOS:** the same screens packaged with [Capacitor](https://capacitorjs.com) in `web/android` and
  `web/ios`, talking to the temple's address (`APP_SITE` in `web/src/app/core/native.ts`).

## Who sees what

| Signed in as | Sees |
|---|---|
| Anyone (devotee) | Home, Events (register), My giving (receipts, yearly statement), Donate, Ask Prabhuji, Songs, Profile |
| Staff (any role on Admin → Users) | All of the above, plus **Admin** with the areas their roles open |

- Anyone can sign up with email and password (8+ characters). They must click the emailed link before they can sign in.
- "My" data is found by the confirmed sign-in email: donations and registrations recorded under that email appear in the
  app. A devotee can't reach any admin data (each admin API is limited to staff roles).
- Adding a staff login (Admin → Users) for someone who already uses the app gives their own login the roles.
- Devotees can delete their account in Profile (the stores require this); the temple keeps its donation records.

## Building the phone apps

Needs, once: **Android Studio** (Android SDK) and **Xcode** (from the Mac App Store), with Java 21.

```bash
cd web
npm run cap:sync          # builds the screens for the apps and copies them into android/ and ios/
npx cap open android      # opens Android Studio: Run ▶ on an emulator or a phone (USB debugging)
npx cap open ios          # opens Xcode: choose a simulator or your iPhone, then Run ▶
```

Run `npm run cap:sync` after every change to the screens. Changes to the server (API) reach the apps immediately.

Icons and splash screens come from `web/assets/logo.png` (`npx capacitor-assets generate ...`, see git history).
**Before publishing, replace it with a 1024×1024 (or larger) logo**; the current one is enlarged from 256 px.

## How the apps sign in

The website uses an httpOnly cookie. The apps send `X-SevaDesk-App: 1` when signing in and get the token back in the
`X-Auth-Token` header; they keep it on the phone (Capacitor Preferences) and send it as `Authorization: Bearer …`.
App sign-ins last 60 days (`JWT_APP_TTL`) and still end at once on a password change, deactivation or account deletion.
The API accepts cross-origin calls only from the apps (`capacitor://localhost`, `https://localhost`).

## Publishing checklist

Accounts (in the temple's name): **Apple Developer Program** ($99/year) and **Google Play Console** ($25 once).

- [ ] High-resolution logo → regenerate icons and splash.
- [ ] App ID `org.iskconsomerset.app` (in `capacitor.config.ts`): confirm before the first upload; it can't change later.
- [ ] Privacy policy page on the website (what is collected: name, email, phone, address, donations; how to delete).
- [ ] Store listing: description, screenshots (phone sizes), category (Lifestyle), support email.
- [ ] A demo devotee login for the store reviewers (sign up one, note the password in "App review information").
- [ ] Donations: the apps open Stripe's page in the phone's browser (Safari / Chrome), as Apple requires for
      organisations that aren't approved nonprofits (guideline 3.2.2). If the temple is an approved nonprofit with Apple,
      in-app giving with Apple Pay is possible later.
- [ ] Android: signing key (Play App Signing) stored safely; iOS: signing in Xcode with the temple's team.
