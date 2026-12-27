# syntax=docker/dockerfile:1
# Build context: the repository's app/ directory.

# ---- build: the static web export. EXPO_PUBLIC_* values are baked into the files. ----
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
ARG EXPO_PUBLIC_API_BASE_URL
ARG EXPO_PUBLIC_KAKAO_CLIENT_ID
ARG EXPO_PUBLIC_SUPPORT_CONTACT
ARG EXPO_PUBLIC_PRIVACY_URL
ARG EXPO_PUBLIC_TERMS_URL
# Fails the build if a development-only address slipped into the export.
RUN npm run build && ! grep -rq "/v1/dev" dist

# ---- run: Caddy with the files ----
FROM caddy:2-alpine
COPY --from=build /src/dist /srv
