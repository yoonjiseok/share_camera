import { otherSessionCount } from '../auth/otherSessions';
import { config } from '../config';
import { VIDEO_COMPLETE_TIMEOUT_MS } from '../constants';
import { createApiClient } from './client';
import type {
  BlockedUser,
  Gathering,
  GatheringDetail,
  HeartState,
  Invite,
  InvitePreview,
  KickedParticipant,
  KickResult,
  MemberPage,
  MemberSort,
  JoinRequest,
  JoinResponse,
  KakaoLinkResponse,
  KakaoLoginResponse,
  KakaoRequest,
  OriginalUrl,
  PaidSubscription,
  Payment,
  PaymentPage,
  Photo,
  PhotoPage,
  PhotoSort,
  Plans,
  PrepaidTier,
  Room,
  RoomDetail,
  Session,
  UpdateMeRequest,
  UploadStart,
  UploadStartRequest,
  User,
  VideoPartUrls,
  VideoStart,
  VideoStartRequest,
  VideoUploadedParts,
} from './types';

type SessionHandlers = { onSession: (session: Session) => void; onSessionEnded: () => void };

const noHandlers: SessionHandlers = { onSession: () => {}, onSessionEnded: () => {} };
let handlers = noHandlers;

export function setSessionHandlers(next: SessionHandlers | null) {
  handlers = next ?? noHandlers;
}

const client = createApiClient({
  baseUrl: config.apiBaseUrl,
  onSession: (session) => handlers.onSession(session),
  onSessionEnded: () => handlers.onSessionEnded(),
});

// For answers that start a session: they carry the access token and set the cookie.
async function starting<T extends { accessToken: string; user: { id: string } }>(response: Promise<T>): Promise<T> {
  const result = await response;
  client.setAccessToken(result.accessToken, result.user.id);
  return result;
}

const id = encodeURIComponent;

function queryString(query: Record<string, string | number | undefined>): string {
  const params = Object.entries(query)
    .filter(([, value]) => value !== undefined && value !== '')
    .map(([key, value]) => `${key}=${id(String(value))}`)
    .join('&');
  return params ? `?${params}` : '';
}

export const api = {
  restoreSession: () => client.restore(),
  logout: () => client.logout(),
  // Every other signed-in browser of this person; this one stays signed in.
  logoutOtherDevices: () => client.request<void>('POST', '/v1/auth/logout-others', { cookie: true }),
  // How many those are, or null when it cannot be told. The only place that knows where the
  // number comes from.
  otherSessions: () =>
    otherSessionCount(
      async () => (await client.request<{ otherSessionCount?: number }>('GET', '/v1/me')).otherSessionCount,
    ),
  // The Kakao code must never be logged.
  loginWithKakao: (body: KakaoRequest) =>
    starting(client.request<KakaoLoginResponse>('POST', '/v1/auth/kakao', { body, auth: false })),
  linkKakao: (body: KakaoRequest) =>
    starting(client.request<KakaoLinkResponse>('POST', '/v1/me/kakao', { body })),
  // Join without a login: creates the participant and the session in one step.
  joinAsGuest: (code: string, body: JoinRequest) =>
    starting(client.request<JoinResponse>('POST', `/v1/invites/${id(code)}/join`, { body, auth: false })),

  updateMe: (body: UpdateMeRequest) => client.request<User>('PATCH', '/v1/me', { body }),
  deleteMe: async () => {
    await client.request<void>('DELETE', '/v1/me');
    client.setAccessToken(null);
  },

  createRoom: (name: string) => client.request<Room>('POST', '/v1/rooms', { body: { name } }),
  listRooms: () => client.request<{ rooms: Room[] }>('GET', '/v1/rooms'),
  getRoom: (roomId: string) => client.request<RoomDetail>('GET', `/v1/rooms/${id(roomId)}`),
  renameRoom: (roomId: string, name: string) =>
    client.request<Room>('PATCH', `/v1/rooms/${id(roomId)}`, { body: { name } }),
  leaveRoom: (roomId: string) => client.request<void>('POST', `/v1/rooms/${id(roomId)}/leave`),
  // The room's creator only. Every photo and video goes with it; cannot be undone.
  deleteRoom: (roomId: string) => client.request<void>('DELETE', `/v1/rooms/${id(roomId)}`),

  listMembers: (roomId: string, query: { q?: string; sort?: MemberSort; cursor?: string; limit?: number } = {}) =>
    client.request<MemberPage>('GET', `/v1/rooms/${id(roomId)}/members${queryString(query)}`),

  // The room creator's tools. Removed photos cannot be brought back.
  removeRoomPhotos: (roomId: string, photoIds: string[]) =>
    client.request<{ removedCount: number }>('POST', `/v1/rooms/${id(roomId)}/photos/remove`, { body: { photoIds } }),
  removeMemberPhotos: (roomId: string, userId: string) =>
    client.request<{ removedCount: number }>('POST', `/v1/rooms/${id(roomId)}/members/${id(userId)}/photos/remove`),
  kick: (roomId: string, userId: string, removePhotos: boolean) =>
    client.request<KickResult>('POST', `/v1/rooms/${id(roomId)}/members/${id(userId)}/kick`, {
      body: { removePhotos },
    }),
  undoKick: (roomId: string, userId: string) =>
    client.request<void>('DELETE', `/v1/rooms/${id(roomId)}/members/${id(userId)}/kick`),
  listKicked: (roomId: string) =>
    client.request<{ participants: KickedParticipant[] }>('GET', `/v1/rooms/${id(roomId)}/kicked`),

  // The room's usable invite; the server creates one if there is none. Never revokes.
  getCurrentInvite: (roomId: string) => client.request<Invite>('GET', `/v1/rooms/${id(roomId)}/invite`),
  // Revokes the room's previous invite and returns a new one.
  createInvite: (roomId: string) => client.request<Invite>('POST', `/v1/rooms/${id(roomId)}/invites`),
  getInvitePreview: (code: string) =>
    client.request<InvitePreview>('GET', `/v1/invites/${id(code)}`, { auth: false }),
  acceptInvite: (code: string) => client.request<Room>('POST', `/v1/invites/${id(code)}/accept`),

  startGathering: (roomId: string) =>
    client.request<Gathering>('POST', `/v1/rooms/${id(roomId)}/gatherings`, { body: {} }),
  endGathering: (gatheringId: string) =>
    client.request<Gathering>('POST', `/v1/gatherings/${id(gatheringId)}/end`),
  listGatherings: (roomId: string) =>
    client.request<{ gatherings: Gathering[] }>('GET', `/v1/rooms/${id(roomId)}/gatherings`),
  // `userId`: whose access is asked about (the upload queue).
  getGathering: (gatheringId: string, userId?: string) =>
    client.request<GatheringDetail>('GET', `/v1/gatherings/${id(gatheringId)}`, { as: userId }),

  // Upload: start -> PUT three files to the returned URLs -> complete.
  // `userId`: whose photo it is. Not sent when the session is somebody else's.
  startUpload: (gatheringId: string, body: UploadStartRequest, userId?: string) =>
    client.request<UploadStart>('POST', `/v1/gatherings/${id(gatheringId)}/photos`, { body, as: userId }),
  completeUpload: (photoId: string, userId?: string) =>
    client.request<Photo>('POST', `/v1/photos/${id(photoId)}/complete`, { as: userId }),

  // Video: start -> PUT two posters -> ask for part addresses -> PUT parts -> complete.
  startVideo: (gatheringId: string, body: VideoStartRequest, userId?: string) =>
    client.request<VideoStart>('POST', `/v1/gatherings/${id(gatheringId)}/videos`, { body, as: userId }),
  getPartUrls: (photoId: string, partNumbers: number[], userId?: string) =>
    client.request<VideoPartUrls>('POST', `/v1/photos/${id(photoId)}/parts`, { body: { partNumbers }, as: userId }),
  listParts: (photoId: string, userId?: string) =>
    client.request<VideoUploadedParts>('GET', `/v1/photos/${id(photoId)}/parts`, { as: userId }),
  // The server joins the parts and copies the file before it answers: up to 1 GiB.
  completeVideo: (photoId: string, userId?: string) =>
    client.request<Photo>('POST', `/v1/photos/${id(photoId)}/complete`, {
      as: userId,
      timeoutMs: VIDEO_COMPLETE_TIMEOUT_MS,
    }),
  // Short-lived address a video is played from. Never log it.
  getPlaybackUrl: (photoId: string) =>
    client.request<OriginalUrl>('GET', `/v1/photos/${id(photoId)}/playback-url`),

  listPhotos: (
    gatheringId: string,
    query: { uploaderId?: string; sort?: PhotoSort; cursor?: string; limit?: number } = {},
  ) => client.request<PhotoPage>('GET', `/v1/gatherings/${id(gatheringId)}/photos${queryString(query)}`),
  // Short-lived address of the original file. Never log it.
  getOriginalUrl: (photoId: string) =>
    client.request<OriginalUrl>('GET', `/v1/photos/${id(photoId)}/original-url`),
  removePhoto: (photoId: string, userId?: string) =>
    client.request<void>('DELETE', `/v1/photos/${id(photoId)}`, { as: userId }),
  setHeart: (photoId: string, hearted: boolean) =>
    client.request<HeartState>(hearted ? 'PUT' : 'DELETE', `/v1/photos/${id(photoId)}/heart`),

  reportPhoto: (photoId: string, reason: string) =>
    client.request<void>('POST', '/v1/reports', { body: { photoId, reason } }),
  listBlocks: () => client.request<{ users: BlockedUser[] }>('GET', '/v1/blocks'),
  setBlocked: (userId: string, blocked: boolean) =>
    client.request<void>(blocked ? 'PUT' : 'DELETE', `/v1/blocks/${id(userId)}`),

  // The prices and numbers of each plan.
  getPlans: () => client.request<Plans>('GET', '/v1/plans'),
  // The caller's own payments, newest first.
  listMyPayments: (cursor?: string) =>
    client.request<PaymentPage>('GET', `/v1/me/payments${queryString({ cursor })}`),
  // Subscriptions the caller pays for, rooms they have left included.
  listMySubscriptions: () =>
    client.request<{ subscriptions: PaidSubscription[] }>('GET', '/v1/me/subscriptions'),
  cancelSubscription: (roomId: string) =>
    client.request<PaidSubscription>('POST', `/v1/rooms/${id(roomId)}/subscription/cancel`),
  changeEventDate: (roomId: string, eventDate: string) =>
    client.request<RoomDetail>('PUT', `/v1/rooms/${id(roomId)}/event-date`, { body: { eventDate } }),
};

// Plan changes and refunds without a payment, which only a server with the "local" profile
// has. There is no payment provider yet, so a production export has no way to do either: it is null
// there and the addresses are stripped from the bundle.
export const devPlans = __DEV__
  ? {
      activatePrepaid: (roomId: string, tier: PrepaidTier, eventDate: string) =>
        client.request<RoomDetail>('POST', `/v1/dev/rooms/${id(roomId)}/prepaid`, { body: { tier, eventDate } }),
      startSubscription: (roomId: string) =>
        client.request<RoomDetail>('POST', `/v1/dev/rooms/${id(roomId)}/subscription`),
      refund: (paymentId: string) => client.request<Payment>('POST', `/v1/dev/payments/${id(paymentId)}/refund`),
    }
  : null;
