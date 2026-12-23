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

### Getting the apps from the website

The website's **Get the app** page (`/get-the-app`, linked in the footer; `apps` in the site settings) offers:

- **Android:** the signed app, downloaded straight from the website. GitHub builds it and publishes it as
  `iskcon-somerset.apk` on the release **android-app**
  (`https://github.com/TechExpressApp/seva-desk/releases/download/android-app/iskcon-somerset.apk`), replacing the
  previous version each time `web/` changes on main. Each build has a higher version number (`1.0.<run>`), so it
  installs over the old app and keeps the sign-in.
- **iPhone / iPad:** Apple only installs apps from the App Store, so the page shows how to add the web app (`/app`)
  to the home screen in Safari. `/app.webmanifest` and `/app-icon.png` give it the temple's name and icon and make it
  open full screen. Once the app is in the App Store, set `apps.appStore` and the page links there instead.

**The release key.** The Android app is signed with the temple's own key, created on 2026-12-23 and kept on the
admin's Mac in `~/.sevadesk/android/` (not in Git). GitHub signs with it from three repository secrets
(**Settings → Secrets and variables → Actions**): `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD` and
`ANDROID_KEY_ALIAS`; their values are in `~/.sevadesk/android/github-secrets.txt`. Keep a backup of the key file and
its password (e.g. in the temple's password manager). **If the key is lost, installed apps can never be updated**:
everyone would have to uninstall and install again. Without the secrets, GitHub builds only the test app below.

### Android test app without Android Studio

GitHub builds an installable test app (`.apk`) whenever `web/` changes on main
(`.github/workflows/android.yml`; also **Actions → Android test app → Run workflow**).

1. On GitHub open **Actions → Android test app**, click the latest green run, and download the file under **Artifacts**
   (it comes as a .zip; the `.apk` is inside). Files are kept 30 days.
2. Copy the `.apk` to an Android phone (or download it there), tap it, and allow "Install unknown apps" when asked.
3. Newer builds install over the old one. If Android says the app "conflicts" with an installed one
   (the build's signing key is reset after ~7 days without builds), uninstall the old app first.

This is a test build only: the Play Store needs a release build signed with the temple's own key.

### On your own Mac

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
- [ ] Android: the release key above (for Play, upload it or let Play App Signing manage it) stored safely; iOS: signing in Xcode with the temple's team.
