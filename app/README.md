# sharecamera web

The website, built with Expo's web export (React, react-native-web, Expo Router). The binding spec
is `../CLAUDE.md`. There is no native app.

Built: joining from a link without a login, Kakao web login and linking (to create a room, or to
come back on another device), the optional 6-digit password, rooms, invite link + QR, gatherings, "사진 찍기" / "사진 고르기",
upload queue, album (filter, sort, viewer, hearts, remove), saving originals, limit / lock /
deletion banners, report and block, and the three kinds of room (free, prepaid event,
subscription). No payment provider is connected, so there is no checkout and no price.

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

- Every number shown comes from `GET /v1/plans`; `src/plan/wording.ts` only words it.
- `src/app/new-room.tsx` asks for a name and a kind. The room is always created free, then the
  plan step (`src/app/rooms/[roomId]/plan.tsx`) applies the other kind. Only the creator can.
- Changing a plan without payment uses the `/v1/dev` endpoints (`devPlans` in `src/api/index.ts`),
  which only a server with the `local` profile has. It exists in development builds only
  (`__DEV__`: `npm start`, or `expo export --dev`). In a production export the button is disabled
  ("결제 준비 중이에요") and the `/v1/dev` addresses are not in the bundle. Check after a build:
  `grep -r "/v1/dev" dist` prints nothing.
- A prepaid room's room screen is its event album (`src/album/AlbumView.tsx`). Before / during /
  after the upload period and the D-day are worked out in Korean dates (`src/plan/dates.ts`);
  this is display only, the server decides what it accepts.
- To see the stages locally, move the event with
  `PUT /v1/dev/rooms/{id}/prepaid/event-date`; end a subscription with
  `POST /v1/dev/rooms/{id}/subscription/expire`.
- Big rooms: the photo grid is virtualized and paged (60 a page), rooms with more than 8 members
  get a searchable member picker instead of chips. The member list itself is not paged by the
  API.

## Session

- People join from `{site}/i/{code}` with a nickname, a colour and the 14+ confirmation.
- The access token lives in memory only. What survives a reload is the `HttpOnly` cookie
  `refresh_token`; on load and on a 401 the page calls `POST /v1/auth/refresh`
  (`credentials: 'include'`, `X-Requested-With`). Parallel requests share one refresh, and a
  refused refresh is tried once more (two tabs can refresh at the same moment).
  All of it is in `src/api/client.ts`.
- The site and the API should share one domain. On separate origins the server must list the
  page's origin in `CORS_ALLOWED_ORIGINS`, and both must be same-site for the cookie to be sent.
- Logging out without a password or a linked Kakao account loses the participant for good.
- The optional 6-digit password (`src/auth/pin.ts`) brings a participant back on another device:
  "전에 참여했어요" on the invite screen. It is sent only in request bodies and never stored.
  The server locks a participant after 5 wrong tries and limits tries per client address.

## Kakao

Web authorization-code flow (`src/auth/kakao.ts`). Register `{site}/auth/kakao` as the redirect
URI in the Kakao console. A random `state` is kept in `sessionStorage` and checked on return.
With a session the code links Kakao to the current participant (`POST /v1/me/kakao`, merging if
that account already has one); without, it logs in (`POST /v1/auth/kakao`). A login started
from an invite link keeps the invite code next to the `state` and ends joined to that room.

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
  through it before it is hashed or queued. `exifGps.ts` wipes the data in place (same size, no
  re-encoding) and refuses what it cannot be sure about. Accepted: JPEG, HEIC/HEIF, PNG, WebP.
- Tests use small files written by Apple's ImageIO (`src/importing/__fixtures__/`) and synthetic
  data. They are not photos from real phones.

## Upload queue

`src/upload/queue.ts` (logic, unit-tested), `store.ts` (IndexedDB), `platform.ts` (hash, transfer,
Web Locks), `thumbnails.ts` (two JPEG copies, one photo at a time).

- Items and files survive a reload or a closed tab; sending resumes when the site is opened again.
- Failures are retried with a growing delay (2 s doubling, up to 5 min); coming back online or to
  the page retries at once.
- A photo whose upload window is over, that an event room refuses (upload period, photo caps;
  with the server's sentence), or that the browser cannot decode (HEIC outside Safari), is
  dropped with a message naming it.

## Saving originals

One photo is a download. Several go to the share sheet on phones that can share files (20 per
tap), otherwise into ZIP files (`client-zip`, at most 200 photos / 300 MB each).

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
