import Svg, { Path, Rect } from 'react-native-svg';

import { colors } from './theme';

// Stroke icons drawn with react-native-svg, so they look the same on iOS, Android and the web.
const PATHS = {
  back: ['M15 6l-6 6 6 6'],
  chevron: ['M9 6l6 6-6 6'],
  plus: ['M12 5v14M5 12h14'],
  close: ['M6 6l12 12M18 6L6 18'],
  check: ['M5 12l5 5 9-10'],
  flip: ['M4 12a8 8 0 0 1 13.7-5.6L20 9M20 4v5h-5M20 12a8 8 0 0 1-13.7 5.6L4 15M4 20v-5h5'],
  scan: [
    'M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3',
  ],
  lock: ['M8 11V8a4 4 0 0 1 8 0v3'],
  heart: ['M12 20s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 10c0 5.6-7 10-7 10z'],
  download: ['M12 4v11M7 11l5 5 5-5M5 20h14'],
  trash: ['M5 7h14M10 7V5h4v2M7 7l1 12h8l1-12'],
  more: ['M5 12h.01M12 12h.01M19 12h.01'],
  settings: [
    'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z',
    'M19 12a7 7 0 0 0-.1-1.2l2-1.5-2-3.4-2.3.9a7 7 0 0 0-2-1.2L14.2 3h-4l-.4 2.6a7 7 0 0 0-2 1.2l-2.3-.9-2 3.4 2 1.5a7 7 0 0 0 0 2.4l-2 1.5 2 3.4 2.3-.9a7 7 0 0 0 2 1.2l.4 2.6h4l.4-2.6a7 7 0 0 0 2-1.2l2.3.9 2-3.4-2-1.5c.1-.4.1-.8.1-1.2z',
  ],
  camera: [
    'M4 8h3l2-3h6l2 3h3a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z',
    'M12 16a3 3 0 1 0 0-6 3 3 0 0 0 0 6z',
  ],
  flash: ['M13 3L5 14h6l-1 7 8-11h-6l1-7z'],
  image: ['M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4', 'M15 9h.01'],
  share: ['M12 15V4M8 8l4-4 4 4M5 13v6h14v-6'],
  flag: ['M5 21V4M5 5h11l-2 4 2 4H5'],
  block: ['M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM6 6l12 12'],
  wifi: ['M5 12.5a10 10 0 0 1 14 0M8 15.5a6 6 0 0 1 8 0M12 19h.01'],
  alert: ['M12 8v5M12 16.5h.01M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z'],
  bell: ['M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15L6 16zM10 20h4'],
  sort: ['M7 5v14M4 16l3 3 3-3M17 19V5M14 8l3-3 3 3'],
  copy: ['M9 9h10v11H9zM5 15V4h10'],
} as const;

export type IconName = keyof typeof PATHS;

type Props = { name: IconName; size?: number; color?: string; strokeWidth?: number; filled?: boolean };

export function Icon({ name, size = 24, color = colors.ink, strokeWidth = 2, filled }: Props) {
  return (
    <Svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke={color}
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden>
      {name === 'lock' && <Rect x={5} y={11} width={14} height={9} rx={2} />}
      {name === 'scan' && <Rect x={9} y={9} width={6} height={6} rx={1} />}
      {PATHS[name].map((d) => (
        <Path key={d} d={d} fill={filled ? color : 'none'} />
      ))}
    </Svg>
  );
}
