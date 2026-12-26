import { Text, View } from 'react-native';

import type { Plans, PrepaidTier } from '../api/types';
import { spacing, type } from '../ui/theme';
import { ChoiceRow } from './ChoiceRow';
import { DateField } from './DateField';
import { koreanDay } from './dates';

// What an event room needs to know: how many people, and which day.
export function PrepaidFields({
  plans,
  tier,
  eventDate,
  onTier,
  onDate,
}: {
  plans: Plans;
  tier: PrepaidTier;
  eventDate: string;
  onTier: (tier: PrepaidTier) => void;
  onDate: (date: string) => void;
}) {
  return (
    <View style={{ gap: spacing.xxl }}>
      <View accessibilityRole="radiogroup">
        <Text style={type.label}>인원</Text>
        {plans.prepaid.tiers.map((option) => (
          <ChoiceRow
            key={option.tier}
            title={`${option.maxMembers}명까지`}
            selected={tier === option.tier}
            onPress={() => onTier(option.tier)}
          />
        ))}
      </View>
      <DateField label="행사 날짜" value={eventDate} min={koreanDay()} onChange={onDate} />
    </View>
  );
}

export const validEventDate = (date: string) => date !== '' && date >= koreanDay();
