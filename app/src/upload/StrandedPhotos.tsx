import { useEffect, useRef } from 'react';

import { useAuth } from '../auth/AuthContext';
import { Alert } from '../ui/alert';
import { uploadQueue } from './index';
import { confirmDiscard, saveToPhone } from './rescue';

// Photos left by a participant who is no longer signed in here (the login ran out, or
// someone else joined in this browser) are offered once, instead of staying out of sight.
export function StrandedPhotos() {
  const { state } = useAuth();
  const known = state.status === 'signedIn' || state.status === 'signedOut';
  const userId = state.status === 'signedIn' ? state.user.id : null;
  const offered = useRef(new Set<string>());

  useEffect(() => {
    if (!known) return;
    let stopped = false;
    void uploadQueue.stranded(userId).then((all) => {
      const items = all.filter((item) => !offered.current.has(item.id));
      if (stopped || items.length === 0) return;
      items.forEach((item) => offered.current.add(item.id));
      Alert.alert(`이전에 올리던 사진 ${items.length}장이 남아 있어요`, '지금 참여자로는 올릴 수 없어요.', [
        { text: '휴대폰에 저장', onPress: () => void saveToPhone(items) },
        { text: '지우기', style: 'destructive', onPress: () => confirmDiscard(items) },
        { text: '나중에', style: 'cancel' },
      ]);
    });
    return () => {
      stopped = true;
    };
  }, [known, userId]);

  return null;
}
