import { dismissPinHint, pinHintDismissed, wantsPinHint } from './pinHint';

const store = () => {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => void values.set(key, value),
  };
};

it('remembers that the line was closed', () => {
  const browser = store();
  expect(pinHintDismissed(browser)).toBe(false);
  dismissPinHint(browser);
  expect(pinHintDismissed(browser)).toBe(true);
});

it('does without storage', () => {
  const broken = {
    getItem: () => {
      throw new Error('blocked');
    },
    setItem: () => {
      throw new Error('blocked');
    },
  };
  expect(pinHintDismissed(broken)).toBe(false);
  expect(() => dismissPinHint(broken)).not.toThrow();
});

it('is only for someone without a way back', () => {
  expect(wantsPinHint({ hasPin: false, kakaoLinked: false }, false)).toBe(true);
  expect(wantsPinHint({ hasPin: true, kakaoLinked: false }, false)).toBe(false);
  expect(wantsPinHint({ hasPin: false, kakaoLinked: true }, false)).toBe(false);
  expect(wantsPinHint({ hasPin: false, kakaoLinked: false }, true)).toBe(false);
});
