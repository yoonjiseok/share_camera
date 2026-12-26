import { cleanPin, pinProblem } from './pin';

describe('pinProblem', () => {
  it('accepts six digits', () => {
    for (const pin of ['482913', '112233', '123457', '890123', '000001']) expect(pinProblem(pin)).toBeNull();
  });

  it('asks for exactly six ASCII digits', () => {
    for (const pin of ['', '12345', '1234567', '12a456', ' 48291', '４８２９１３']) {
      expect(pinProblem(pin)).toContain('숫자 6자리');
    }
  });

  it('refuses one repeated digit and straight runs', () => {
    for (const pin of ['000000', '999999', '123456', '012345', '456789', '654321', '543210']) {
      expect(pinProblem(pin)).toContain('너무 쉬운');
    }
  });
});

describe('cleanPin', () => {
  it('keeps at most six digits', () => {
    expect(cleanPin('48-29 13x')).toBe('482913');
    expect(cleanPin('4829134')).toBe('482913');
    expect(cleanPin('abc')).toBe('');
  });
});
