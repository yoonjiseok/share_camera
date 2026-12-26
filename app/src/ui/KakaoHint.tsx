import { Text } from 'react-native';

import { inKakaoTalk, missingCapability } from './kakao';
import { GUTTER, spacing, type } from './theme';

// Shown only inside KakaoTalk when something is missing. A hint, never a block.
export function KakaoHint({ inset = true }: { inset?: boolean }) {
  if (!inKakaoTalk() || !missingCapability()) return null;
  return (
    <Text style={[type.small, inset && { paddingHorizontal: GUTTER, paddingVertical: spacing.sm }]}>
      카카오톡 안에서는 사진 저장이 안 될 수 있어요. 메뉴에서 &apos;다른 브라우저로 열기&apos;를 눌러 주세요.
    </Text>
  );
}
