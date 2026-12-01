# Build the static bundle, then serve it with nginx, which also proxies /api to Spring.
FROM node:25-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# nginx 1.30 is the current stable line (older lines stop getting security rebuilds). apk upgrade picks up Alpine
# security fixes published after the base image was built; the Trivy scan in CI checks the result.
FROM nginx:1.31-alpine
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
