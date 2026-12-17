# ---- Build stage: produce the static React bundle ----
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

# ---- Runtime stage: Caddy serves the bundle, terminates HTTPS and proxies to the backend ----
FROM caddy:2
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /src/dist /srv
