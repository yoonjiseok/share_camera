// "다른 기기에서 로그아웃": how many other browsers this person is signed in on, and what the
// settings screen says about it.

// Null: unknown (the request failed, or the answer had no usable number). The number is then
// not shown, and signing the others out stays possible.
export async function otherSessionCount(read: () => Promise<unknown>): Promise<number | null> {
  try {
    const count = await read();
    return typeof count === 'number' && Number.isInteger(count) && count >= 0 ? count : null;
  } catch {
    return null;
  }
}

export function otherSessionsCaption(count: number | null): string | null {
  if (count === null) return null;
  return count === 0 ? '이 기기에서만 로그인되어 있어요' : `다른 기기 ${count}곳에서 로그인되어 있어요`;
}

export function canSignOutOthers(count: number | null): boolean {
  return count !== 0;
}
