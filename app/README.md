# sharecamera web

The website, built with Expo's web export (React, react-native-web, Expo Router). The binding spec
is `../CLAUDE.md`. There is no native app.

Built: joining from a link without a login, Kakao web login and linking (to create a room, or to
come back on another device), rooms, invite link + QR, gatherings, "사진 찍기" / "사진 고르기",
rapid shooting (one photo after another), upload queue, video upload (prepaid rooms), album (filter,
sort, viewer, hearts, remove), saving originals and "전체 저장" for a whole gathering, limit / lock /
deletion banners, report and block, the room creator's moderation tools and room deletion, and the
three kinds of room (free, prepaid event, subscription), their prices, the payer's payment list and
refunds. No payment provider is connected, so there is no checkout.

## Setup

```sh
npm install
npm start            # dev server: http://localhost:8081, against a server with the "local" profile
npm run build        # static files in dist/
```

The host must answer every path (`/i/{code}`, `/rooms/…`) with `index.html`. Uploads need a secure
context (https, or localhost): hashing uses `crypto.subtle`. Storage needs CORS for the site's
origin (PUT and GET).

## Environment variables

Read at build time. Never commit real values.

| Variable | Used for | Default |
| --- | --- | --- |
| `EXPO_PUBLIC_API_BASE_URL` | Server base URL, without a trailing slash | `http://localhost:8080` |
| `EXPO_PUBLIC_KAKAO_CLIENT_ID` | REST API key of the Kakao app; the server's `KAKAO_CLIENT_ID` must be the same app | unset (see below) |
| `EXPO_PUBLIC_SUPPORT_CONTACT` | Operator contact shown in settings | `<SUPPORT_CONTACT>` placeholder |
| `EXPO_PUBLIC_PRIVACY_URL` | Privacy policy address (`http(s)://…`) | unset (no link) |
| `EXPO_PUBLIC_TERMS_URL` | Terms of service address | unset (no link) |

Title, meta tags and `lang` are in `public/index.html`.

## Room plans

- Every number and price shown comes from `GET /v1/plans`; `src/plan/wording.ts` and
  `src/plan/payments.ts` only word them.
- "결제 내역" (`src/app/payments.tsx`, from settings when Kakao is linked and from the creator's
  plan screen) lists the caller's own payments (`GET /v1/me/payments`). The server says whether
  each can be refunded. "환불 요청" confirms what happens to the room and then calls the dev
  endpoint; in a production export it is disabled like payment. The two sentences about refunds
  are a summary, not the refund policy (not written yet).
  A payment that opened locked photos cannot be refunded (`PHOTOS_UNLOCKED`), and a refund locks
  nothing: the confirm sheet and the summary say so.
- `src/app/new-room.tsx` asks for a name and a kind. The room is always created free, then the
  plan step (`src/app/rooms/[roomId]/plan.tsx`) applies the other kind. Only the creator can.
- Changing a plan without payment (and refunding) uses the `/v1/dev` endpoints (`devPlans` in `src/api/index.ts`),
  which only a server with the `local` profile has. It exists in development builds only
  (`__DEV__`: `npm start`, or `expo export --dev`). In a production export the button is disabled
  ("결제 준비 중이에요") and the `/v1/dev` addresses are not in the bundle. Check after a build:
  `grep -r "/v1/dev" dist` prints nothing.
- A free room starts one gathering a day: `RoomDetail.gatheringStartBlock` greys "모임 시작하기"
  with one line (`src/gathering/StartGathering.tsx`), on the room screen.
- The creator can move the event date only until the first photo is uploaded
  (`prepaid.canChangeEventDate`); afterwards the event header says why it is fixed.
- The room screen (`src/app/rooms/[roomId]/index.tsx`) has two tabs, "사진" and "QR 초대"
  (`?tab=qr`; `/rooms/{id}/invite` redirects there). The photos tab is `src/album/AlbumView.tsx`
  showing the open gathering, or a prepaid room's event album; without either it is the start
  block and the past gatherings.
- An event room's stage (before / during / after the upload period) and D-day are worked out in
  Korean dates (`src/plan/dates.ts`); this is display only, the server decides what it accepts.
- To see the stages locally, move the event with
  `PUT /v1/dev/rooms/{id}/prepaid/event-date`; end a subscription with
  `POST /v1/dev/rooms/{id}/subscription/expire`.
- Big rooms: the photo grid is virtualized and paged (60 a page), rooms with more than 8 members
  get a searchable member picker instead of chips.

## Nicknames

- Two current members of a room cannot share a nickname; the server decides (409 `NICKNAME_TAKEN`)
  and there is no lookup before joining. `src/auth/nickname.ts` cleans what is typed the way the
  server stores it.
- Join screen, onboarding and settings show the refusal under the nickname field
  (`src/ui/NicknameField.tsx`, which takes the focus); what else was typed stays.
- Someone with a session whose name is taken in the room gets a step of its own
  (`src/ui/SameName.tsx`): `PATCH /v1/me`, then accept again. The name changes in every room.
- The album marks the room's creator next to the name (viewer caption, filter chips, "친구 고르기"),
  as its own element, so that a nickname cannot pose as the mark.

## Members and moderation

- `RoomDetail` carries `memberCount` and `memberPreview` (the first 8). Lists (the "QR 초대" tab,
  "친구 고르기", "참여자") page through `GET /v1/rooms/{id}/members` (`src/room/useMembers.ts`);
  search is debounced and the list is never polled. Uploader names in the album come from the
  gathering's `uploaderCounts`.
- "참여자" (`src/app/rooms/[roomId]/members.tsx`, from "방 설정" and the "QR 초대" tab) is
  read-only except for the room's creator, who can take out all of a person's photos, kick
  ("내보내기", optionally with the photos) and undo a kick. The creator can also remove other
  people's photos from the viewer ("이 사진 빼기") and in the album's selection mode (200 a call,
  `src/room/remove.ts`). Every removal is confirmed; none can be undone.
- While the invite link is older than a kick (`inviteLinkPredatesKick`), the room and
  member screens suggest making a new one.
- A screen of a room answered with 403 `FORBIDDEN` (kicked, or left) shows "이 방에서 나오게 됐어요"
  (`src/room/RoomClosed.tsx`) and drops the room's caches. Waiting uploads to it stop: a chosen
  photo is dropped with a message, a photo just taken stays so that it can be saved to the phone.
- Joining without a session first asks the server for one (`src/invite/enter.ts`): `join` always
  creates a new participant, which would let a kicked person back in. The invite preview does
  not say who is kicked, so that person learns it on pressing "방에 들어가기".

## Session

- People join from `{site}/i/{code}`. Without a session the screen offers Kakao first; "로그인 없이
  들어가기" warns once that the record cannot be found again, then asks for a nickname, a colour
  and the 14+ confirmation.
- The access token lives in memory only. What survives a reload is the `HttpOnly` cookie
  `refresh_token`; on load and on a 401 the page calls `POST /v1/auth/refresh`
  (`credentials: 'include'`, `X-Requested-With`). Parallel requests share one refresh, and a
  refused refresh is tried once more (two tabs can refresh at the same moment).
  All of it is in `src/api/client.ts`.
- The site and the API should share one domain. On separate origins the server must list the
  page's origin in `CORS_ALLOWED_ORIGINS`, and both must be same-site for the cookie to be sent.
- Logging out without a linked Kakao account loses the participant for good.

Linking Kakao (or a merge) signs out the participant's other browsers: the server refuses their
access token at once, and on their next request they show the start screen.

In a prepaid room only the creator is offered "새 링크 만들기" and renaming.

## Kakao

Web authorization-code flow (`src/auth/kakao.ts`). Register `{site}/auth/kakao` as the redirect
URI in the Kakao console. A random `state` is kept in `sessionStorage` and checked on return.
With a session the code links Kakao to the current participant (`POST /v1/me/kakao`, merging if
that account already has one); without, it logs in (`POST /v1/auth/kakao`). A login started
from an invite link keeps the invite code next to the `state` and returns to that invite screen
(`src/invite/kakaoReturn.ts`), which accepts it, after the profile form if the participant is
new. A cancelled or failed login is explained there too.

Without `EXPO_PUBLIC_KAKAO_CLIENT_ID`, a development build (`npm start`) asks for any name and
sends the code `dev:{name}`, which only a server with the `local` profile accepts. A production
export shows that Kakao login is not available.

## Local preview

Start database, storage and server as in `../server/README.md` ("Local preview"), then
`npm start` and open `http://localhost:8081`. Open the page and the API under the same host name
(`localhost` with `localhost`), or the cookie is not sent. To try two people, use two browser
profiles or a private window: tabs of one profile share the session.

## Adding photos

- `src/importing/pickFiles.ts` opens the phone's camera or photo library through a file input.
- `src/importing/stripLocation.ts` is the only place that removes location, and every file goes
  through it before it is hashed or queued. `exifGps.ts` (EXIF GPS) and `textLocation.ts` (XMP
  and IPTC place fields) wipe the data in place (same size, no re-encoding) and refuse what they
  cannot be sure about, including compressed or encoded metadata. Accepted: JPEG, HEIC/HEIF,
  PNG, WebP.
- Tests use small files written by Apple's ImageIO (`src/importing/__fixtures__/`) and synthetic
  data. They are not photos from real phones.

## Upload queue

`src/upload/queue.ts` (logic, unit-tested), `store.ts` (IndexedDB), `platform.ts` (hash, transfer,
Web Locks), `thumbnails.ts` (two JPEG copies, one photo at a time).

- Items and files survive a reload or a closed tab; sending resumes when the site is opened again.
- Maximums: original 50 MB, thumbnail 1 MB, preview 5 MB (`src/constants.ts`, mirroring the
  server). A larger photo is refused before it is read or queued; a copy over its maximum is
  encoded again at lower quality, then smaller. The original is never changed.
- Upload start declares the size and type of all three files. They are stored with the item, so a
  resumed upload declares the same, and each PUT sends that type: storage refuses anything else
  (403, retried like any failed transfer). Items saved without sizes read them from their blobs.
- 400 on completion (a stored file differs, the server removed the photo): the photo starts over
  with new copies, twice at most, then stays as failed.
- 429 (too many unfinished uploads): no try is counted and no new upload is started for 15 s,
  doubling up to 5 min.
- Failures are retried with a growing delay (2 s doubling, up to 5 min); coming back online or to
  the page retries at once. There is no limit on tries: only a photo that trying again cannot help
  stops, as failed or dropped (see below).
- A chosen photo whose upload window is over (any kind of room), that an event room refuses
  (upload period, photo caps), both with the server's sentence, whose room no longer counts the
  participant as a member, or that the browser cannot decode (HEIC outside Safari,
  after 3 tries), is dropped with a message naming it. A photo from "사진 찍기" may exist
  nowhere else: it stays as a failed item, can be saved to the phone, and is deleted only after
  a confirmation.
- Items of a participant who is no longer signed in here are offered once (save / delete).
- The browser is asked to keep the storage, which it may refuse; Safari can still clear a site
  not visited for seven days, so resuming is not guaranteed.

## Saving originals

Phones that can share files get the share sheet, one tap per batch of at most 10 files / 50 MB
(Chrome on Android refuses more); if sharing fails, the rest goes into ZIP files. Elsewhere one
photo is a download and several are ZIP files (`client-zip`, at most 50 photos / 100 MB each).

## Not verified on a phone

Camera capture and the photo picker in iOS Safari and Android Chrome (original or converted file,
HEIC), the share sheet, the KakaoTalk in-app browser, IndexedDB limits, memory with many large
photos, safe-area insets.

## Scripts

| Command | What it does |
| --- | --- |
| `npm run typecheck` | `tsc --noEmit` |
| `npm run lint` | ESLint (expo config) |
| `npm test` | Jest unit tests |
| `npm run gen:api` | Generates `src/api/schema.d.ts` from `../server/openapi.yaml` |
