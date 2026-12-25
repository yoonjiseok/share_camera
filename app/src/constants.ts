// Provisional client-side values. The length limits mirror the server's validation
// (UserService / RoomService); keep them in step. Confirm with the product owner before launch.
export const PROFILE_COLORS = [
  '#FF8A7A',
  '#FFB45E',
  '#F5D04C',
  '#8FD694',
  '#6CC5D9',
  '#7E9BF2',
  '#B58AF0',
  '#F28AC0',
] as const;

export const NICKNAME_MAX_LENGTH = 20;
export const ROOM_NAME_MAX_LENGTH = 30;
