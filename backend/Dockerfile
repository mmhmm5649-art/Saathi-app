FROM node:20-alpine

WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci --omit=dev

COPY server.js voiceService.js vexylTtsProvider.js geminiService.js securityMiddleware.js ./

ENV NODE_ENV=production
ENV PORT=8080
ENV REQUIRE_HTTPS=true

EXPOSE 8080

CMD ["npm", "start"]
