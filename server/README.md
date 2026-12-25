# server

Spring Boot API for the photo-gathering app (temporary name `sharecamera`).
The binding spec is `../CLAUDE.md`. The API contract is `openapi.yaml`; the app generates its types from it.

Scope: login, rooms, invite links, gatherings, photo upload flow and album, hearts, taking out
own photos, reports and blocks, push notifications, the free limit with locking, room
subscriptions (RevenueCat webhook) and the scheduled jobs of `CLAUDE.md`.

Photo files never pass through this server. The app uploads to and downloads from the storage
with short-lived presigned URLs; the server keeps the information and decides who may see what.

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
| `KAKAO_APP_ID` | Numeric Kakao app id. Kakao access tokens issued for any other app are rejected | `<KAKAO_APP_ID>` |
| `APPLE_CLIENT_ID` | Expected audience of Apple identity tokens (the iOS bundle id) | `<APPLE_CLIENT_ID>` |
| `INVITE_BASE_URL` | https base of invite links; a link is `{INVITE_BASE_URL}/i/{code}` | `https://<INVITE_HOST>` |
| `PORT` | HTTP port (optional, default 8080) | `8080` |
| `STORAGE_ENDPOINT` | S3 API endpoint of the photo storage (Cloudflare R2) | `https://<R2_ACCOUNT_ID>.r2.cloudflarestorage.com` |
| `STORAGE_BUCKET` | Bucket for photo files. Must stay private (no public access) | `<BUCKET_NAME>` |
| `STORAGE_ACCESS_KEY_ID` | Access key id of an R2 API token limited to that bucket (object read & write) | `<STORAGE_ACCESS_KEY_ID>` |
| `STORAGE_SECRET_ACCESS_KEY` | Secret of that token | `<STORAGE_SECRET_ACCESS_KEY>` |
| `STORAGE_REGION` | Signing region (optional, default `auto`, which is what R2 expects) | `auto` |
| `STORAGE_PUBLIC_ENDPOINT` | Optional. Host put into presigned URLs when clients reach the storage under another address than the server does. Only the local preview needs it | `http://localhost:9000` |
| `FCM_CREDENTIALS_JSON` | Optional. Content of the Firebase service account JSON. Unset = pushes are not sent | `<FIREBASE_SERVICE_ACCOUNT_JSON>` |
| `REVENUECAT_WEBHOOK_AUTH` | Optional. The `Authorization` header value configured for the webhook in RevenueCat. Unset = every webhook call is rejected | `<REVENUECAT_WEBHOOK_AUTH>` |
| `OPERATOR_WEBHOOK_URL` | Optional. Incoming-webhook URL that receives `{"text": "..."}` for every photo report. Unset = reports are only stored | `https://<OPERATOR_WEBHOOK_HOST>/<PATH>` |

The server never logs login identifiers, push tokens or presigned URLs.

### Outside services

- **Cloudflare R2**: keep the bucket private. The native app needs no CORS rule; a browser client would.
- **FCM**: iOS delivery additionally needs the APNs key uploaded in the Firebase console.
  Every push carries `data.kind` (`gathering_started`, `new_photos`, `limit_approaching`, `locked_expiring`),
  `data.roomId` and, except for `locked_expiring`, `data.gatheringId`.
- **RevenueCat**: webhook URL `https://<API_HOST>/v1/webhooks/revenuecat`, with the Authorization header value
  set to `REVENUECAT_WEBHOOK_AUTH`. Before a purchase the app must log in to RevenueCat with our user id as the
  app user id and set the subscriber attribute `roomId` to the room being subscribed.
  Fields read from each event: `id`, `type`, `app_user_id`, `store`, `product_id`, `original_transaction_id`,
  `expiration_at_ms`, `subscriber_attributes.roomId.value`.
  Events that cannot be applied (unknown user, no room, payer already pays for another room, room already paid
  by someone else) are answered with 200 and stay in `subscription_events` with `processed_at IS NULL`.

## Tunable values

The "가설 값" from `CLAUDE.md` are configuration, not code (`src/main/resources/application.yml`, bound in `AppProperties`).
Each can be overridden with an environment variable through Spring's relaxed binding.

| Property | Default | Env override |
| --- | --- | --- |
| `app.room.max-members` | `10` | `APP_ROOM_MAXMEMBERS` |
| `app.invite.expiry` | `7d` | `APP_INVITE_EXPIRY` |
| `app.gathering.auto-close-after` | `3h` | `APP_GATHERING_AUTOCLOSEAFTER` |
| `app.gathering.auto-close-check-interval` | `PT5M` | `APP_GATHERING_AUTOCLOSECHECKINTERVAL` |
| `app.auth.access-token-ttl` | `30m` | `APP_AUTH_ACCESSTOKENTTL` |
| `app.auth.refresh-token-ttl` | `30d` | `APP_AUTH_REFRESHTOKENTTL` |
| `app.limit.free-photos-per-gathering` | `100` | `APP_LIMIT_FREEPHOTOSPERGATHERING` |
| `app.limit.locked-retention` | `30d` | `APP_LIMIT_LOCKEDRETENTION` |
| `app.limit.free-retention` | `30d` | `APP_LIMIT_FREERETENTION` |
| `app.limit.deletion-notice` | `3d` | `APP_LIMIT_DELETIONNOTICE` |
| `app.limit.pending-retention` | `7d` | `APP_LIMIT_PENDINGRETENTION` |
| `app.limit.approaching-at` (not in `CLAUDE.md`) | `80` | `APP_LIMIT_APPROACHINGAT` |
| `app.gathering.import-window` (not in `CLAUDE.md`) | `24h` | `APP_GATHERING_IMPORTWINDOW` |
| `app.subscription.price-krw` | `3900` | `APP_SUBSCRIPTION_PRICEKRW` |
| `app.subscription.grace` | `30d` | `APP_SUBSCRIPTION_GRACE` |
| `app.subscription.period-end-slack` (not in `CLAUDE.md`) | `1h` | `APP_SUBSCRIPTION_PERIODENDSLACK` |
| `app.push.new-photo-quiet-period` / `new-photo-max-delay` (not in `CLAUDE.md`) | `1m` / `5m` | `APP_PUSH_NEWPHOTOQUIETPERIOD` / `APP_PUSH_NEWPHOTOMAXDELAY` |
| `app.storage.upload-url-ttl` / `view-url-ttl` / `original-url-ttl` | `1h` / `15m` / `5m` | `APP_STORAGE_UPLOADURLTTL` / `APP_STORAGE_VIEWURLTTL` / `APP_STORAGE_ORIGINALURLTTL` |

## Scheduled jobs

All run inside this server (`app.scheduling.enabled=false` switches them off).

| When | Job | Class |
| --- | --- | --- |
| every 5 min | close gatherings 3 hours after their last photo | `GatheringAutoCloseJob` |
| every 15 s | send the batched "new photos" pushes that are due | `NewPhotoBatcher` |
| every hour | delete the files queued in `storage_deletions` from the storage | `StorageDeletionJob` |
| every hour | subscriptions: active → grace when the paid period is over, grace → expired after 30 days | `SubscriptionTransitionJob` |
| daily 04:00 KST | remove locked photos whose `lock_expires_at` has passed | `DailyPhotoJobs` |
| daily 04:00 KST | free rooms: remove photos of gatherings that ended more than 30 days ago | `DailyPhotoJobs` |
| daily 04:00 KST | push "locked photos will be deleted in 3 days" | `DailyPhotoJobs` |
| daily 04:00 KST | delete rows pending for more than 7 days | `DailyPhotoJobs` |

Not implemented here: the beta-period daily export of the whole database to the storage (an operations task).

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

For trying the app in a browser (`http://localhost:8081`) against a real server, database and storage on this
machine. The server runs with the Spring profile `local`, which adds:

- dev login: `POST /v1/auth/login` accepts the token `dev:{name}` instead of a Kakao / Apple token
- CORS for `http://localhost:*`
- `POST /v1/dev/rooms/{roomId}/subscription` with body `{"active": true|false}`: switches the room's subscription
  on (paid by the caller, locked photos unlock) or off (straight to `expired`), to try the paywall flow

**Never start a deployed server with the `local` profile: it lets anyone log in as anyone.** Without the profile
these three do not exist (a test checks this). All ports below are bound to `127.0.0.1` only.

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
  -e KAKAO_APP_ID=0 -e APPLE_CLIENT_ID=com.sharecamera.app \
  -e INVITE_BASE_URL=http://localhost:8081 \
  -e STORAGE_ENDPOINT=http://sharecamera-preview-minio:9000 \
  -e STORAGE_PUBLIC_ENDPOINT=http://localhost:9000 \
  -e STORAGE_REGION=us-east-1 -e STORAGE_BUCKET=sharecamera-preview \
  -e STORAGE_ACCESS_KEY_ID=sharecamera -e STORAGE_SECRET_ACCESS_KEY="$LOCAL_PASSWORD" \
  gradle:8.14.3-jdk21 gradle bootRun --console=plain
```

`STORAGE_PUBLIC_ENDPOINT` is what makes the presigned URLs usable from the browser: the server talks to MinIO
as `sharecamera-preview-minio:9000`, the browser as `localhost:9000`.
Pushes, the operator webhook and the RevenueCat webhook are off in this setup (their variables are unset).

Stop and remove everything:

```sh
docker rm -f sharecamera-preview-server sharecamera-preview-minio sharecamera-preview-db
docker network rm sharecamera-preview
docker volume rm sharecamera-preview-gradle
```

## Layout

- `src/main/resources/db/migration` — Flyway migrations. Never edit one that has been applied; add a new one.
- `com.sharecamera.auth` — login, token issue / refresh, bearer check
- `com.sharecamera.user` — profile, devices, withdrawal
- `com.sharecamera.room`, `invite`, `gathering` — rooms, invite links, gatherings
- `com.sharecamera.photo` — upload flow, album, hearts, removal (`PhotoRemover` is the only code that removes photos), daily jobs
- `com.sharecamera.storage` — presigned URLs, existence check, the file deletion job (the only code that deletes files)
- `com.sharecamera.subscription` — room subscriptions, RevenueCat webhook, status transitions
- `com.sharecamera.push` — notification kinds, batching, FCM sender
- `com.sharecamera.report`, `block` — reports (operator is notified at once) and blocks
- `com.sharecamera.local` — local preview helpers, active only with the Spring profile `local`
- `com.sharecamera.config` — typed configuration
