// Colors of the website, taken from the app's design tokens (shared/design-tokens/tokens.json,
// palette "Midnight Glow"), so the site matches the app. The build turns them into CSS custom
// properties; the tests check the WCAG 2.2 AA contrast of every text pair listed in `contrastPairs`.

export const palette = {
  white: '#FFFFFF',
  teal100: '#D6FBFF',
  teal400: '#23CEE1',
  teal500: '#00B3C7',
  teal600: '#008E9E',
  teal700: '#007380',
  teal800: '#00535C',
  cyan400: '#1AC9FF',
  cyan600: '#0095C2',
  indigo400: '#5870E4',
  indigo700: '#1F2E7A',
  indigo750: '#182253',
  indigo800: '#131B44',
  indigo850: '#0F1638',
  indigo900: '#0A102E',
  indigo950: '#060A1E',
  slate25: '#F8F9FC',
  slate50: '#EDF0F7',
  slate150: '#CDD3E4',
  slate300: '#A8B0C7',
  slate600: '#4B5572',
  slate700: '#29324C',
  green400: '#3DD68C',
  green700: '#12784F',
  amber300: '#FFB547',
  amber700: '#9A5B00',
  red400: '#FF6B6B',
  red600: '#C42B36',
};

/** Semantic colors for light and dark mode (names follow the app tokens where one exists). */
export const theme = {
  light: {
    bg: palette.slate50,
    surface: palette.slate25,
    elevated: palette.white,
    text: palette.indigo900,
    textSecondary: palette.slate600,
    accent: palette.teal700,
    onAccent: palette.white,
    separator: palette.slate150,
    success: palette.green700,
    // Errors and destructive actions (the account deletion form).
    danger: palette.red600,
    // The hero "stage" (a TV glowing in a dark room) is dark in both modes.
    stage: palette.indigo950,
    stageText: palette.slate50,
    stageTextSecondary: palette.slate300,
    stageAccent: palette.teal400,
  },
  dark: {
    bg: palette.indigo950,
    surface: palette.indigo850,
    elevated: palette.indigo750,
    text: palette.slate50,
    textSecondary: palette.slate300,
    accent: palette.teal400,
    onAccent: palette.indigo950,
    separator: palette.slate700,
    success: palette.green400,
    danger: palette.red400,
    stage: palette.indigo950,
    stageText: palette.slate50,
    stageTextSecondary: palette.slate300,
    stageAccent: palette.teal400,
  },
};

/** Text and UI pairs that must meet WCAG 2.2 AA (4.5:1 for text, 3:1 for UI parts). */
export const contrastPairs = [
  ['text', 'bg', 4.5],
  ['text', 'surface', 4.5],
  ['text', 'elevated', 4.5],
  ['textSecondary', 'bg', 4.5],
  ['textSecondary', 'surface', 4.5],
  ['textSecondary', 'elevated', 4.5],
  ['accent', 'bg', 4.5],
  ['accent', 'surface', 4.5],
  ['accent', 'elevated', 4.5],
  ['onAccent', 'accent', 4.5],
  ['success', 'surface', 3],
  ['danger', 'bg', 4.5],
  ['danger', 'surface', 4.5],
  ['onAccent', 'danger', 4.5],
  ['stageText', 'stage', 4.5],
  ['stageTextSecondary', 'stage', 4.5],
  ['stageAccent', 'stage', 4.5],
];

/** CSS custom properties for one mode. */
export function cssVariables(mode) {
  return Object.entries(theme[mode])
    .map(([name, value]) => `--${name.replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`)}:${value}`)
    .join(';');
}

/** WCAG 2.x relative luminance of an opaque #RRGGBB color. */
export function luminance(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255);
  const lin = (c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
  return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
}

export function contrast(a, b) {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}
