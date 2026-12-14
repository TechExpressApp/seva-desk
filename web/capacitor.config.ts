import type { CapacitorConfig } from '@capacitor/cli';

/**
 * The ISKCON Somerset app for Android and iOS: the SevaDesk app's screens, bundled in the app, talking to
 * live.iskconsomerset.org (see src/app/core/native.ts). Build the screens with `npm run build:native`, then
 * `npx cap sync` copies them into android/ and ios/.
 */
const config: CapacitorConfig = {
  appId: 'org.iskconsomerset.app',
  appName: 'ISKCON Somerset',
  webDir: 'dist/native/browser',
  android: {
    // https://localhost, which the server allows (SecurityConfig.APP_ORIGINS)
  },
  plugins: {
    SplashScreen: {
      launchShowDuration: 1200,
      backgroundColor: '#ffffff',
      showSpinner: false,
    },
  },
};

export default config;
