import { tokenStore } from '../auth/tokenStore';
import { config } from '../config';
import { createApiClient } from './client';
import type {
  AuthProvider,
  Gathering,
  Invite,
  InvitePreview,
  LoginResponse,
  Room,
  RoomDetail,
  UpdateMeRequest,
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
  login: (provider: AuthProvider, token: string) =>
    client.request<LoginResponse>('POST', '/v1/auth/login', { body: { provider, token }, auth: false }),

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
};
