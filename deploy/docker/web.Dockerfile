FROM node:24-bookworm-slim AS build
WORKDIR /src/panoragate-ui
COPY panoragate-ui/package.json panoragate-ui/package-lock.json ./
RUN npm ci
COPY panoragate-ui/ ./
COPY LICENSE /src/LICENSE
COPY LICENSES/RuoYi-MIT.txt /src/LICENSES/RuoYi-MIT.txt
RUN npm run build:prod

FROM nginx:stable-alpine
COPY deploy/docker/nginx.conf /etc/nginx/conf.d/default.conf
COPY deploy/docker/nginx/ /etc/nginx/panoragate/
COPY --from=build /src/panoragate-ui/dist/ /usr/share/nginx/html/
