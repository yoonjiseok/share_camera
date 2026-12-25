import { tokenStore } from '../auth/tokenStore';
import { config } from '../config';
import { createApiClient } from './client';
import type {
  BlockedUser,
  DevicePlatform,
  Gathering,
  GatheringDetail,
  HeartState,
  Invite,
  InvitePreview,
  LoginRequest,
  LoginResponse,
  MySubscription,
  OriginalUrl,
  Photo,
  PhotoPage,
  PhotoSort,
  Room,
  RoomCoverage,
  RoomDetail,
  RoomNotifications,
  UpdateMeRequest,
  UploadStart,
  UploadStartRequest,
  User,
} from './types';

let sessionExpiredHandler: () => void = () => {};

export function setSessionExpiredHandler(handler: () => void) {
  sessionExpiredHandler = handler;
}

const client = createApiClient({
  baseUrl: config.apiBaseUrl,
  tokenStore,
  onSessionExpired: () => sessionExpiredHandler(),
});

const id = encodeURIComponent;

export const api = {
  // Credentials come from the provider's own login and must never be logged.
  login: (body: LoginRequest) => client.request<LoginResponse>('POST', '/v1/auth/login', { body, auth: false }),

  getMe: () => client.request<User>('GET', '/v1/me'),
  updateMe: (body: UpdateMeRequest) => client.request<User>('PATCH', '/v1/me', { body }),
  deleteMe: () => client.request<void>('DELETE', '/v1/me'),

  createRoom: (name: string) => client.request<Room>('POST', '/v1/rooms', { body: { name } }),
  listRooms: () => client.request<{ rooms: Room[] }>('GET', '/v1/rooms'),
  getRoom: (roomId: string) => client.request<RoomDetail>('GET', `/v1/rooms/${id(roomId)}`),
  renameRoom: (roomId: string, name: string) =>
    client.request<Room>('PATCH', `/v1/rooms/${id(roomId)}`, { body: { name } }),
  leaveRoom: (roomId: string) => client.request<void>('POST', `/v1/rooms/${id(roomId)}/leave`),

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
  getGathering: (gatheringId: string) =>
    client.request<GatheringDetail>('GET', `/v1/gatherings/${id(gatheringId)}`),

  // Upload: start -> PUT three files to the returned URLs -> complete.
  startUpload: (gatheringId: string, body: UploadStartRequest) =>
    client.request<UploadStart>('POST', `/v1/gatherings/${id(gatheringId)}/photos`, { body }),
  completeUpload: (photoId: string) =>
    client.request<Photo>('POST', `/v1/photos/${id(photoId)}/complete`),

  listPhotos: (
    gatheringId: string,
    query: { uploaderId?: string; sort?: PhotoSort; cursor?: string; limit?: number } = {},
  ) => {
    const params = Object.entries(query)
      .filter(([, value]) => value !== undefined)
      .map(([key, value]) => `${key}=${id(String(value))}`)
      .join('&');
    return client.request<PhotoPage>(
      'GET',
      `/v1/gatherings/${id(gatheringId)}/photos${params ? `?${params}` : ''}`,
    );
  },
  // Short-lived address of the original file. Never log it.
  getOriginalUrl: (photoId: string) =>
    client.request<OriginalUrl>('GET', `/v1/photos/${id(photoId)}/original-url`),
  removePhoto: (photoId: string) => client.request<void>('DELETE', `/v1/photos/${id(photoId)}`),
  setHeart: (photoId: string, hearted: boolean) =>
    client.request<HeartState>(hearted ? 'PUT' : 'DELETE', `/v1/photos/${id(photoId)}/heart`),

  reportPhoto: (photoId: string, reason: string) =>
    client.request<void>('POST', '/v1/reports', { body: { photoId, reason } }),
  listBlocks: () => client.request<{ users: BlockedUser[] }>('GET', '/v1/blocks'),
  setBlocked: (userId: string, blocked: boolean) =>
    client.request<void>(blocked ? 'PUT' : 'DELETE', `/v1/blocks/${id(userId)}`),

  updateRoomNotifications: (roomId: string, changes: Partial<RoomNotifications>) =>
    client.request<RoomNotifications>('PATCH', `/v1/rooms/${id(roomId)}/notifications`, {
      body: changes,
    }),
  // The caller's own subscription. One subscription covers every room the person is in.
  getMySubscription: () => client.request<MySubscription>('GET', '/v1/me/subscription'),
  // Whether a current member's subscription covers this room, and who that is.
  getRoomCoverage: (roomId: string) =>
    client.request<RoomCoverage>('GET', `/v1/rooms/${id(roomId)}/subscription`),
  // Browser preview only: exists on a server started with the "local" profile.
  devSetMySubscription: (active: boolean) =>
    client.request<unknown>('POST', '/v1/dev/me/subscription', { body: { active } }),

  registerDevice: (platform: DevicePlatform, pushToken: string) =>
    client.request<void>('POST', '/v1/devices', { body: { platform, pushToken } }),
  unregisterDevice: (pushToken: string) =>
    client.request<void>('DELETE', '/v1/devices', { body: { pushToken } }),
};
