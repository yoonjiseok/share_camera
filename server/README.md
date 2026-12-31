# server

Spring Boot API for the photo-gathering website (temporary name `sharecamera`).
The binding spec is `../CLAUDE.md`. The API contract is `openapi.yaml`; the web page generates its types from it.

Scope: participants without login (guests), Kakao web login and
linking (with merging), rooms, invite links, gatherings, photo and video upload flow and album, hearts, taking out photos, the room creator's moderation, reports and
blocks, room plans (free, prepaid, subscription) with their limits and member caps, rate
limits, disconnecting Kakao on withdrawal, payment records and refunds, and the scheduled jobs. No
payment provider is connected yet (see "Room plans" and "Payments and refunds").

Photo files never pass through this server. The browser uploads to and downloads from the storage
with short-lived presigned URLs; the server keeps the information and decides who may see what.
The server serves no web pages: `{INVITE_BASE_URL}/i/{code}` and the other pages are the web
build, served on the same domain by the reverse proxy.

## Requirements

- Java 21 (the Gradle wrapper downloads Gradle itself)
- PostgreSQL 16
- An S3-compatible storage: Cloudflare R2 in production, MinIO for tests and the local preview
- Docker, for the tests (Testcontainers starts a real PostgreSQL and a real MinIO) and the local preview

## Environment variables

No secret lives in the repository. Set these in the environment (or a secret store) before starting.

| Variable | Meaning | Example placeholder |
| --- | --- | --- |
| `DB_URL` | JDBC URL of the PostgreSQL database | `jdbc:postgresql://<DB_HOST>:5432/<DB_NAME>` |
| `DB_USERNAME` | Database user | `<DB_USERNAME>` |
| `DB_PASSWORD` | Database password | `<DB_PASSWORD>` |
| `JWT_SECRET` | Signing secret for the server's access tokens (HS256). At least 32 bytes | `<JWT_SECRET>` |
| `KAKAO_CLIENT_ID` | REST API key of the Kakao app (web authorization-code login) | `<KAKAO_REST_API_KEY>` |
| `KAKAO_CLIENT_SECRET` | Optional. Client secret, only when it is switched on in the Kakao console | `<KAKAO_CLIENT_SECRET>` |
| `INVITE_BASE_URL` | https base of invite links; a link is `{INVITE_BASE_URL}/i/{code}` | `https://<INVITE_HOST>` |
| `PORT` | HTTP port (optional, default 8080) | `8080` |
| `DB_POOL_SIZE` | Optional. Database connection pool size (default 10) | `10` |
| `STORAGE_ENDPOINT` | S3 API endpoint of the photo storage (Cloudflare R2) | `https://<R2_ACCOUNT_ID>.r2.cloudflarestorage.com` |
| `STORAGE_BUCKET` | Bucket for photo files. Must stay private (no public access) | `<BUCKET_NAME>` |
| `STORAGE_ACCESS_KEY_ID` | Access key id of an R2 API token limited to that bucket (object read & write) | `<STORAGE_ACCESS_KEY_ID>` |
| `STORAGE_SECRET_ACCESS_KEY` | Secret of that token | `<STORAGE_SECRET_ACCESS_KEY>` |
| `STORAGE_REGION` | Signing region (optional, default `auto`, which is what R2 expects) | `auto` |
| `STORAGE_PUBLIC_ENDPOINT` | Optional. Host put into presigned URLs when clients reach the storage under another address than the server does. Only the local preview needs it | `http://localhost:9000` |
| `CORS_ALLOWED_ORIGINS` | Optional. Comma-separated origins, other than the API's own, that may call with the cookie. Leave unset when the web page is on the same domain. If set on a deployed server behind a TLS proxy, include the site's own origin too | `https://<OTHER_WEB_HOST>` |
| `OPERATOR_WEBHOOK_URL` | Optional. Incoming-webhook URL that receives `{"text": "..."}` for every photo report, for a provider disconnect that was given up and for the alerts under "Operations". Unset = nobody is told (one warning at startup) | `https://<OPERATOR_WEBHOOK_HOST>/<PATH>` |
| `ADMIN_TOKEN` | Optional. Switches on the operator API (see "Operator API"); at least 32 characters, else it stays off. Generate with `openssl rand -hex 32` and keep it only in the server's env file | `<ADMIN_TOKEN>` |
| `KAKAO_ADMIN_KEY` | Optional. Kakao app admin key, used to unlink a withdrawing user from the Kakao app. Unset = no Kakao unlink | `<KAKAO_ADMIN_KEY>` |
| `DB_STATEMENT_TIMEOUT` / `DB_LOCK_TIMEOUT` | Optional. Longest statement / lock wait of the server's database connections (defaults `30s` / `10s`) | `30s` |
| `DB_EXPORT_ENABLED` | Optional, default `false`. `true` switches the daily database export on (beta only) | `false` |

The server never logs login identifiers, Kakao codes, refresh tokens or presigned URLs.

Without the `local` or `test` profile the server does not start when `JWT_SECRET`, `KAKAO_CLIENT_ID`,
`INVITE_BASE_URL`, `STORAGE_ENDPOINT`, `STORAGE_BUCKET`, `STORAGE_ACCESS_KEY_ID` or
`STORAGE_SECRET_ACCESS_KEY` is missing; the error names the variables.

### Outside services

- **Cloudflare R2**: keep the bucket private. Browsers upload and download directly, so the bucket
  needs a CORS rule allowing `GET`, `PUT` and `HEAD` from the site's origin only.
- **Kakao**: register the web redirect URI in the Kakao console. Login: the page sends the authorization
  `code` and `redirectUri`; the server exchanges them at `POST https://kauth.kakao.com/oauth/token` and reads
  the user id at `GET https://kapi.kakao.com/v1/user/access_token_info`. Withdrawal:
  `POST https://kapi.kakao.com/v1/user/unlink` with `Authorization: KakaoAK <admin key>`.
- A Kakao unlink that fails does not fail the withdrawal. It is queued in `provider_unlinks` and retried
  every hour; after 7 days it is given up: the stored id is erased, an error is logged and the operator
  webhook is told.
- **Payment provider**: none chosen, none connected.

## Room plans

A room is `free`, `prepaid` or `subscription` (`rooms.plan`); the rules are in `CLAUDE.md` "요금제 규칙".
Every change of a plan is a method of `plan.RoomPlanService`:

| Method | Change |
| --- | --- |
| `activatePrepaid(payer, room, tier, eventDate)` | free → prepaid. Closes an open gathering (it takes uploads for the ordinary window after its end), opens the event gathering, unlocks locked photos, sets the upload window and keep-until, extends usable invite links to the end of the window |
| `startSubscription(payer, room, periodEnd)` | free → subscription. Unlocks locked photos, clears the previous end |
| `renewSubscription(room, periodEnd)` | moves the period end forward; `false` when nothing is in force |
| `requestCancel(user, room)` | payer only; stays in force until the period end (`POST /v1/rooms/{roomId}/subscription/cancel`) |
| `expireEndedSubscriptions()` | subscription → free once the period plus the slack is over; starts the grace |
| `changeEventDate(creator, room, eventDate)` | prepaid, while no photo of the event was completed (`PUT /v1/rooms/{roomId}/event-date`) |

**Event date.** It is fixed once a row in the event gathering has `uploaded_at` (ready, or taken out since);
pending uploads, and pending ones taken out, do not count. It is checked under the room row lock, which upload
completion holds too, so a completion and a date change cannot both win.

**Free rooms start one gathering per Korean day** (`gathering.GatheringStarts`, asked under the room lock).
Every gathering whose `started_at` falls on that Asia/Seoul date counts, also one started while the room was
subscribed. `RoomDetail` says so in advance (`canStartGathering`, `gatheringStartBlock`, `nextGatheringStartAt`).

A prepaid room cannot change its tier, up or down: paying again answers 409 `PLAN_CHANGE_NOT_ALLOWED`. It
becomes free again only through a refund. **Do not put these methods on an endpoint**; they are reached
through `payment.PaymentService`.

No new gathering is `limit_exempt`, a room's first one included; gatherings opened with the exemption keep it.

## Payments and refunds

Table `payments` (`V12`, `V13`): one row per prepaid purchase or subscription period, with
`unlocked_photo_count`, the locked photos it opened. Prices are settings
(`app.price.*`) and `GET /v1/plans` (public) shows them.

**The seam for the payment provider** (not chosen) is `payment.PaymentService`:

- `apply(VerifiedPayment, now)`: call only after asking the provider itself for status and amount. It refuses
  an amount other than the configured price (409 `PAYMENT_AMOUNT_MISMATCH`), is applied once per
  `provider_payment_id`, and records the row and changes the room in one transaction. `purchase` is
  `PREPAID`, `SUBSCRIPTION_START` or `SUBSCRIPTION_RENEWAL` (refused after a cancellation or expiry).
  **When it throws, nothing was recorded: the charge has to be cancelled at the provider.**
- `refund(paymentId, now)`: decides (`RefundPolicy`) and applies under the locks user row, room row,
  gathering rows. Safe to call twice. 409 `REFUND_NOT_ALLOWED` otherwise. An integration has to settle how
  this and the provider's cancellation stay together (cancel first, and a photo may arrive in between).

A full refund only, and only before use: prepaid while no photo was ever completed in the event gathering
(taken out ones count); a subscription period within 7 days of paying, with no photo completed and no
gathering started in the room since. In both, nobody but the payer may have come into the room since paying
(joined or rejoined, `room_members.joined_at` / `rejoined_at`, even if they left again). A payment that opened at least one locked photo counts as used and is never refunded
(`PHOTOS_UNLOCKED`); the number is what the unlocking changed, in the payment's own transaction.
Only the latest period of the subscription in force. A refund makes the room free at once (event
gathering closed and made an ordinary one, so a later purchase opens its own; subscription expired) and gives
invite links their free expiry again. It sets `coverage_ended_at`, so that the free retention waits the 30-day
grace, only when a renewal is refunded and an earlier period of that subscription stays paid. The first refund
a room ever has also sets `rooms.refund_grace_until` (7 days), during which the free retention leaves its
photos; later refunds give none, so without the 30-day grace the next daily job removes what is already past
the free retention. A refund deletes and locks nothing; the free limit applies to new uploads.

The payer sees `payment` on `GET /v1/rooms/{roomId}` and `GET /v1/me/payments`; nobody else does. Rows of a
withdrawn participant keep amounts and the provider's payment id; nothing else in them points to the person
beyond the user id.

## Nicknames

`CLAUDE.md` "닉네임": one per participant, and two current members of a room may not share it. Equal means
equal in NFC, trimmed, with runs of Unicode spaces as one, ignoring case (`user.Nicknames`); the stored form is
trimmed and collapsed, existing rows are not rewritten. Refusals are 409 `NICKNAME_TAKEN`.

| Way | Checked against | Locks |
| --- | --- | --- |
| join, accept (entering only, after the member cap) | the room's current members | user row `FOR SHARE`, room row `FOR UPDATE` |
| `PATCH /v1/me` with a name that is not equal to the current one | current members of every room the caller is in | user row `FOR NO KEY UPDATE`, then those room rows by id `FOR NO KEY UPDATE` |
| Kakao login, Kakao link / merge, already a member | not checked | |

A merge can put two equal names into one room, and duplicates from before stay. No endpoint tells whether a
name is taken before joining: it would let anyone with a link list the members. Lookalike letters and
invisible characters (zero-width space and the like) are not folded.

## Room moderation

The room's creator, while a member, in every plan (`CLAUDE.md` "방 관리"; code in `moderation`).

- **Photos**: `DELETE /v1/photos/{photoId}` (one), `POST /v1/rooms/{roomId}/photos/remove` (a list, all or
  nothing), `POST /v1/rooms/{roomId}/members/{userId}/photos/remove` (all of one person, in batches, safe to
  repeat). All go through `PhotoRemover`, like an uploader's own removal, and record `photos.removed_by`.
- **Kick**: `POST` / `DELETE /v1/rooms/{roomId}/members/{userId}/kick`, list `GET /v1/rooms/{roomId}/kicked`.
  A kick sets `room_members.left_at` and `kicked_at`, so every member check refuses the person at once.
  Joining again answers 403 `KICKED_FROM_ROOM`; a Kakao merge keeps the kick, except in a room the account
  created. Sessions are not revoked.
- A kicked person can come back under a new nickname with a link they still have. The creator makes a new
  link; `inviteLinkPredatesKick` says when to suggest it.
- A creator who left the room cannot moderate until they join again. After the creator withdrew, nobody can
  moderate the room: ownership is not transferred.
- **Member list**: `RoomDetail.memberPreview` holds the first 8 members; `GET /v1/rooms/{roomId}/members`
  pages through all of them (search, sort by join time or photo count).
- Locks: user rows, then the room row (`FOR NO KEY UPDATE`), then gathering rows. Upload completion checks
  membership again under the room lock; upload start holds the membership row.

## Deleting a room

`DELETE /v1/rooms/{roomId}`, by the creator while a member (`room.RoomDeletionService`). Refused with 409
`SUBSCRIPTION_ACTIVE` while a subscription is in force. It cannot be undone.

1. One transaction under the room lock (`FOR UPDATE`, which also waits for uploads being started): sets
   `rooms.deleted_at` and revokes the invites. From here nobody reaches anything in the room.
2. A batch per transaction (`app.moderation.removal-batch-size`): `PhotoRemover.removeOfDeletedRoom` takes out
   every photo and video, pending ones included, and queues the files; then the gatherings are closed.

What a crash leaves of step 2 is finished by calling again or by `RoomDeletionJob`. Members of then get 410
`ROOM_DELETED`; others are answered as non-members. Memberships, hearts, reports and payments stay. Deleting
refunds nothing; `PaymentService.refund` still judges such a payment by `RefundPolicy` as for any room.

## Uploads

- An upload address is made only for a staging key (`uploads/...`) and is signed for the declared
  `Content-Type` and length. Allowed: JPEG, HEIC/HEIF, PNG, WebP originals; JPEG or WebP copies.
- Completion checks the three files (size and type), copies them inside the bucket to new keys
  (`photos/...`) that never had an upload address, and only then makes the photo ready. A PUT with
  an old address afterwards only writes a staging file.
- Staging files are queued for deletion with `due_at` one upload-URL lifetime ahead. Copies are
  queued before they are made and unqueued when a photo takes them, so none is left behind.
- Cost: three copy operations and, for about two hours, double storage per photo.

## Video upload

Prepaid rooms only. A video is a row of `photos` (`media_type = 'video'`, `V17`); album, hearts, removal,
reports and downloading are the photo's own. Nothing is converted: the original is stored and played as is.
Exact requests and error codes are in `openapi.yaml`.

Client call sequence:

1. Prepare: remove location data from the video file (the server cannot; CLAUDE.md "개인정보와 보안 규칙"),
   make the two poster images, read duration and size, compute `contentHash` (size + head and tail).
2. `POST /v1/gatherings/{gatheringId}/videos` with the declared values. The answer has `photo.id` and
   `upload` (`partSize`, `partCount`, `assembled`, `thumbUrl`, `previewUrl`); `upload: null` = already done.
3. PUT both posters to `thumbUrl` / `previewUrl` (exact `Content-Type` and length).
4. `POST /v1/photos/{photoId}/parts` `{"partNumbers": [1, 2, 3]}` (at most 50), then PUT bytes
   `(n-1)*partSize .. min(n*partSize, byteSize)` of the file to each address. Ask for a few at a time: an
   address lives one hour. The page does not need to read the `ETag` headers.
5. `POST /v1/photos/{photoId}/complete`. `UPLOAD_INCOMPLETE` = something is missing; resume and call again.
6. Playback: `GET /v1/photos/{photoId}/playback-url` (1 hour, range requests). Download:
   `GET /v1/photos/{photoId}/original-url` (5 minutes to start the download).

Resuming (page closed, connection lost):

1. Call step 2 again with the same `contentHash`, `byteSize` and `mimeType`: same video, new poster addresses.
2. `GET /v1/photos/{photoId}/parts`. With `assembled: true` go to step 3 and 5 above. Otherwise send every
   number from 1 to `partCount` that is not listed (step 4). `UPLOAD_RESTART_REQUIRED` = call step 2 again.

Server side:

- The multipart upload is made on the staging key. Completion lists the parts, checks every number and
  length, joins them, checks size and type, copies to `photos/...` and decides the caps under the room lock.
- An unfinished upload that is given up (7-day pending purge, removal, kick, leaving the room, withdrawal, refusal) is queued
  in `storage_deletions` with its `upload_id`; the hourly job aborts it and retries until it succeeds. A new
  upload is queued the moment it is made and unqueued when a row holds it; one that no row took is only
  aborted, the object at its key is left alone (it may be another upload's file).
- Caps count unfinished uploads at start, only ready videos at completion. Towards the room's bytes only
  unfinished videos of current members, started within `pending-counted-for`, count.
- One completion of a video runs at a time; another one meanwhile answers 429 `RATE_LIMITED`. They are apart from the photo caps;
  album and gathering counts include videos.

To check on the real Cloudflare R2 (tests use MinIO): the bucket CORS rule for part `PUT`s; that a signed
`UploadPart` address refuses another length; `CopyObject` of a 1 GiB file within the server's storage client
timeout and the reverse proxy's request timeout; R2's own lifecycle rule that aborts incomplete multipart
uploads (7 days by default, do not set it lower); range requests on presigned `GET`.

## Sessions

- The access token (30 minutes) is in the response body; send it as `Authorization: Bearer ...`.
- The refresh token (1 year, renewed on every use) is only in the cookie `refresh_token`: `HttpOnly`,
  `SameSite=Lax`, `Path=/v1/auth`, `Secure` except with the `local` profile.
- `POST /v1/auth/refresh`, `/logout` and `/logout-others` act on the cookie, so they also require an `X-Requested-With` header.
  Another site cannot send it without a CORS preflight, which only `CORS_ALLOWED_ORIGINS` pass.
- Joining as a guest and Kakao login start a new session (one per browser); only hashes of refresh
  tokens are stored.
- An access token is honoured only while its session holds a live refresh token.
- Logout ends the whole session. An exchanged refresh token presented again after the reuse grace is
  exchanged again while its successor is unused (a lost answer); the successor is then superseded. If the
  successor was used, or a superseded token is presented, the session ends. A new Kakao link or a merge revokes every refresh token of the participants
  involved.
- Several browsers may be signed in at once, `app.session.max-per-user` (10) at most: a new session beyond
  it ends the least recently used ones (rotating is not a new session). `POST /v1/auth/logout-others` ends
  all but the caller's; `GET /v1/me` says how many there are (`otherSessionCount`).

## Entering a room

A person without a session who opens an invite link has two ways in.

- **With Kakao** (the default): web redirect flow, then `POST /v1/auth/kakao` (creates the participant on the
  first login), `PATCH /v1/me` with `nickname`, `profileColor` and `ageConfirmed` when the user lacks them,
  and `POST /v1/invites/{code}/accept`. Accept refuses with `AGE_NOT_CONFIRMED` without the confirmation; it
  does not require a nickname (a member without one is listed with `null`).
- **As a guest**: `POST /v1/invites/{code}/join` with nickname, colour and age confirmation. A guest who loses
  the browser's data cannot be recovered. Linking Kakao (`POST /v1/me/kakao`) before that keeps the identity.

A kick is bound to the participant. The same Kakao account is refused afterwards; a guest who was kicked can
still enter as someone else (a new guest or a Kakao account), and so can a Kakao user who withdraws and signs
up again. Replacing the invite link is what keeps them out.

## Rate limits

Fixed windows in memory (one server). Over the limit: 429 `RATE_LIMITED`.

| Property (`app.rate-limit.*`) | Default | Counted per |
| --- | --- | --- |
| `guest-join.max` / `window` | 300 / 10m | client address (guests of one event often share it) |
| `kakao-login.max` / `window` | 300 / 10m | client address |
| `upload-start.max` / `window` | 600 / 10m | participant |
| `report.max` / `window` | 10 / 10m | participant |
| `upload-parts.max` / `window` | 1200 / 10m | participant (part addresses and part list of videos) |
| `upload-complete.max` / `window` | 600 / 10m | participant (completing a photo or video) |
| `logout-others.max` / `window` | 10 / 10m | participant |
| `trusted-proxy` | `false` | `true`: the client address is the last `X-Forwarded-For` entry. Only behind our own reverse proxy, which must append it |

## Tunable values

The "가설 값" from `CLAUDE.md` are configuration, not code (`src/main/resources/application.yml`, bound in `AppProperties`).
Each can be overridden with an environment variable through Spring's relaxed binding.

| Property | Default | Env override |
| --- | --- | --- |
| `app.auth.refresh-reuse-grace` | `10s` | `APP_AUTH_REFRESHREUSEGRACE` |
| `app.session.max-per-user` (not in `CLAUDE.md`) | `10` | `APP_SESSION_MAXPERUSER` |
| `app.limit.max-pending-per-uploader` / `max-pending-per-room` | `100` / `1000` | `APP_LIMIT_MAXPENDINGPERUPLOADER` / `APP_LIMIT_MAXPENDINGPERROOM` |
| `app.limit.pending-counted-for` (an unfinished upload counts towards the room's limits this long, and only while its uploader is a member; not in `CLAUDE.md`) | `2h` | `APP_LIMIT_PENDINGCOUNTEDFOR` |
| `app.storage.max-original-bytes` / `max-thumb-bytes` / `max-preview-bytes` | `52428800` / `1048576` / `5242880` | `APP_STORAGE_MAXORIGINALBYTES` / `APP_STORAGE_MAXTHUMBBYTES` / `APP_STORAGE_MAXPREVIEWBYTES` |
| `app.jobs.history-retention` (dead refresh tokens, finished file deletions) | `30d` | `APP_JOBS_HISTORYRETENTION` |
| `app.http.max-body-bytes` | `65536` | `APP_HTTP_MAXBODYBYTES` |
| `app.room.free-max-members` / `subscription-max-members` | `6` / `30` | `APP_ROOM_FREEMAXMEMBERS` / `APP_ROOM_SUBSCRIPTIONMAXMEMBERS` |
| `app.prepaid.small-max-members` / `medium-max-members` / `large-max-members` | `50` / `150` / `300` | `APP_PREPAID_SMALLMAXMEMBERS` / `APP_PREPAID_MEDIUMMAXMEMBERS` / `APP_PREPAID_LARGEMAXMEMBERS` |
| `app.prepaid.max-photos` / `max-photos-per-uploader` (safety caps) | `10000` / `300` | `APP_PREPAID_MAXPHOTOS` / `APP_PREPAID_MAXPHOTOSPERUPLOADER` |
| `app.prepaid.upload-days-before` / `upload-days-after` (Korean dates) | `1` / `15` | `APP_PREPAID_UPLOADDAYSBEFORE` / `APP_PREPAID_UPLOADDAYSAFTER` |
| `app.prepaid.retention` (after the upload period) / `deletion-notice` | `90d` / `14d` | `APP_PREPAID_RETENTION` / `APP_PREPAID_DELETIONNOTICE` |
| `app.video.max-duration` / `max-bytes` / `per-uploader` | `5m` / `1073741824` / `10` | `APP_VIDEO_MAXDURATION` / `APP_VIDEO_MAXBYTES` / `APP_VIDEO_PERUPLOADER` |
| `app.video.small-room-bytes` / `medium-room-bytes` / `large-room-bytes` | `21474836480` / `53687091200` / `107374182400` | `APP_VIDEO_SMALLROOMBYTES` / `APP_VIDEO_MEDIUMROOMBYTES` / `APP_VIDEO_LARGEROOMBYTES` |
| `app.video.mime-types` / `part-size` (at least 5 MiB) | `video/mp4,video/quicktime` / `16777216` | `APP_VIDEO_MIMETYPES` / `APP_VIDEO_PARTSIZE` |
| `app.video.playback-url-ttl` / `max-part-addresses` | `1h` / `50` | `APP_VIDEO_PLAYBACKURLTTL` / `APP_VIDEO_MAXPARTADDRESSES` |
| `app.room.member-preview-size` | `8` | `APP_ROOM_MEMBERPREVIEWSIZE` |
| `app.moderation.max-photos-per-request` / `removal-batch-size` (not in `CLAUDE.md`) | `200` / `100` | `APP_MODERATION_MAXPHOTOSPERREQUEST` / `APP_MODERATION_REMOVALBATCHSIZE` |
| `app.price.prepaid-small` / `prepaid-medium` / `prepaid-large` / `subscription-monthly` (KRW, VAT included) | `4900` / `9900` / `19900` / `2900` | `APP_PRICE_PREPAIDSMALL` / `APP_PRICE_PREPAIDMEDIUM` / `APP_PRICE_PREPAIDLARGE` / `APP_PRICE_SUBSCRIPTIONMONTHLY` |
| `app.refund.subscription-window` | `7d` | `APP_REFUND_SUBSCRIPTIONWINDOW` |
| `app.refund.grace` (after a room's first refund) | `7d` | `APP_REFUND_GRACE` |
| `app.invite.expiry` | `7d` | `APP_INVITE_EXPIRY` |
| `app.gathering.auto-close-after` | `3h` | `APP_GATHERING_AUTOCLOSEAFTER` |
| `app.gathering.auto-close-check-interval` | `PT5M` | `APP_GATHERING_AUTOCLOSECHECKINTERVAL` |
| `app.auth.access-token-ttl` | `30m` | `APP_AUTH_ACCESSTOKENTTL` |
| `app.auth.refresh-token-ttl` | `365d` | `APP_AUTH_REFRESHTOKENTTL` |
| `app.limit.free-photos-per-gathering` | `100` | `APP_LIMIT_FREEPHOTOSPERGATHERING` |
| `app.limit.free-gathering-starts-per-day` (Korean days) | `1` | `APP_LIMIT_FREEGATHERINGSTARTSPERDAY` |
| `app.limit.locked-retention` | `30d` | `APP_LIMIT_LOCKEDRETENTION` |
| `app.limit.free-retention` | `30d` | `APP_LIMIT_FREERETENTION` |
| `app.limit.deletion-notice` | `3d` | `APP_LIMIT_DELETIONNOTICE` |
| `app.limit.pending-retention` | `7d` | `APP_LIMIT_PENDINGRETENTION` |
| `app.limit.approaching-at` ("한도 임박" banner) | `80` | `APP_LIMIT_APPROACHINGAT` |
| `app.gathering.import-window` (uploads after a gathering ended) | `24h` | `APP_GATHERING_IMPORTWINDOW` |
| `app.subscription.grace` (after a room's subscription ended) | `30d` | `APP_SUBSCRIPTION_GRACE` |
| `app.subscription.period-end-slack` / `transition-check-interval` | `1h` / `PT1H` | `APP_SUBSCRIPTION_PERIODENDSLACK` / `APP_SUBSCRIPTION_TRANSITIONCHECKINTERVAL` |
| `app.auth.unlink.retry-interval` / `give-up-after` (not in `CLAUDE.md`) | `PT1H` / `7d` | `APP_AUTH_UNLINK_RETRYINTERVAL` / `APP_AUTH_UNLINK_GIVEUPAFTER` |
| `app.backup.cron` / `prefix` / `keep` / `pg-dump-path` (not in `CLAUDE.md`) | `0 30 3 * * *` (KST) / `db-exports/` / `14` / `pg_dump` | `APP_BACKUP_CRON` / `APP_BACKUP_PREFIX` / `APP_BACKUP_KEEP` / `APP_BACKUP_PGDUMPPATH` |
| `app.alerts.min-interval` (not in `CLAUDE.md`) | `10m` | `APP_ALERTS_MININTERVAL` |
| `app.health.timeout` (not in `CLAUDE.md`) | `2s` | `APP_HEALTH_TIMEOUT` |
| `app.storage.api-call-attempt-timeout` / `api-call-timeout` / `long-call-timeout` (not in `CLAUDE.md`) | `20s` / `60s` / `10m` | `APP_STORAGE_APICALLATTEMPTTIMEOUT` / `APP_STORAGE_APICALLTIMEOUT` / `APP_STORAGE_LONGCALLTIMEOUT` |
| `app.jobs.daily-cron` / `daily-zone` | `0 0 4 * * *` / `Asia/Seoul` | `APP_JOBS_DAILYCRON` / `APP_JOBS_DAILYZONE` |
| `app.storage.upload-url-ttl` / `view-url-ttl` / `original-url-ttl` | `1h` / `15m` / `5m` | `APP_STORAGE_UPLOADURLTTL` / `APP_STORAGE_VIEWURLTTL` / `APP_STORAGE_ORIGINALURLTTL` |

## Scheduled jobs

All run inside this server (`app.scheduling.enabled=false` switches them off), on 4 threads
(`spring.task.scheduling.pool.size`), so a long one does not hold up the others; one job never overlaps
itself. The daily removals and the subscription expiry take each photo, gathering or room in its own
transaction: one that fails is logged with its id, tried again next run, and the rest go on.

| When | Job | Class |
| --- | --- | --- |
| every 5 min | close gatherings 3 hours after their last photo (not event gatherings); close the event gatherings of prepaid rooms whose upload period is over | `GatheringAutoCloseJob` |
| every 5 min | finish room deletions that were cut off midway | `RoomDeletionJob` |
| every hour | delete the files queued in `storage_deletions` from the storage (first aborting the unfinished multipart upload of a row with an `upload_id`) | `StorageDeletionJob` |
| every hour | subscriptions: active → expired once the paid period is over by more than the 1 hour slack; the room becomes free and gets `coverage_ended_at` | `SubscriptionExpiryJob` |
| every hour | retry Kakao unlinks that failed at withdrawal | `ProviderUnlinkJob` |
| daily 04:00 KST | remove locked photos whose `lock_expires_at` has passed | `DailyPhotoJobs` |
| daily 04:00 KST | free rooms: remove photos of gatherings that ended more than 30 days ago. Skipped for 30 days after a room's subscription ended, and for a gathering that still holds a locked photo whose removal date is ahead | `DailyPhotoJobs` |
| daily 04:00 KST | prepaid rooms past `keep_until`: remove all their photos | `DailyPhotoJobs` |
| daily 04:00 KST | delete rows pending for more than 7 days | `DailyPhotoJobs` |
| daily 04:00 KST | delete refresh tokens expired or revoked, and file deletions done, more than 30 days ago | `DailyPhotoJobs` |
| daily 03:30 KST | beta only (`DB_EXPORT_ENABLED=true`): `pg_dump` the database, upload it to the storage bucket under `db-exports/`, queue all but the 14 newest dumps for deletion | `DbExportJob` |

The export needs the `pg_dump` program (the `Dockerfile` installs it). If it cannot be started or fails, the job
logs `DATABASE EXPORT FAILED` at error level and the server keeps running. A dump contains everything in the
database, login identifiers included: the bucket must stay private. Restore with `pg_restore` (custom format).

## Commands

```sh
./gradlew bootRun   # start (needs the environment variables above)
./gradlew test      # tests (needs a running Docker daemon)
./gradlew build     # compile + tests + jar
```

Without a local JDK, run the tests in a container (from `server/`):

```sh
docker run --rm \
  -v "$PWD":/work -w /work \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  gradle:8.14.3-jdk21 gradle test --console=plain
```

The tests start `postgres:16-alpine` and `cgr.dev/chainguard/minio:latest` (the official `minio/minio` image is
no longer published on Docker Hub; this is Chainguard's build of MinIO, which only offers the `latest` tag for free).

## Local preview

For trying the web page (`http://localhost:8081`) against a real server, database and storage on this
machine. The server runs with the Spring profile `local`, which adds:

- dev login: `POST /v1/auth/kakao` and `POST /v1/me/kakao` accept the code `dev:{name}` (any `redirectUri`)
  instead of a real Kakao code; the same name is the same Kakao account. A participant without login
  ("guest") is made the normal way: open an invite of a dev user's room and join
- CORS with credentials for `http://localhost:8081` and `http://127.0.0.1:8081` (`application-local.yml`;
  override with `CORS_ALLOWED_ORIGINS`), and a refresh cookie without `Secure`. The page must call the
  API under the same host name it was opened with (`localhost` with `localhost`), or the browser treats it
  as another site and does not send the cookie
- plan switches without a payment, for the creator of the room (each answers the room, as `GET /v1/rooms/{roomId}`):
  - `POST /v1/dev/rooms/{roomId}/prepaid` `{"tier": "small|medium|large", "eventDate": "YYYY-MM-DD"}`
  - `PUT /v1/dev/rooms/{roomId}/prepaid/event-date` `{"eventDate": "YYYY-MM-DD"}`: any date, past ones included,
    to see before / during / after the upload period and the deletion notice (nightly jobs still run at 04:00)
  - `POST /v1/dev/rooms/{roomId}/subscription`: subscribes for 30 days
  - `POST /v1/dev/rooms/{roomId}/subscription/renew`: pays 30 days more
  - `POST /v1/dev/rooms/{roomId}/subscription/expire`: ends it now
  - `POST /v1/dev/payments/{paymentId}/refund`: refunds the caller's own payment
  The switches to prepaid or subscribed record a payment row (`dev-<uuid>`) at the configured price.

**Never start a deployed server with the `local` profile: it lets anyone log in as anyone.** Without the profile
these do not exist (a test checks this). All ports below are bound to `127.0.0.1` only.

Run from `server/`. Pick any values for the two placeholders; they exist only on this machine.

```sh
export LOCAL_PASSWORD='<ANY_LOCAL_VALUE_8+_CHARS>'
export LOCAL_JWT_SECRET='<ANY_LOCAL_VALUE_32+_CHARS>'

docker network create sharecamera-preview

# PostgreSQL
docker run -d --name sharecamera-preview-db --network sharecamera-preview \
  -e POSTGRES_DB=sharecamera -e POSTGRES_USER=sharecamera -e POSTGRES_PASSWORD="$LOCAL_PASSWORD" \
  postgres:16-alpine

# MinIO (S3-compatible storage). The browser reaches it at http://localhost:9000.
docker run -d --name sharecamera-preview-minio --network sharecamera-preview \
  -p 127.0.0.1:9000:9000 --tmpfs /data \
  -e MINIO_ROOT_USER=sharecamera -e MINIO_ROOT_PASSWORD="$LOCAL_PASSWORD" \
  cgr.dev/chainguard/minio:latest server /data

# Create the bucket (repeat after the MinIO container was removed: its data is in memory)
docker run --rm --network sharecamera-preview \
  -e AWS_ACCESS_KEY_ID=sharecamera -e AWS_SECRET_ACCESS_KEY="$LOCAL_PASSWORD" -e AWS_DEFAULT_REGION=us-east-1 \
  amazon/aws-cli --endpoint-url http://sharecamera-preview-minio:9000 s3 mb s3://sharecamera-preview

# The server, on http://localhost:8080 (stays in the foreground; Ctrl+C stops it)
docker run --rm --name sharecamera-preview-server --network sharecamera-preview \
  -p 127.0.0.1:8080:8080 \
  -v "$PWD":/work -w /work -v sharecamera-preview-gradle:/home/gradle/.gradle \
  -e SPRING_PROFILES_ACTIVE=local \
  -e DB_URL=jdbc:postgresql://sharecamera-preview-db:5432/sharecamera \
  -e DB_USERNAME=sharecamera -e DB_PASSWORD="$LOCAL_PASSWORD" \
  -e JWT_SECRET="$LOCAL_JWT_SECRET" \
  -e KAKAO_CLIENT_ID=local-dummy \
  -e INVITE_BASE_URL=http://localhost:8081 \
  -e STORAGE_ENDPOINT=http://sharecamera-preview-minio:9000 \
  -e STORAGE_PUBLIC_ENDPOINT=http://localhost:9000 \
  -e STORAGE_REGION=us-east-1 -e STORAGE_BUCKET=sharecamera-preview \
  -e STORAGE_ACCESS_KEY_ID=sharecamera -e STORAGE_SECRET_ACCESS_KEY="$LOCAL_PASSWORD" \
  gradle:8.14.3-jdk21 gradle bootRun --console=plain
```

`STORAGE_PUBLIC_ENDPOINT` is what makes the presigned URLs usable from the browser: the server talks to MinIO
as `sharecamera-preview-minio:9000`, the browser as `localhost:9000`.
The operator webhook, the Kakao unlink
and the database export are off in this setup (their variables are unset).

Stop and remove everything:

```sh
docker rm -f sharecamera-preview-server sharecamera-preview-minio sharecamera-preview-db
docker network rm sharecamera-preview
docker volume rm sharecamera-preview-gradle
```

## Deploy (beta)

One machine (`CLAUDE.md`: Amazon Lightsail, Seoul) runs the server and PostgreSQL with Docker Compose.
`Dockerfile` builds the server image (Java 21, non-root, with `pg_dump` 16); `deploy/compose.yaml` runs it next to
`postgres:16-alpine` with a named volume. The database is not reachable from outside the compose network.

1. Create the env file on the machine, outside the repository and readable by the deploying user only, for
   example `/etc/sharecamera/server.env` (`chmod 600`). One `NAME=value` per line, no quotes:

   ```
   SHARECAMERA_ENV_FILE=/etc/sharecamera/server.env
   DB_USERNAME=<DB_USERNAME>
   DB_PASSWORD=<DB_PASSWORD>
   JWT_SECRET=<JWT_SECRET>
   KAKAO_CLIENT_ID=<KAKAO_REST_API_KEY>
   INVITE_BASE_URL=https://<INVITE_HOST>
   STORAGE_ENDPOINT=https://<R2_ACCOUNT_ID>.r2.cloudflarestorage.com
   STORAGE_BUCKET=<BUCKET_NAME>
   STORAGE_ACCESS_KEY_ID=<STORAGE_ACCESS_KEY_ID>
   STORAGE_SECRET_ACCESS_KEY=<STORAGE_SECRET_ACCESS_KEY>
   ```

   plus any of the optional variables of the table above. `SHARECAMERA_ENV_FILE` is the path of the file itself.
   `DB_URL`, `PORT` and `DB_EXPORT_ENABLED=true` are set by `deploy/compose.yaml`. Never set
   `SPRING_PROFILES_ACTIVE=local` here.
2. From `server/`:

   ```sh
   docker compose --env-file /etc/sharecamera/server.env -f deploy/compose.yaml up -d --build
   ```

   Flyway migrates the database at startup. Updating is the same command after pulling the new code.
3. The `web` service (Caddy) is the only thing reachable from outside. It gets the certificate for
   `SITE_HOST` by itself, serves the web build's static files and forwards `/v1` to the server, so both share
   one https domain (the refresh cookie is `Secure`). It needs these extra lines in the env file:

   ```
   SITE_HOST=<DOMAIN>
   INVITE_BASE_URL=https://<DOMAIN>
   SUPPORT_CONTACT=<SUPPORT_CONTACT>
   ```

   `SITE_HOST` is the bare domain. The web build takes its API address from it and its Kakao key from
   `KAKAO_CLIENT_ID`; both are baked into the static files, so rebuild (`up -d --build`) after changing them.
   Ports 80 and 443 must be open in the machine's firewall and the domain's A record must already point at the
   machine, or the certificate request fails (and repeated failures are rate limited).
   Caddy replaces `X-Forwarded-For` with the address it saw; the compose file sets
   `APP_RATELIMIT_TRUSTEDPROXY=true` so rate limits use it.

### First setup of a Lightsail machine (beta)

1. Instance: Seoul region, Linux, OS only (Ubuntu LTS), 2 GB memory or more. Attach a static IP.
2. Networking: allow TCP 80 and 443 from anywhere; keep 22 for SSH (restrict it to your own address if you can).
3. Point the domain's A record at the static IP.
4. On the machine: install Docker Engine with the compose plugin and git; add 2 GB of swap (the Java and web
   builds do not fit in 2 GB of memory otherwise).
5. Clone the repository, create the env file (step 1 above), then run the compose command from `server/`.
6. Outside the machine: the R2 bucket needs a CORS rule allowing `https://<DOMAIN>` for `PUT` and `GET`; the Kakao
   app needs the site domain and the redirect address `https://<DOMAIN>/auth/kakao`.

The database password is fixed when the volume is first created; changing `DB_PASSWORD` later does not change it
in PostgreSQL. `docker compose ... down` keeps the volume; `down -v` deletes the database.

## Operations

**Request ids.** Every response has an `X-Request-Id` header and every error body a `requestId`. The
server writes one line per request (method, route template, status, duration, user id) and puts the id
in brackets on every line written while handling it. To follow one up, from `server/` on the machine:

```sh
docker compose --env-file /etc/sharecamera/server.env -f deploy/compose.yaml logs server | grep <id>
```

A stack trace's further lines do not repeat the id: add `-A 40` to `grep`. Each service keeps at most
5 files of 20 MB (`docker logs`). Recreating a container (an update) starts its log afresh.

**Health.** `GET /health` answers 200 `{"status":"ok"}`, or 503 `{"status":"down"}` when the database does
not answer within 2 s. It is public at `https://<DOMAIN>/health` for an outside uptime monitor, and it is
the container's health check: `web` starts only once `server` is healthy, so a server that cannot start
also keeps the site from starting. Docker does not restart a container for being unhealthy.
An alert from inside cannot say that the machine or the server is down; the outside monitor does that.

**Alerts** go to `OPERATOR_WEBHOOK_URL` (put it in the env file and run the compose command again):
photo reports and given-up unlinks as before; a scheduled job that failed, or items of one that did; a
failed database export; unhandled server errors. Apart from reports and unlinks, each kind is sent at
most once per 10 minutes; the next one says how many there were in between (counted in memory). A single
file that cannot be deleted from the storage or a single unlink that is retried raises none.

**Timeouts.** Database: 30 s per statement, 10 s per lock wait, 10 s for a connection from the pool
(migrations and `pg_dump` have their own connections without these limits). Storage: 20 s per attempt and
60 s per call; joining, copying and uploading a file may take 10 minutes. A statement, lock or storage
timeout is answered with 503 `TEMPORARILY_UNAVAILABLE` and logged as a warning, without an alert.

## Operator API

For the one person who runs the service: look things up, resolve reports, take content down, delete an
account or a room on request, refund by hand. It goes through the same code paths as the participants'
actions, so files are queued in `storage_deletions` as usual. **Do not change data with raw SQL**: that skips
those paths and leaves files in the storage.

- Under `/admin`, not `/v1`. Caddy does not forward it, so it is reachable only from the machine itself
  (`http://127.0.0.1:8080`). A request with `X-Forwarded-For` is refused as a second lock.
- Off unless `ADMIN_TOKEN` has at least 32 characters. Off, a wrong or missing token, and an address with 10
  failures in 10 minutes (even with the right token) all answer 404 `NOT_FOUND`.
- Every call that changes something writes a row in `operator_actions` (action, target, ids and counts, and
  for removals and refunds your `reason`). Write reasons without names, contacts or other personal data.
- Not part of `openapi.yaml`, which is the web page's contract.

`sh deploy/admin.sh METHOD PATH ['{json}']` calls it (see the runbook).

| Call | Does |
| --- | --- |
| `GET /admin/stats` | Rooms by plan (deleted apart), users and photos by status, bytes of ready originals, files waiting for deletion and the oldest due time, open reports |
| `GET /admin/rooms?query=` | By room id, invite code or part of the name; deleted rooms too; at most 50 |
| `GET /admin/rooms/{id}` | Plan, creator, counts, payments, subscription. `?members=true` adds everyone who is or was in it |
| `POST /admin/rooms/{id}/delete` | Deletes the room as its creator would. Refused (`SUBSCRIPTION_ACTIVE`) while a subscription is in force |
| `GET /admin/users/{id}` | Nickname, status, whether Kakao is linked, rooms, photo count, live sessions |
| `POST /admin/users/{id}/remove-photos` | Takes out all their photos; body `{"roomId":"..."}` limits it to one room |
| `POST /admin/users/{id}/delete` | The withdrawal ("탈퇴"). Refused while they pay for a subscription that is not cancelled |
| `POST /admin/users/{id}/sessions/revoke` | Signs them out everywhere |
| `GET /admin/photos/{id}` | Metadata. `?view=true` adds preview and original addresses that live 5 minutes (ready photos only) |
| `POST /admin/photos/{id}/remove` | Body `{"reason":"..."}`. Takes the photo out |
| `GET /admin/reports?status=open` | Newest first; `status=resolved`, `limit` (20, at most 100), `cursor` from `nextCursor` |
| `POST /admin/reports/{id}/resolve` | Body `{"note":"..."}`. Changes the report only, not the photo |
| `GET /admin/payments?roomId=` or `?payerId=` | Newest 100, with what the refund policy says |
| `POST /admin/payments/{id}/refund` | Body `{"force":false,"reason":"..."}`. See below |

**Refunds by hand.** No payment provider is connected: this changes our records only and **moves no money**.
The place where the provider's cancel call has to go is marked `PAYMENT PROVIDER SEAM` in `PaymentService`.
With `force=false` the refund policy applies and a refusal has the rule as its `code` (`PHOTO_UPLOADED`,
`MEMBER_JOINED`, `PERIOD_OVER`, ...). With `force=true` the policy is skipped and everything else is the same:
the room is free at once, no photo changes, the first refund's grace applies. A forced refund of a payment the
room no longer rests on (`NOT_IN_FORCE`: an earlier period or purchase) only marks that payment and leaves the
room as it is.

## Runbook

Run on the machine, from `server/`, after loading the env file once per shell:

```sh
set -a; . /etc/sharecamera/server.env; set +a
```

This runs the file as shell, while Compose only reads it: if a value in it has spaces or characters like `&` or
`$`, load the token alone instead:
`export ADMIN_TOKEN="$(sed -n 's/^ADMIN_TOKEN=//p' /etc/sharecamera/server.env)"`.

`<...>` are ids from the earlier answers. Takedowns and deletions cannot be undone: the files are deleted by
the hourly job.

### A report came in

```sh
sh deploy/admin.sh GET '/admin/reports?status=open'
# Look: open the previewUrl (or originalUrl) in a browser within 5 minutes.
sh deploy/admin.sh GET '/admin/photos/<PHOTO_ID>?view=true'
# Remove it ...
sh deploy/admin.sh POST /admin/photos/<PHOTO_ID>/remove '{"reason":"reported: inappropriate"}'
# ... or leave it. Either way, close the report.
sh deploy/admin.sh POST /admin/reports/<REPORT_ID>/resolve '{"note":"removed"}'
```

If everything a person uploaded has to go: `sh deploy/admin.sh POST /admin/users/<USER_ID>/remove-photos`
(`targetUserId` in the report).

### Illegal content: take down a whole room

If the law requires you to keep evidence, save it **before** this step.

```sh
sh deploy/admin.sh GET '/admin/rooms?query=<ROOM_ID_OR_INVITE_CODE_OR_NAME>'
sh deploy/admin.sh GET /admin/rooms/<ROOM_ID>
sh deploy/admin.sh POST /admin/rooms/<ROOM_ID>/delete
```

On `SUBSCRIPTION_ACTIVE`, end the subscription first by refunding its latest payment (from the room's
`payments`), then delete again:

```sh
sh deploy/admin.sh POST /admin/payments/<PAYMENT_ID>/refund '{"force":true,"reason":"illegal content"}'
```

Deleting closes the invite links and hides the room at once. Its members are told that the creator deleted it
(the only message there is). Addresses already handed out live up to 15 minutes (videos: 1 hour). The creator
and the uploaders keep their accounts; delete those too if needed.

### A guest asks to delete their data

Find them by the room they were in and their nickname, and make sure it is them before going on.

```sh
sh deploy/admin.sh GET '/admin/rooms?query=<ROOM_NAME_OR_INVITE_CODE>'
sh deploy/admin.sh GET '/admin/rooms/<ROOM_ID>?members=true'
sh deploy/admin.sh GET /admin/users/<USER_ID>
sh deploy/admin.sh POST /admin/users/<USER_ID>/delete
```

This removes their photos, ends their memberships and sessions, erases the Kakao identifier and the nickname
(and queues the Kakao unlink). Records such as payments and reports stay without the name. For only their
photos, use `remove-photos` instead. The daily database exports still hold the old rows until they rotate out
(14 days).

### A refund by hand

```sh
sh deploy/admin.sh GET '/admin/payments?roomId=<ROOM_ID>'
sh deploy/admin.sh POST /admin/payments/<PAYMENT_ID>/refund '{"force":false,"reason":"requested by payer"}'
# Only if you decide to refund against the policy:
sh deploy/admin.sh POST /admin/payments/<PAYMENT_ID>/refund '{"force":true,"reason":"goodwill"}'
```

The money itself has to be returned outside this system (see "Refunds by hand" above).

### Is the service healthy?

```sh
curl -s http://127.0.0.1:8080/health
sh deploy/admin.sh GET /admin/stats
docker compose --env-file /etc/sharecamera/server.env -f deploy/compose.yaml ps
# One request, by the requestId of an error or the X-Request-Id header:
docker compose --env-file /etc/sharecamera/server.env -f deploy/compose.yaml logs server | grep <REQUEST_ID>
```

In the stats, a `pendingDeletions.oldestDueAt` that lies hours in the past means the deletion job is stuck
(rows that are not due yet are normal).

## Layout

- `Dockerfile`, `deploy/compose.yaml` — beta deployment
- `src/main/resources/db/migration` — Flyway migrations. Never edit one that has been applied; add a new one.
- `com.sharecamera.auth` — Kakao login and link, sessions and the refresh cookie, bearer check, Kakao unlink
- `com.sharecamera.user` — profile, guest creation, merging two participants (`AccountMerger`), withdrawal
- `com.sharecamera.room`, `invite`, `gathering` — rooms, invite links and joining, gatherings
- `com.sharecamera.moderation` — the room creator's tools: removing photos, kicking participants
- `com.sharecamera.photo` — upload flow, album, hearts, removal (`PhotoRemover` is the only code that removes photos), daily jobs
- `com.sharecamera.storage` — presigned URLs, file check and copy, the file deletion job (the only code that deletes files)
- `com.sharecamera.plan` — room plans: rules and caps (`RoomPlans`), every change of a plan (`RoomPlanService`), expiry
- `com.sharecamera.payment` — prices, payments, refunds (`PaymentService` is the seam for a provider)
- `com.sharecamera.backup` — beta database export
- `com.sharecamera.report`, `block` — reports (operator is notified at once) and blocks
- `com.sharecamera.admin` — the operator API and its filter; `deploy/admin.sh`
- `com.sharecamera.local` — local preview helpers, active only with the Spring profile `local`
- `com.sharecamera.common` — errors, secrets, rate limiter
- `com.sharecamera.config` — typed configuration
