FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY . .
ARG UNIBIO_BUILD_MODE=production
ARG UNIBIO_FRONTEND_BATCH=false
RUN if [ "$UNIBIO_BUILD_MODE" = "mock" ]; then UNIBIO_FRONTEND_BATCH="$UNIBIO_FRONTEND_BATCH" npm run build:mock; else npm run build; fi

FROM nginx:1.28-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/ /usr/share/nginx/html/
