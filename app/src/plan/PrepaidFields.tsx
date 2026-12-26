import { Text, View } from 'react-native';

import type { Plans, PrepaidTier } from '../api/types';
import { spacing, type } from '../ui/theme';
import { ChoiceRow } from './ChoiceRow';
import { DateField } from './DateField';
import { EVENT_DATE_FIXED, koreanDay } from './dates';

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
      <View style={{ gap: spacing.sm }}>
        <DateField label="행사 날짜" value={eventDate} min={koreanDay()} onChange={onDate} />
        <Text style={type.small}>{EVENT_DATE_FIXED}</Text>
      </View>
    </View>
  );
}

export const validEventDate = (date: string) => date !== '' && date >= koreanDay();
