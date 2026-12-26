import type { TextStyle } from 'react-native';

// Minimal theme: white ground, ink text, photos carry the colour. One soft rose accent,
// used only for hearts, the "모임 중" indicator and small highlights — never for buttons.
export const colors = {
  surface: '#FFFFFF',
  ink: '#16161A',
  // Secondary text. 5.3:1 on white.
  grey: '#6B6B73',
  // Placeholder text. 4.5:1 on white.
  placeholder: '#767680',
  // Chevrons and other marks that carry no text.
  faint: '#B4B4BB',
  line: '#ECECEF',
  lineStrong: '#D6D6DC',
  // Very light neutral tint: photo placeholders, locked tiles, pressed rows.
  wash: '#F5F5F6',
  // Rose. 4.8:1 on white, so it may carry small text.
  accent: '#B8506A',
  accentTint: '#FBF2F4',
  accentInk: '#8A3349',
  danger: '#B3372E',
  kakao: '#FEE500',
  kakaoText: '#191919',
  // Camera and viewer (dark) surfaces.
  night: '#0B0B0D',
  nightPanel: '#17171A',
  nightText: '#FFFFFF',
  nightMuted: '#B9B9C0',
  nightLine: 'rgba(255, 255, 255, 0.28)',
  // Translucent backing for text that sits on a photo or the viewfinder.
  nightVeil: 'rgba(11, 11, 13, 0.55)',
  // Rose on dark surfaces.
  live: '#F2A0B3',
  scrim: 'rgba(22, 22, 26, 0.32)',
};

// Soft placeholder tints for photo tiles that have not loaded yet.
export const tints = ['#F3EDE8', '#ECEEF3', '#EDF1EB', '#F4ECEE', '#F1EFE6', '#EAF0F1'];

export const spacing = { xs: 4, sm: 8, md: 12, lg: 16, xl: 20, xxl: 24, xxxl: 32, huge: 48 };
// Page gutter for text and controls. Photo grids ignore it and run edge to edge.
export const GUTTER = 20;
// Gap between photos in a grid.
export const PHOTO_GAP = 2;
export const radius = { photo: 4, control: 8, sheet: 18, pill: 999 };
// Widest the page column gets on a desktop screen.
export const PAGE_WIDTH = 520;

export const HAIRLINE = 1;

// Custom fonts carry their weight in the family name; never combine them with fontWeight.
// Two weights only: regular for reading, medium for anything that needs emphasis.
// Each name is followed by the phone's own fonts: text shows at once and changes to Noto
// Sans KR when that has loaded (sizes and line heights stay).
const SYSTEM = "-apple-system, BlinkMacSystemFont, 'Apple SD Gothic Neo', 'Malgun Gothic', sans-serif";
export const font = {
  regular: `NotoSansKR_400Regular, ${SYSTEM}`,
  medium: `NotoSansKR_500Medium, ${SYSTEM}`,
};

const text = (
  fontFamily: string,
  fontSize: number,
  lineHeight: number,
  color: string,
  letterSpacing: number,
): TextStyle => ({ fontFamily, fontSize, lineHeight, color, letterSpacing });

export const type = {
  // Large type is set in the regular weight: size carries the emphasis, not boldness.
  display: text(font.regular, 26, 37, colors.ink, -0.6),
  title: text(font.regular, 21, 30, colors.ink, -0.4),
  heading: text(font.medium, 16, 24, colors.ink, -0.3),
  body: text(font.regular, 15, 23, colors.ink, -0.2),
  bodyMedium: text(font.medium, 15, 23, colors.ink, -0.2),
  // Section labels and field labels.
  label: text(font.medium, 13, 19, colors.grey, -0.1),
  caption: text(font.regular, 13, 20, colors.grey, -0.1),
  small: text(font.regular, 12, 18, colors.grey, 0),
};

export const TOUCH = 44;
