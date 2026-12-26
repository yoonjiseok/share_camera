import { useState } from 'react';
import { ActivityIndicator, FlatList, Text, View } from 'react-native';

import { errorMessage } from '../api/errors';
import type { Member } from '../api/types';
import { MEMBER_SEARCH_MAX_LENGTH } from '../constants';
import { useMembers } from '../room/useMembers';
import { Avatar, Row, Sheet } from '../ui/components';
import { Icon } from '../ui/Icon';
import { SearchField } from '../ui/SearchField';
import { colors, spacing, type } from '../ui/theme';
import { useDebounced } from '../ui/useDebounced';

// "친구 고르기" for rooms with too many people for a chip each: searchable, loaded a page at
// a time, those with the most photos first.
export function MemberPicker({
  visible,
  roomId,
  counts,
  myId,
  selected,
  onSelect,
  onClose,
}: {
  visible: boolean;
  roomId: string;
  // This gathering's photos per person.
  counts: { userId: string; count: number }[];
  myId: string;
  selected: string | undefined;
  onSelect: (member: Member) => void;
  onClose: () => void;
}) {
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim());
  const list = useMembers(roomId, { q, sort: 'photos', enabled: visible });
  const count = new Map(counts.map((entry) => [entry.userId, entry.count]));
  return (
    <Sheet visible={visible} title="친구 고르기" onClose={onClose}>
      <SearchField label="닉네임 검색" value={search} onChange={setSearch} maxLength={MEMBER_SEARCH_MAX_LENGTH} />
      <FlatList
        data={list.members}
        keyExtractor={(member) => member.userId}
        style={{ height: 360, marginTop: spacing.sm }}
        keyboardShouldPersistTaps="handled"
        onEndReached={list.loadMore}
        onEndReachedThreshold={0.6}
        ListEmptyComponent={
          list.isPending ? (
            <ActivityIndicator accessibilityLabel="불러오는 중" size="small" color={colors.grey} style={{ margin: spacing.lg }} />
          ) : (
            <Text style={[type.caption, { paddingVertical: spacing.lg }]}>
              {list.isError ? errorMessage(list.error) : '찾는 닉네임이 없어요.'}
            </Text>
          )
        }
        renderItem={({ item }) => {
          const name = item.userId === myId ? '나' : (item.nickname ?? '새 친구');
          return (
            <Row
              label={`${name}${item.isCreator ? ', 방 만든 사람' : ''}, 사진 ${count.get(item.userId) ?? 0}장`}
              onPress={() => {
                setSearch('');
                onSelect(item);
              }}>
              <Avatar nickname={item.nickname} color={item.profileColor} size={28} />
              <View style={{ flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
                <Text numberOfLines={1} style={[item.userId === selected ? type.bodyMedium : type.body, { flexShrink: 1 }]}>
                  {name}
                </Text>
                {item.isCreator && <Text style={type.small}>방 만든 사람</Text>}
              </View>
              <Text style={type.small}>{count.get(item.userId) ?? 0}장</Text>
              {item.userId === selected && <Icon name="check" size={16} color={colors.ink} />}
            </Row>
          );
        }}
      />
    </Sheet>
  );
}
