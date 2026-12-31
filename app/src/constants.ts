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
// While open, only the gathering's counts are polled; the photo list (a signed address per
// photo) is reloaded when they change. Hearts change no count, so the hearts order also
// reloads this often.
export const HEARTS_REFRESH_MS = 60_000;
// And any list this old is reloaded: its view addresses expire after 15 minutes.
export const PHOTO_ADDRESS_MAX_AGE_MS = 10 * 60_000;

// What one ZIP file may hold when originals are saved. The originals and then the ZIP are in
// memory, so this bounds what a browser tab must survive. Unmeasured on real phones.
export const ZIP_BATCH_MAX_FILES = 50;
export const ZIP_BATCH_MAX_BYTES = 100 * 1024 * 1024;
// How long a ZIP's blob address stays valid before the next batch is fetched: the browser
// must have taken the download over first. Unmeasured on real phones.
export const DOWNLOAD_SETTLE_MS = 5_000;

// An API call with no complete answer by now counts as a network failure.
export const API_TIMEOUT_MS = 30_000;

// Upload maximums in bytes; they mirror StartUploadRequest in the server's openapi.yaml.
export const MAX_ORIGINAL_BYTES = 52_428_800;
export const MAX_THUMB_BYTES = 1_048_576;
export const MAX_PREVIEW_BYTES = 5_242_880;

// The server's limit on a nickname search.
export const MEMBER_SEARCH_MAX_LENGTH = 20;

// Videos. The limits themselves (length, size, counts) come from RoomDetail.video.
// Parts of one video sent at the same time.
export const VIDEO_PART_CONCURRENCY = 3;
// Part addresses asked for in one call (the server takes at most 50). An address lives one
// hour, so only a few are asked for ahead.
export const VIDEO_ADDRESS_BATCH = 6;
// An address older than this is asked for again instead of used.
export const VIDEO_ADDRESS_MAX_AGE_MS = 50 * 60_000;
// Failed sends of one part before the whole upload is checked with the server again.
export const VIDEO_PART_TRIES = 5;
// A transfer that moved no bytes for this long is given up and tried again.
export const VIDEO_STALL_TIMEOUT_MS = 60_000;
// The content hash of a video covers its size and this much of its head and its tail.
export const VIDEO_HASH_WINDOW_BYTES = 4 * 1024 * 1024;
// The most of a video's metadata that is read into memory; a file with more is refused.
export const VIDEO_METADATA_MAX_BYTES = 64 * 1024 * 1024;
// Completing a video upload takes the server far longer than other calls. Unmeasured.
export const VIDEO_COMPLETE_TIMEOUT_MS = 3 * 60_000;
// Where the poster frame is taken: not the very start, which is often black.
export const VIDEO_POSTER_TIME_S = 0.1;
// How long the browser is given to read a video's metadata, and then to draw a frame.
export const VIDEO_PROBE_TIMEOUT_MS = 20_000;

// How often the QR display page asks for the room's link again.
export const INVITE_REFRESH_MS = 5 * 60_000;
