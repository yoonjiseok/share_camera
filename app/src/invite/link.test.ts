import { inviteCodeFromLink, isInviteCode } from './link';

describe('pasted invite', () => {
  it('finds the code in an invite link', () => {
    expect(inviteCodeFromLink('https://example.test/i/aB3_x-9')).toBe('aB3_x-9');
    expect(inviteCodeFromLink('  http://localhost:8081/i/abc?utm=1 ')).toBe('abc');
  });

  it('takes a pasted code', () => {
    expect(inviteCodeFromLink(' aB3_x-9kQ2 ')).toBe('aB3_x-9kQ2');
  });

  it('ignores other text', () => {
    expect(inviteCodeFromLink('https://example.test/rooms/abc')).toBeNull();
    expect(inviteCodeFromLink('https://example.test/i/')).toBeNull();
    expect(inviteCodeFromLink('hello')).toBeNull();
    expect(isInviteCode('abc/def')).toBe(false);
    expect(isInviteCode(undefined)).toBe(false);
  });
});
