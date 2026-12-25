import { Share } from 'react-native';

export function shareLink(url: string): void {
  void Share.share({ message: url });
}
