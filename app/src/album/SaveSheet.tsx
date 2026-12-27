import { ActivityIndicator, ScrollView, Text, View } from 'react-native';

import { Button, Sheet } from '../ui/components';
import { KakaoHint } from '../ui/KakaoHint';
import { colors, spacing, type } from '../ui/theme';
import { inKakaoTalk } from '../ui/kakao';
import { KAKAO_SAVE_HINT, KAKAO_SAVE_TITLE } from './handOver';
import { closeSave, deliverSave, saveVideo, useSaveState } from './save';

// Progress and result of saving several photos.
export function SaveSheet() {
  const state = useSaveState();
  // Mounted only while saving, so it is stacked above the photo viewer it may be opened from.
  if (state.phase === 'idle') return null;
  return (
    <Sheet visible title="원본 저장" onClose={closeSave}>
      <View accessibilityLiveRegion="polite" style={{ gap: spacing.md }}>
        <KakaoHint inset={false} />
        {state.soFar && state.phase !== 'done' && (
          <View>
            <Text style={type.bodyMedium}>
              {state.total > 0 ? `지금까지 올라온 사진 ${state.total}장을 저장해요` : '지금까지 올라온 사진을 저장해요'}
            </Text>
            <Text style={type.caption}>뒤에 올라오는 사진은 들어 있지 않아요</Text>
          </View>
        )}
        {state.phase === 'fetching' && (
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 46 }}>
            <ActivityIndicator size="small" color={colors.grey} />
            <Text style={type.body}>
              {state.total === 0 ? '저장할 사진을 준비하고 있어요' : `원본 받는 중 ${state.done} / ${state.total}`}
            </Text>
          </View>
        )}
        {state.phase === 'ready' && (
          <>
            <Text style={type.body}>
              {state.total}장 중 {state.count}장이 준비됐어요.
              {state.delivery === 'share' ? " 아래를 누른 뒤 '이미지 저장'을 골라 주세요." : ''}
              {state.part ? ' 사진이 많아 ZIP 파일 여러 개로 나눠 저장해요.' : ''}
            </Text>
            <Button
              title={
                state.delivery === 'share'
                  ? `${state.count}장 사진첩에 저장`
                  : `${state.part ? `${state.part}번째 ` : ''}ZIP 파일 저장 (${state.count}장)`
              }
              icon="download"
              onPress={deliverSave}
            />
          </>
        )}
        {state.phase === 'done' && (
          <View style={{ gap: spacing.xs }}>
            {(state.total > 0 || !state.videos) && (
            <Text style={type.bodyMedium}>
              {state.total === 0
                ? '저장할 사진이 없어요'
                : state.saved === 0
                  ? '저장하지 못했어요'
                  : state.folder && inKakaoTalk()
                    ? `${KAKAO_SAVE_TITLE}. ${KAKAO_SAVE_HINT}`
                    : !state.folder
                  ? `${state.saved}장을 넘겼어요`
                  : state.shared
                    ? `${state.saved}장을 저장했어요. 일부는 '내려받기' 폴더에 있어요`
                    : `${state.saved}장을 '내려받기' 폴더에 저장했어요`}
            </Text>
            )}
            {state.failed > 0 && (
              <Text style={type.caption}>
                {state.failed}장은 저장하지 못했어요. {state.error ?? '다시 시도해 주세요.'}
              </Text>
            )}
            {state.videos && (
              <>
                <Text style={type.bodyMedium}>동영상 {state.videos.length}개는 하나씩 저장해요</Text>
                <ScrollView style={{ maxHeight: 240 }} contentContainerStyle={{ gap: spacing.sm }}>
                  {state.videos.map((id, index) => (
                    <Button
                      key={id}
                      title={`동영상 ${index + 1} 저장`}
                      icon="download"
                      variant="outline"
                      size="md"
                      onPress={() => saveVideo(id)}
                    />
                  ))}
                </ScrollView>
              </>
            )}
          </View>
        )}
        <Button title={state.phase === 'done' ? '닫기' : '취소'} variant="text" size="sm" onPress={closeSave} />
      </View>
    </Sheet>
  );
}
