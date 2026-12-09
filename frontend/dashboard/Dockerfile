# dashboard - TASK-165.
#
# BUILD THIS FROM ITS OWN DIRECTORY, NOT THE REPOSITORY ROOT:
#
#     docker build -t ministore/dashboard-web frontend/dashboard
#
# The root `.dockerignore` excludes `frontend/` - no backend image needs 145 MB
# of it - so a root-context build fails with "/frontend/dashboard/package.json:
# not found" having transferred 2 B of context. Probed, not assumed. TASK-166's
# Compose must therefore set `context: ./frontend/dashboard`.

# ---------------------------------------------------------------------------
# Build stage
# ---------------------------------------------------------------------------
# Node 24 to match CI's setup-node pin (TASK-163), so a container build and a
# CI build cannot disagree about the toolchain.
FROM node:24-alpine AS build

WORKDIR /app

# Lockfile first: this layer survives any source-only change, and `npm ci`
# installs exactly the lockfile and fails if package.json disagrees with it.
COPY package.json package-lock.json ./
RUN npm ci

COPY . .

# The production configuration, which is the default for both apps and the one
# carrying the bundle budgets - so a budget ERROR fails the image build. Note
# that a failed Angular build leaves the output directory EMPTY rather than
# stale (measured), so there is no danger of shipping the previous build.
RUN npm run build

# ---------------------------------------------------------------------------
# Runtime stage
# ---------------------------------------------------------------------------
# nginx-unprivileged rather than stock nginx, so this image is non-root like
# the eleven backend ones (TASK-164). It runs as uid 101 and listens on 8080.
FROM nginxinc/nginx-unprivileged:1.29-alpine AS runtime

# THE OUTPUT PATH IS dist/<project>/browser, NOT dist/<project> - that is the
# Angular application builder's layout, measured on both apps. Copying the
# parent would serve a directory holding a `browser/` subdirectory and no
# index.html at the root, so EVERY request 404s while the build and this COPY
# both succeed.
COPY --from=build /app/dist/dashboard/browser/ /usr/share/nginx/html/

# A template, not a conf: the entrypoint expands it so one image serves
# development, Compose and a cluster. The filter list is explicit so nginx's
# own $uri, $host and $remote_addr are left alone.
COPY nginx.conf.template /etc/nginx/templates/default.conf.template

# NGINX_ENTRYPOINT_LOCAL_RESOLVERS is an OPT-IN and the mechanism is SILENT
# without it: 15-local-resolvers.envsh opens with
#   [ "${NGINX_ENTRYPOINT_LOCAL_RESOLVERS:-}" ] || return 0
# so unless it is set the script returns before exporting anything, envsubst
# leaves the literal text ${NGINX_LOCAL_RESOLVERS} in the config, and nginx
# dies with "host not found in resolver". Measured, not inferred.
#
# It derives the resolver from /etc/resolv.conf, which is what makes this
# portable: hard-coding Docker's embedded 127.0.0.11 works only on a
# user-defined network (this machine's resolv.conf says 192.168.65.7) and not
# in Kubernetes at all.
ENV GATEWAY_HOST=api-gateway \
    GATEWAY_PORT=8090 \
    NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
    NGINX_ENVSUBST_FILTER='(GATEWAY_|NGINX_LOCAL_RESOLVERS)'

EXPOSE 8080

# No ENTRYPOINT or CMD: the base image's own entrypoint runs the template
# expansion in /docker-entrypoint.d/ and then execs nginx. Overriding it is the
# usual way the expansion silently never happens.
