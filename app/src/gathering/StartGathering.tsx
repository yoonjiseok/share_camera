import { Text, View } from 'react-native';

import { Button } from '../ui/components';
import { spacing, type } from '../ui/theme';
import { DAILY_START_USED } from './startState';

// "모임 시작하기", greyed with the reason once a free room's start for today is used.
export function StartGathering({
  usedToday,
  starting,
  onStart,
  onSeePlans,
}: {
  usedToday: boolean;
  starting: boolean;
  onStart: () => void;
  // Given where the screen has no other way to the plan step.
  onSeePlans?: () => void;
}) {
  return (
    <View style={{ gap: spacing.sm }}>
      <Button title="모임 시작하기" disabled={usedToday} loading={starting} onPress={onStart} />
      {usedToday && <Text style={[type.caption, { textAlign: 'center' }]}>{DAILY_START_USED}</Text>}
      {usedToday && onSeePlans && <Button title="방 종류 보기" variant="text" size="sm" onPress={onSeePlans} />}
    </View>
  );
}
