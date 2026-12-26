import { useRouter } from 'expo-router';
import { useEffect, useState } from 'react';

import { ApiError, errorMessage } from '../../api/errors';
import { useAuth } from '../../auth/AuthContext';
import { invitedCode, type KakaoCallback, kakaoRedirectUri, readCallback } from '../../auth/kakao';
import { setNext } from '../../auth/next';
import { Alert } from '../../ui/alert';
import { Button, EmptyState, Loading, Screen } from '../../ui/components';
import { spacing } from '../../ui/theme';

// Where Kakao sends the person back: {site}/auth/kakao?code=…&state=…
// The answer is read once per address (the state is used up), and exchanged once, however
// often the screen is mounted.
let read: { search: string; callback: KakaoCallback } | null = null;
let exchange: { search: string; result: Promise<{ merged: boolean }> } | null = null;

function readOnce(search: string): KakaoCallback {
  if (read?.search !== search) read = { search, callback: readCallback(search, window.sessionStorage) };
  return read.callback;
}

export default function KakaoCallbackScreen() {
  const router = useRouter();
  const { state, needsOnboarding, continueWithKakao } = useAuth();
  const [search] = useState(() => window.location.search);
  const [callback] = useState(() => readOnce(search));
  const [outcome, setOutcome] = useState<'working' | 'done' | { failed: string }>('working');

  useEffect(() => {
    if (callback.type !== 'ok') return;
    if (exchange?.search !== search) {
      exchange = { search, result: continueWithKakao({ code: callback.code, redirectUri: kakaoRedirectUri() }) };
    }
    let cancelled = false;
    exchange.result.then(
      ({ merged }) => {
        if (cancelled) return;
        if (merged) Alert.alert('카카오 계정에 연결했어요', '이 계정으로 쓰던 방과 지금 방을 하나로 합쳤어요.');
        setNext(callback.next);
        setOutcome('done');
      },
      (error: unknown) => {
        if (cancelled) return;
        const refused = error instanceof ApiError && error.code === 'UNAUTHORIZED';
        setOutcome({ failed: refused ? '카카오 로그인을 확인하지 못했어요. 다시 시도해 주세요.' : errorMessage(error) });
      },
    );
    return () => {
      cancelled = true;
    };
    // Runs once: the sign-in it causes must not start it again.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Leave the callback address (and its code) once the screens behind it are available.
  const signedIn = state.status === 'signedIn';
  // Someone who left from an invite link goes back to it when the login did not happen.
  const invite = callback.type === 'invalid' ? null : invitedCode(callback.next);
  const leave = () => router.replace(invite ? `/i/${invite}` : '/');
  useEffect(() => {
    if (callback.type === 'cancelled') leave();
    else if (outcome === 'done' && signedIn) router.replace(needsOnboarding ? '/onboarding' : '/');
    // `leave` only reads the callback, which never changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [callback, outcome, signedIn, needsOnboarding, router]);

  const problem =
    callback.type === 'invalid'
      ? '이 창에서 시작한 로그인이 아니에요. 처음부터 다시 시도해 주세요.'
      : typeof outcome === 'object'
        ? outcome.failed
        : null;
  if (problem === null) return <Loading />;
  return (
    <Screen>
      <EmptyState title="로그인하지 못했어요" message={problem}>
        <Button title="닫기" variant="outline" size="md" onPress={leave} style={{ marginTop: spacing.lg }} />
      </EmptyState>
    </Screen>
  );
}
