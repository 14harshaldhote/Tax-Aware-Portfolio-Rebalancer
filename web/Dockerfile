# Build the static bundle, then serve it with nginx, which also proxies /api to Spring.
FROM node:25-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# nginx 1.30 is the current stable line (older lines stop getting security rebuilds). apk upgrade picks up Alpine
# security fixes published after the base image was built; the Trivy scan in CI checks the result.
# Its OpenSSL (3.5) has ML-KEM, so nginx can offer the X25519MLKEM768 key exchange (see nginx.conf).
FROM nginx:1.31-alpine
RUN apk upgrade --no-cache && apk add --no-cache openssl
# A template: the image fills in PUBLIC_HTTPS_PORT, the port browsers use for HTTPS, at start-up.
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY tls-selfsigned.sh /docker-entrypoint.d/05-tls-selfsigned.sh
COPY --from=build /app/dist /usr/share/nginx/html
ENV PUBLIC_HTTPS_PORT=443 \
    PUBLIC_TLS_GROUPS=X25519MLKEM768:X25519:secp256r1:secp384r1
EXPOSE 80 443
