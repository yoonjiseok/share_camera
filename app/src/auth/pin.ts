// The optional 6-digit password of a participant. These checks mirror the server's (same
// wording); the server decides. The password lives in component state only: never in a URL,
// web storage, a log or an error report.
export const PIN_LENGTH = 6;

// What is typed or pasted, reduced to what the field takes.
export const cleanPin = (value: string) => value.replace(/[^0-9]/g, '').slice(0, PIN_LENGTH);

// Why this cannot become a password, or null. One repeated digit and straight runs
// (000000, 123456, 654321) are the first things anyone would try.
export function pinProblem(pin: string): string | null {
  if (!/^[0-9]{6}$/.test(pin)) return '비밀번호는 숫자 6자리로 정해 주세요.';
  const steps = Array.from(pin.slice(1), (digit, index) => Number(digit) - Number(pin[index]));
  if ([0, 1, -1].some((step) => steps.every((value) => value === step))) {
    return '너무 쉬운 비밀번호예요. 다른 숫자로 정해 주세요.';
  }
  return null;
}
