# ─── Stage 1: Build ──────────────────────────────────────────────────────────
#
# node:20-alpine is the official Node.js image on Alpine Linux.
# Alpine uses musl libc and busybox, keeping the image tiny (~170 MB).
# This stage runs "npm run build" which invokes Vite to bundle the React app
# into static files (HTML, JS, CSS) under /app/dist.
FROM node:20-alpine AS builder

WORKDIR /app

# Copy package files first — same layer-caching trick as the backend Dockerfile.
# node_modules won't change between builds if package.json is unchanged.
COPY package.json package-lock.json ./
RUN npm ci --silent

# Copy source and build
COPY . .
RUN npm run build

# ─── Stage 2: Runtime ────────────────────────────────────────────────────────
#
# nginx:alpine is ~25 MB — far smaller than shipping a Node.js runtime.
# We only need Nginx to serve the static files produced by Stage 1.
# No Node, no npm, no source code ends up in the final image.
FROM nginx:alpine

# Remove the default Nginx welcome page
RUN rm -rf /usr/share/nginx/html/*

# Copy built static assets from Stage 1
COPY --from=builder /app/dist /usr/share/nginx/html

# Copy our custom Nginx config (replaces the default /etc/nginx/conf.d/default.conf)
COPY nginx.conf /etc/nginx/conf.d/default.conf

EXPOSE 80

# Nginx starts in daemon mode by default, which exits immediately in Docker.
# "daemon off" keeps the process in the foreground so Docker sees it as running.
CMD ["nginx", "-g", "daemon off;"]
