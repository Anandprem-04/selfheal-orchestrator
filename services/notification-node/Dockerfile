# notification-node: Node.js 22 worker, run as the non-root "node" user.
FROM node:22-alpine
ENV NODE_ENV=production
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev
COPY src ./src
USER node
# Exec form: Node receives SIGTERM directly and stops cleanly (checklist C-09)
CMD ["node", "src/worker.js"]
