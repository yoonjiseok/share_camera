// App-facing names for the types generated from ../server/openapi.yaml.
// Do not hand-edit shapes here: change the server spec and run `npm run gen:api`.
import type { components } from './schema';

type Schemas = components['schemas'];

export type AuthProvider = Schemas['LoginRequest']['provider'];
export type User = Schemas['User'];
export type Room = Schemas['Room'];
export type Member = Schemas['Member'];
export type Gathering = Schemas['Gathering'];
export type RoomDetail = Schemas['RoomDetail'];
export type Invite = Schemas['Invite'];
export type InvitePreview = Schemas['InvitePreview'];
export type TokenPair = Schemas['TokenPair'];
export type LoginResponse = Schemas['LoginResponse'];
export type UpdateMeRequest = Schemas['UpdateMeRequest'];
export type ApiErrorCode = Schemas['Error']['code'];
