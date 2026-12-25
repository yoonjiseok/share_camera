// App-facing names for the types generated from ../server/openapi.yaml.
// Do not hand-edit shapes here: change the server spec and run `npm run gen:api`.
import type { components } from './schema';

type Schemas = components['schemas'];

export type AuthProvider = Schemas['LoginRequest']['provider'];
export type LoginRequest = Schemas['LoginRequest'];
export type User = Schemas['User'];
export type Room = Schemas['Room'];
export type Member = Schemas['Member'];
export type RoomDetail = Schemas['RoomDetail'];
export type RoomNotifications = Schemas['RoomNotifications'];
export type Gathering = Schemas['Gathering'];
export type GatheringDetail = Schemas['GatheringDetail'];
export type Invite = Schemas['Invite'];
export type InvitePreview = Schemas['InvitePreview'];
export type TokenPair = Schemas['TokenPair'];
export type LoginResponse = Schemas['LoginResponse'];
export type UpdateMeRequest = Schemas['UpdateMeRequest'];
export type DevicePlatform = Schemas['RegisterDeviceRequest']['platform'];
export type Photo = Schemas['Photo'];
export type PhotoSource = Photo['source'];
export type PhotoPage = Schemas['PhotoList'];
export type PhotoSort = 'recent' | 'hearts';
export type UploadStartRequest = Schemas['StartUploadRequest'];
export type UploadStart = Schemas['UploadStart'];
export type OriginalUrl = Schemas['OriginalUrl'];
export type HeartState = Schemas['HeartState'];
export type BlockedUser = Schemas['BlockedUser'];
export type MySubscription = Schemas['MySubscription'];
export type RoomCoverage = Schemas['RoomCoverage'];
export type ApiErrorCode = Schemas['Error']['code'];
