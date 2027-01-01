import { definePreset, palette } from '@primeuix/themes';
import Aura from '@primeuix/themes/aura';

/** PrimeNG theme for a temple: Aura with the temple's primary colour expanded into a full 50–950 palette, and its corners. */
export function sevaTheme(primaryColor: string, roundness = 1) {
  const r = (px: number) => `${Math.round(px * roundness)}px`;
  return {
    preset: definePreset(Aura, {
      primitive: { borderRadius: { none: '0', xs: r(2), sm: r(4), md: r(6), lg: r(8), xl: r(12) } },
      semantic: { primary: palette(primaryColor) },
    }),
    options: { darkModeSelector: '.sd-dark' },
  };
}
