// Provisional client-side values. The length limits mirror the server's validation
// (UserService / RoomService); keep them in step. Confirm with the product owner before launch.
export const PROFILE_COLORS = [
  '#F3D3DC',
  '#F2D9C9',
  '#F6E3B8',
  '#E9E2C8',
  '#D7E3D2',
  '#CFE1E6',
  '#D9DDEF',
  '#E3D9F2',
] as const;

export const NICKNAME_MAX_LENGTH = 20;
export const ROOM_NAME_MAX_LENGTH = 30;

// Client-only display values (not server rules).
// Longest edge of the two downscaled copies made on the device before upload.
export const THUMB_EDGE = 480;
export const PREVIEW_EDGE = 2048;
// How often the album reloads while a gathering is open (no websockets).
export const OPEN_GATHERING_POLL_MS = 10_000;

// Upload maximums in bytes; they mirror StartUploadRequest in the server's openapi.yaml.
export const MAX_ORIGINAL_BYTES = 52_428_800;
export const MAX_THUMB_BYTES = 1_048_576;
export const MAX_PREVIEW_BYTES = 5_242_880;

// The server's limit on a nickname search.
export const MEMBER_SEARCH_MAX_LENGTH = 20;
