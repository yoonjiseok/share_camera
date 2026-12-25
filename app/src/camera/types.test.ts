import { inviteCodeFromLink } from './types';

describe('inviteCodeFromLink', () => {
  it('reads the code from an invite link', () => {
    expect(inviteCodeFromLink('https://invite.example/i/Ab3_x-9')).toBe('Ab3_x-9');
    expect(inviteCodeFromLink(' sharecamera://i/Ab3?x=1 ')).toBe('Ab3');
  });

  it('rejects anything else', () => {
    expect(inviteCodeFromLink('https://example.com/')).toBeNull();
    expect(inviteCodeFromLink('https://example.com/i/')).toBeNull();
    expect(inviteCodeFromLink('hello')).toBeNull();
  });
});
