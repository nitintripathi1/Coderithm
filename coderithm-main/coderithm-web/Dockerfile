# Build stage
FROM node:22-alpine AS build
WORKDIR /app

COPY coderithm-web/package*.json ./
RUN npm ci

COPY coderithm-web/ ./
RUN npm run build

# Runtime stage
FROM nginx:1.27-alpine
COPY coderithm-web/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]
