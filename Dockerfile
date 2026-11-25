# Frontend image for https://domaines.gov.mr
# Builds the React app, then serves it with nginx, which also proxies /api to the backend container.

FROM node:20-alpine AS build

WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY . .

# The site calls the API on its own domain (/api), proxied by nginx below.
ENV REACT_APP_API_URL=/api \
    GENERATE_SOURCEMAP=false
RUN npm run build

FROM nginx:1.27-alpine

COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/build /usr/share/nginx/html

EXPOSE 80
