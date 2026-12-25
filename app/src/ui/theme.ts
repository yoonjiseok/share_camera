import type { TextStyle } from 'react-native';

// One small theme: values taken from the screen mockups.
export const colors = {
  canvas: '#F5F5F7',
  surface: '#FFFFFF',
  ink: '#17171C',
  grey: '#5F6168',
  line: '#E6E6EA',
  lineStrong: '#C9CAD1',
  accent: '#D92B58',
  accentPressed: '#A81E43',
  accentTint: '#FFE8EE',
  accentInk: '#7A1231',
  lockTile: '#3A3B42',
  danger: '#B3261E',
  kakao: '#FEE500',
  kakaoText: '#191919',
  // Camera and viewer (dark) surfaces.
  night: '#0E0E11',
  nightRaised: '#1B1C21',
  nightPanel: '#23242A',
  nightButton: '#2A2B31',
  nightText: '#FFFFFF',
  nightMuted: '#C9CAD1',
  live: '#FF6B8A',
  success: '#7FE0B0',
  scrim: 'rgba(14, 14, 17, 0.5)',
};

// Soft placeholder tints for photo tiles that have not loaded yet.
export const tints = ['#F2D9C9', '#D9DDEF', '#D7E3D2', '#F3D3DC', '#E9E2C8', '#CFE1E6'];

export const spacing = { xs: 4, sm: 8, md: 12, lg: 16, xl: 20, xxl: 24 };
export const radius = { tile: 10, md: 14, lg: 16, card: 20, xl: 24, pill: 22 };

// Custom fonts carry their weight in the family name; never combine them with fontWeight.
export const font = {
  regular: 'NotoSansKR_400Regular',
  medium: 'NotoSansKR_500Medium',
  bold: 'NotoSansKR_700Bold',
};

const text = (fontFamily: string, fontSize: number, color: string, lineHeight?: number): TextStyle => ({
  fontFamily,
  fontSize,
  color,
  lineHeight: lineHeight ?? Math.round(fontSize * 1.45),
});

export const type = {
  display: text(font.bold, 28, colors.ink, 37),
  title: text(font.bold, 24, colors.ink),
  heading: text(font.bold, 18, colors.ink),
  cardTitle: text(font.bold, 17, colors.ink),
  body: text(font.regular, 15, colors.ink),
  bodyMedium: text(font.medium, 15, colors.ink),
  bodyBold: text(font.bold, 15, colors.ink),
  label: text(font.bold, 14, colors.ink),
  caption: text(font.regular, 13, colors.grey),
  small: text(font.regular, 12, colors.grey),
};

export const TOUCH = 44;
