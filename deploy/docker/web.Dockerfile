FROM node:24-bookworm-slim AS build
WORKDIR /src
COPY panoragate-ui/package.json panoragate-ui/package-lock.json ./
RUN npm ci
COPY panoragate-ui/ ./
RUN npm run build:prod

FROM nginx:stable-alpine
COPY deploy/docker/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist/ /usr/share/nginx/html/
