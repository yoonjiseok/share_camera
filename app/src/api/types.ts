// App-facing names for the types generated from ../server/openapi.yaml.
// Do not hand-edit shapes here: change the server spec and run `npm run gen:api`.
import type { components } from './schema';

type Schemas = components['schemas'];

export type Session = Schemas['SessionResponse'];
export type KakaoRequest = Schemas['KakaoRequest'];
export type KakaoLoginResponse = Schemas['KakaoLoginResponse'];
export type KakaoLinkResponse = Schemas['KakaoLinkResponse'];
export type JoinRequest = Schemas['JoinRequest'];
export type JoinResponse = Schemas['JoinResponse'];
export type User = Schemas['User'];
export type Room = Schemas['Room'];
export type Member = Schemas['Member'];
export type RoomDetail = Schemas['RoomDetail'];
export type MemberPage = Schemas['MemberPage'];
export type MemberSort = 'joined' | 'photos';
export type KickResult = Schemas['KickResult'];
export type KickedParticipant = Schemas['KickedParticipant'];
export type UploaderCount = Schemas['UploaderCount'];
export type Gathering = Schemas['Gathering'];
export type GatheringDetail = Schemas['GatheringDetail'];
export type Invite = Schemas['Invite'];
export type InvitePreview = Schemas['InvitePreview'];
export type UpdateMeRequest = Schemas['UpdateMeRequest'];
export type Photo = Schemas['Photo'];
export type PhotoSource = Photo['source'];
export type PhotoPage = Schemas['PhotoList'];
export type PhotoSort = 'recent' | 'hearts';
export type UploadStartRequest = Schemas['StartUploadRequest'];
export type UploadStart = Schemas['UploadStart'];
export type VideoStartRequest = Schemas['StartVideoRequest'];
export type VideoStart = Schemas['VideoStart'];
export type VideoPartUrls = Schemas['VideoPartUrls'];
export type VideoUploadedParts = Schemas['VideoUploadedParts'];
export type VideoState = Schemas['VideoState'];
export type OriginalUrl = Schemas['OriginalUrl'];
export type HeartState = Schemas['HeartState'];
export type BlockedUser = Schemas['BlockedUser'];
export type Plan = Schemas['Plan'];
export type Plans = Schemas['Plans'];
export type PrepaidTier = Schemas['PrepaidTier'];
export type PrepaidState = Schemas['PrepaidState'];
export type SubscriptionState = Schemas['SubscriptionState'];
export type PaidSubscription = Schemas['PaidSubscription'];
export type Payment = Schemas['Payment'];
export type PaymentPage = Schemas['PaymentPage'];
export type ApiErrorCode = Schemas['Error']['code'];
