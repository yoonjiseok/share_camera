# server

Spring Boot API for the photo-gathering app (temporary name `sharecamera`).
The binding spec is `../CLAUDE.md`. The API contract is `openapi.yaml`; the app generates its types from it.

Scope: login, rooms, invite links, gatherings, photo upload flow and album, hearts, taking out
own photos, reports and blocks, push notifications, the free limit with locking, per-person
subscriptions (RevenueCat webhook and reconciliation), the invite landing page with the app
link files, disconnecting Kakao / Apple on withdrawal, and the scheduled jobs of `CLAUDE.md`.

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
| `REVENUECAT_API_KEY` | Optional. RevenueCat secret API key (REST v1) for the reconciliation job. Unset = the job does nothing | `<REVENUECAT_API_KEY>` |
| `OPERATOR_WEBHOOK_URL` | Optional. Incoming-webhook URL that receives `{"text": "..."}` for every photo report and for a provider disconnect that was given up. Unset = reports are only stored, a given-up disconnect is only logged | `https://<OPERATOR_WEBHOOK_HOST>/<PATH>` |
| `KAKAO_ADMIN_KEY` | Optional. Kakao app admin key, used to unlink a withdrawing user from the Kakao app. Unset = no Kakao unlink | `<KAKAO_ADMIN_KEY>` |
| `APPLE_TEAM_ID` | Optional. Apple developer team id. Used for Apple token revocation and for the iOS app link file | `<APPLE_TEAM_ID>` |
| `APPLE_KEY_ID` | Optional. Key id of the Sign in with Apple private key | `<APPLE_KEY_ID>` |
| `APPLE_PRIVATE_KEY` | Optional. That key's PEM text (PKCS#8, the content of the `.p8` file); line breaks may be written as `\n` | `<APPLE_PRIVATE_KEY_PEM>` |
| `APPLE_TOKEN_ENCRYPTION_KEY` | Optional. Base64 of 32 random bytes; encrypts stored Apple refresh tokens (AES-256-GCM). Losing or changing it makes the stored tokens unusable | `<BASE64_32_BYTES>` |
| `APP_STORE_URL` | Optional. App Store page of the app, for the invite landing page. Unset = no App Store button | `https://apps.apple.com/app/<APP_ID>` |
| `PLAY_STORE_URL` | Optional. Play Store page of the app. Unset = no Play Store button | `https://play.google.com/store/apps/details?id=<PACKAGE>` |
| `ANDROID_CERT_SHA256` | Optional. Comma-separated SHA-256 fingerprints of the Android signing certificates, for `assetlinks.json` | `<AA:BB:...>,<CC:DD:...>` |
| `DB_EXPORT_ENABLED` | Optional, default `false`. `true` switches the daily database export on (beta only) | `false` |

Apple revocation needs all four of `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY` and `APPLE_TOKEN_ENCRYPTION_KEY`;
with any of them missing, login and withdrawal work as before and nothing is stored or revoked.

The server never logs login identifiers, push tokens or presigned URLs.

### Outside services

- **Cloudflare R2**: keep the bucket private. The native app needs no CORS rule; a browser client would.
- **FCM**: iOS delivery additionally needs the APNs key uploaded in the Firebase console.
  Every push carries `data.kind` (`gathering_started`, `new_photos`, `limit_approaching`, `locked_expiring`,
  `grace_expiring`, `gathering_summary`, `gathering_reminder`), `data.roomId` and, except for `locked_expiring`,
  `grace_expiring` and `gathering_reminder`, `data.gatheringId`.
  Each member has six switches per room: `gathering`, `newPhoto`, `limit`, `lockedExpiring` (which covers
  both `locked_expiring` and `grace_expiring`), `summary` and `reminder`.
  Pushes that can wait are not sent at night: the gathering summary is held back during the quiet hours
  (22:00–09:00 KST) and sent when they end, and the once-a-day pushes (deletion notices, the nudge to meet
  again) go out at 12:00 KST. Pushes tied to something a person just did (gathering started, new photos,
  limit approaching) are sent at once.
- **RevenueCat**: a subscription belongs to a person. Webhook URL `https://<API_HOST>/v1/webhooks/revenuecat`,
  with the Authorization header value set to `REVENUECAT_WEBHOOK_AUTH`. Before a purchase the app must log in to
  RevenueCat with our user id as the app user id; nothing else is needed (no subscriber attribute).
  Fields read from each event: `id`, `type`, `app_user_id`, `store`, `product_id`, `original_transaction_id`,
  `expiration_at_ms`.
  Events of an unknown or withdrawn user are answered with 200 and stay in `subscription_events` with
  `processed_at IS NULL`.
  Reconciliation (when `REVENUECAT_API_KEY` is set) calls `GET {revenuecat-api-url}/subscribers/{our user id}`
  with `Authorization: Bearer <key>` and reads `subscriber.subscriptions.{product_id}.expires_date` and `.store`.
- **Kakao** (withdrawal): `POST https://kapi.kakao.com/v1/user/unlink` with `Authorization: KakaoAK <admin key>`,
  form fields `target_id_type=user_id`, `target_id`.
- **Apple** (withdrawal): the app sends the `authorizationCode` of the login; the server exchanges it at
  `POST https://appleid.apple.com/auth/token` for a refresh token, stores it encrypted, and on withdrawal calls
  `POST https://appleid.apple.com/auth/revoke`. Apple accounts that logged in without a code (or before this
  was configured) cannot be revoked by the server.
- A provider disconnect that fails does not fail the withdrawal. It is queued in `provider_unlinks` and retried
  every hour; after 7 days it is given up: the stored id / token is erased, an error is logged and the operator
  webhook is told.

## Invite links for people without the app

`{INVITE_BASE_URL}/i/{code}` is served by this server as a small Korean page: room name and member count of a
usable invite, the store buttons that are configured, and "앱에서 열기" (`sharecamera://i/{code}`). No login, no
photos, no scripts, no tracking. The Play Store link carries `referrer=invite_code=<code>`; nothing else is done
for deferred deep links.

`/.well-known/apple-app-site-association` (needs `APPLE_TEAM_ID`) and `/.well-known/assetlinks.json` (needs
`ANDROID_CERT_SHA256`) are generated from configuration and answer 404 until configured. Both operating systems
fetch them over https from the invite host without redirects, so `INVITE_BASE_URL` must point at this server.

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
| `app.subscription.grace` (after a room stopped being a subscribed room) | `30d` | `APP_SUBSCRIPTION_GRACE` |
| `app.subscription.period-end-slack` (not in `CLAUDE.md`) | `1h` | `APP_SUBSCRIPTION_PERIODENDSLACK` |
| `app.subscription.reconcile-interval` / `reconcile-lapsed-window` (not in `CLAUDE.md`) | `PT1H` / `3d` | `APP_SUBSCRIPTION_RECONCILEINTERVAL` / `APP_SUBSCRIPTION_RECONCILELAPSEDWINDOW` |
| `app.auth.unlink.retry-interval` / `give-up-after` (not in `CLAUDE.md`) | `PT1H` / `7d` | `APP_AUTH_UNLINK_RETRYINTERVAL` / `APP_AUTH_UNLINK_GIVEUPAFTER` |
| `app.backup.cron` / `prefix` / `keep` / `pg-dump-path` (not in `CLAUDE.md`) | `0 30 3 * * *` (KST) / `db-exports/` / `14` / `pg_dump` | `APP_BACKUP_CRON` / `APP_BACKUP_PREFIX` / `APP_BACKUP_KEEP` / `APP_BACKUP_PGDUMPPATH` |
| `app.links.app-scheme` / `ios-bundle-id` / `android-package` | `sharecamera` / `com.sharecamera.app` / `com.sharecamera.app` | `APP_LINKS_APPSCHEME` / `APP_LINKS_IOSBUNDLEID` / `APP_LINKS_ANDROIDPACKAGE` |
| `app.push.new-photo-quiet-period` / `new-photo-max-delay` (not in `CLAUDE.md`) | `1m` / `5m` | `APP_PUSH_NEWPHOTOQUIETPERIOD` / `APP_PUSH_NEWPHOTOMAXDELAY` |
| `app.push.quiet-start` / `quiet-end` / `quiet-zone` (not in `CLAUDE.md`; push quiet hours, same start and end = none) | `22:00` / `09:00` / `Asia/Seoul` | `APP_PUSH_QUIETSTART` / `APP_PUSH_QUIETEND` / `APP_PUSH_QUIETZONE` |
| `app.push.summary-max-delay` (not in `CLAUDE.md`; a gathering summary not sent within this long after the end is dropped) | `24h` | `APP_PUSH_SUMMARYMAXDELAY` |
| `app.push.reminder-after` (not in `CLAUDE.md`; nudge a room this long after its last gathering ended) | `21d` | `APP_PUSH_REMINDERAFTER` |
| `app.jobs.daily-cron` / `daytime-push-cron` / `daily-zone` (nightly clean-up / once-a-day pushes; the push slot must lie outside the quiet hours) | `0 0 4 * * *` / `0 0 12 * * *` / `Asia/Seoul` | `APP_JOBS_DAILYCRON` / `APP_JOBS_DAYTIMEPUSHCRON` / `APP_JOBS_DAILYZONE` |
| `app.storage.upload-url-ttl` / `view-url-ttl` / `original-url-ttl` | `1h` / `15m` / `5m` | `APP_STORAGE_UPLOADURLTTL` / `APP_STORAGE_VIEWURLTTL` / `APP_STORAGE_ORIGINALURLTTL` |

## Scheduled jobs

All run inside this server (`app.scheduling.enabled=false` switches them off).

| When | Job | Class |
| --- | --- | --- |
| every 5 min | close gatherings 3 hours after their last photo | `GatheringAutoCloseJob` |
| every 5 min, and right after a gathering is ended by hand | push `gathering_summary` for ended gatherings that have photos, once per gathering (`gatherings.summary_sent_at`). Nothing is sent 22:00–09:00 KST; those go out at the first run after 09:00 | `GatheringAutoCloseJob`, `GatheringNotifier` |
| every 15 s | send the batched "new photos" pushes that are due | `NewPhotoBatcher` |
| every hour | delete the files queued in `storage_deletions` from the storage | `StorageDeletionJob` |
| every hour | subscriptions: active → expired once the paid period is over by more than the 1 hour slack; rooms left without a subscriber get `coverage_ended_at` | `SubscriptionTransitionJob` |
| every hour | re-check subscriptions at or past their period end against RevenueCat, so a missed webhook does not end a paid subscription (off without `REVENUECAT_API_KEY`) | `SubscriptionReconcileJob` |
| every hour | retry Kakao unlinks / Apple revocations that failed at withdrawal | `ProviderUnlinkJob` |
| daily 04:00 KST | remove locked photos whose `lock_expires_at` has passed | `DailyPhotoJobs` |
| daily 04:00 KST | rooms without a subscriber: remove photos of gatherings that ended more than 30 days ago. Skipped for 30 days after the room stopped being a subscribed room | `DailyPhotoJobs` |
| daily 04:00 KST | delete rows pending for more than 7 days | `DailyPhotoJobs` |
| daily 12:00 KST | push "locked photos will be deleted in 3 days" | `DailyPhotoJobs` |
| daily 12:00 KST | push `grace_expiring` 3 days before those 30 days are over, once per coverage end, to rooms that have photos | `DailyPhotoJobs` |
| daily 12:00 KST | push `gathering_reminder` to rooms whose last gathering ended 21 days ago or earlier: not deleted, 2 or more members, nothing open, that gathering had a photo. Once per gap (`rooms.reminder_sent_at`): again only after a later gathering ended | `GatheringReminderJob` |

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

For trying the app in a browser (`http://localhost:8081`) against a real server, database and storage on this
machine. The server runs with the Spring profile `local`, which adds:

- dev login: `POST /v1/auth/login` accepts the token `dev:{name}` instead of a Kakao / Apple token
- CORS for `http://localhost:*`
- `POST /v1/dev/me/subscription` with body `{"active": true|false}`: switches the caller's own subscription on
  (30 days; locked photos of all their rooms unlock) or off (expired at once), to try the paywall flow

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
Pushes, the operator webhook, the RevenueCat webhook and reconciliation, provider disconnects, the store buttons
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
   KAKAO_APP_ID=<KAKAO_APP_ID>
   APPLE_CLIENT_ID=<APPLE_CLIENT_ID>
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
3. The server listens on `127.0.0.1:8080` only. Put a TLS-terminating reverse proxy (or a Lightsail load
   balancer) in front of it; the invite host must be https for app links to work.

The database password is fixed when the volume is first created; changing `DB_PASSWORD` later does not change it
in PostgreSQL. `docker compose ... down` keeps the volume; `down -v` deletes the database.

## Layout

- `Dockerfile`, `deploy/compose.yaml` — beta deployment
- `src/main/resources/db/migration` — Flyway migrations. Never edit one that has been applied; add a new one.
- `com.sharecamera.auth` — login, token issue / refresh, bearer check, Kakao unlink / Apple revocation (`ProviderAccountClient`, `ProviderUnlinkService`)
- `com.sharecamera.user` — profile, devices, withdrawal
- `com.sharecamera.room`, `invite`, `gathering` — rooms, invite links (API, landing page, app link files), gatherings
- `com.sharecamera.photo` — upload flow, album, hearts, removal (`PhotoRemover` is the only code that removes photos), daily jobs
- `com.sharecamera.storage` — presigned URLs, existence check, the file deletion job (the only code that deletes files)
- `com.sharecamera.subscription` — per-person subscriptions, which rooms they cover (`RoomCoverage`), RevenueCat webhook and reconciliation, expiry
- `com.sharecamera.backup` — beta database export
- `com.sharecamera.push` — notification kinds, batching, FCM sender
- `com.sharecamera.report`, `block` — reports (operator is notified at once) and blocks
- `com.sharecamera.local` — local preview helpers, active only with the Spring profile `local`
- `com.sharecamera.config` — typed configuration
