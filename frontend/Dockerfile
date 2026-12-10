FROM node:24-alpine AS build
WORKDIR /build
COPY package*.json ./
RUN npm ci
COPY angular.json tsconfig*.json ./
COPY src src
RUN mkdir -p public && npm run build

FROM caddy:2-alpine
RUN addgroup -S tracker && adduser -S -G tracker tracker && chown tracker:tracker /config /data
COPY Caddyfile.production /etc/caddy/Caddyfile
COPY --from=build /build/dist/manga-tracker/browser /srv
USER tracker
