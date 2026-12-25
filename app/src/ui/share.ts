import * as Clipboard from 'expo-clipboard';
import { Share } from 'react-native';

export function shareLink(url: string): void {
  void Share.share({ message: url });
}

export async function copyLink(url: string): Promise<boolean> {
  return Clipboard.setStringAsync(url);
}
