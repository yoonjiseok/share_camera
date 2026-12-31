import { useEffect, useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';
import { createPortal } from 'react-dom';

import { colors, font } from '../ui/theme';
import { quietZone, shortLink } from './qrDisplay';

export const QR_INSTRUCTION = '카메라로 QR을 찍고 사진을 올려 주세요';

const SHEET_ID = 'qr-print';
// 137mm: with the text, inside one A4 page.
const PRINT_SIDE = 520;

// Paper gets only the sheet: the app, its controls and its dialogs are left out.
const CSS = `
#${SHEET_ID} { display: none; }
@media print {
  @page { size: A4; margin: 15mm; }
  html, body { height: auto !important; overflow: visible !important; }
  body > * { display: none !important; }
  body > #${SHEET_ID} { display: block !important; break-inside: avoid; }
}
`;

// A copy of the code outside the app's layout, seen only by the printer.
// `until` is the day the link stops working, already formatted; paper cannot update itself.
export function QrPrintSheet({ name, url, until }: { name: string; url: string; until?: string }) {
  // Made once; in the document only while this is mounted.
  const [host] = useState(() => Object.assign(document.createElement('div'), { id: SHEET_ID }));

  useEffect(() => {
    const style = document.createElement('style');
    style.textContent = CSS;
    document.head.appendChild(style);
    document.body.appendChild(host);
    return () => {
      style.remove();
      host.remove();
    };
  }, [host]);

  return createPortal(
    <View style={styles.page}>
      <Text style={styles.name}>{name}</Text>
      <QRCode
        value={url}
        size={PRINT_SIDE}
        quietZone={quietZone(PRINT_SIDE)}
        color={colors.ink}
        backgroundColor={colors.surface}
      />
      <Text style={styles.line}>{QR_INSTRUCTION}</Text>
      <Text style={styles.link}>{shortLink(url)}</Text>
      {until ? <Text style={styles.link}>{until}까지 쓸 수 있어요</Text> : null}
    </View>,
    host,
  );
}

const styles = StyleSheet.create({
  page: { alignItems: 'center', gap: 20, paddingTop: 24 },
  name: { fontFamily: font.medium, fontSize: 36, lineHeight: 48, color: colors.ink, textAlign: 'center' },
  line: { fontFamily: font.regular, fontSize: 24, lineHeight: 34, color: colors.ink, textAlign: 'center' },
  link: { fontFamily: font.regular, fontSize: 16, lineHeight: 24, color: colors.grey, textAlign: 'center' },
});
