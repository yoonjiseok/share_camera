# server

Spring Boot API for the photo-gathering app (temporary name `sharecamera`).
The binding spec is `../CLAUDE.md`. The API contract is `openapi.yaml`; the app generates its types from it.

Current scope ("뼈대" phase): login, rooms, invite links, gathering start / end / auto-close.

## Requirements

- Java 21 (the Gradle wrapper downloads Gradle itself)
- PostgreSQL 16
- Docker, for the tests only (Testcontainers starts a real PostgreSQL)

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

## Commands

```sh
./gradlew bootRun   # start (needs the environment variables above)
./gradlew test      # tests (needs a running Docker daemon)
./gradlew build     # compile + tests + jar
```

Without a local JDK, the same should be runnable in a container (this command has not been verified yet):

```sh
docker run --rm \
  -v "$PWD":/work -w /work \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  gradle:8.14.3-jdk21 gradle test
```

## Layout

- `src/main/resources/db/migration` — Flyway migrations. Never edit one that has been applied; add a new one.
- `com.sharecamera.auth` — login, token issue / refresh, bearer check
- `com.sharecamera.user` — profile, devices, withdrawal
- `com.sharecamera.room`, `invite`, `gathering` — the skeleton features
- `com.sharecamera.config` — typed configuration
