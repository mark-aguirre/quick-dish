FROM node:24-alpine AS build
RUN corepack enable && corepack prepare pnpm@12.21.0 --activate
WORKDIR /workspace
COPY . .
RUN pnpm install --frozen-lockfile
RUN pnpm --filter @quickdish/customer-web build

FROM node:24-alpine
RUN addgroup -S quickdish && adduser -S -G quickdish -u 10001 quickdish
WORKDIR /app
ENV NODE_ENV=production PORT=3000 HOSTNAME=0.0.0.0
COPY --from=build --chown=quickdish:quickdish /workspace/apps/customer-web/.next/standalone ./
COPY --from=build --chown=quickdish:quickdish /workspace/apps/customer-web/.next/static ./apps/customer-web/.next/static
COPY --from=build --chown=quickdish:quickdish /workspace/apps/customer-web/public ./apps/customer-web/public
USER 10001:10001
EXPOSE 3000
CMD ["node","apps/customer-web/server.js"]
