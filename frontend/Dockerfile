ARG SOURCE=compile
FROM node:24.20.0-alpine AS compile
WORKDIR /build
COPY package*.json .
RUN --mount=type=cache,target=/root/.npm npm ci
COPY . .
RUN npm run build
FROM scratch AS packaged
COPY dist/ /build/dist/
FROM ${SOURCE} AS artifact
FROM nginx:stable-alpine@sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce
COPY nginx.conf /etc/nginx/nginx.conf
COPY --from=artifact /build/dist/ /srv/folio/
USER 101:101
EXPOSE 8080
ENTRYPOINT ["nginx","-g","daemon off;"]
