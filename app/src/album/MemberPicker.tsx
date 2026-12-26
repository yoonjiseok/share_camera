import { useState } from 'react';
import { FlatList, Text } from 'react-native';

import type { Member } from '../api/types';
import { Avatar, Row, Sheet } from '../ui/components';
import { Icon } from '../ui/Icon';
import { SearchField } from '../ui/SearchField';
import { colors, spacing, type } from '../ui/theme';

// "친구 고르기" for rooms with too many people for a chip each: searchable, and only the
// rows on screen are rendered. Those with the most photos come first.
export function MemberPicker({
  visible,
  members,
  counts,
  myId,
  selected,
  onSelect,
  onClose,
}: {
  visible: boolean;
  members: Member[];
  counts: { userId: string; count: number }[];
  myId: string;
  selected: string | undefined;
  onSelect: (userId: string) => void;
  onClose: () => void;
}) {
  const [search, setSearch] = useState('');
  const count = new Map(counts.map((entry) => [entry.userId, entry.count]));
  const found = members
    .filter((member) => (member.nickname ?? '').toLowerCase().includes(search.trim().toLowerCase()))
    .sort((a, b) => (count.get(b.userId) ?? 0) - (count.get(a.userId) ?? 0));
  return (
    <Sheet visible={visible} title="친구 고르기" onClose={onClose}>
      <SearchField label="닉네임 검색" value={search} onChange={setSearch} />
      <FlatList
        data={found}
        keyExtractor={(member) => member.userId}
        style={{ height: 360, marginTop: spacing.sm }}
        keyboardShouldPersistTaps="handled"
        ListEmptyComponent={<Text style={[type.caption, { paddingVertical: spacing.lg }]}>찾는 닉네임이 없어요.</Text>}
        renderItem={({ item }) => {
          const name = item.userId === myId ? '나' : (item.nickname ?? '새 친구');
          return (
            <Row
              label={`${name}, 사진 ${count.get(item.userId) ?? 0}장`}
              onPress={() => {
                setSearch('');
                onSelect(item.userId);
              }}>
              <Avatar nickname={item.nickname} color={item.profileColor} size={28} />
              <Text numberOfLines={1} style={[item.userId === selected ? type.bodyMedium : type.body, { flex: 1 }]}>
                {name}
              </Text>
              <Text style={type.small}>{count.get(item.userId) ?? 0}장</Text>
              {item.userId === selected && <Icon name="check" size={16} color={colors.ink} />}
            </Row>
          );
        }}
      />
    </Sheet>
  );
}
