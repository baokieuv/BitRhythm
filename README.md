# BitRhythm

BitRhythm is a microservice-based music platform with a Spring Boot backend,
a Next.js web player, and infrastructure for authentication, catalog data,
notifications, object storage, caching, and event delivery.

The frontend is currently named **NextBeats**. It uses the backend gateway,
server-side API requests, Web Audio playback, and a persistent player UI.

## Repository overview

| Area | Technology | Purpose |
| --- | --- | --- |
| `frontend/` | Next.js 16.4 canary, React 19, TypeScript, Tailwind CSS | Web music player and server-side integration with the backend |
| `backend/gateway/` | Spring Boot 4.1.2, Spring Cloud Gateway MVC | Public API routing, JWT validation, rate limiting, retries, and circuit breakers |
| `backend/auth_service/` | Spring Boot 4.1.1, Spring Security, JJWT | Accounts, login, refresh/logout, email verification, password reset, RBAC, and JWKS |
| `backend/user_service/` | Spring Boot 4.1.1, MariaDB, Kafka, MinIO | Profiles, settings, avatars, follows, and user-related events |
| `backend/content_service/` | Spring Boot 4.0.0, MariaDB, Redis, Kafka, MinIO | Tracks, albums, artists, genres, playlists, library, search, discovery, uploads, and streaming |
| `backend/notification_service/` | Spring Boot 4.1.1, MariaDB, Kafka, Redis | Email and in-app notifications |
| `backend/core/` | Spring Boot library | Shared JAR published for use across services |
| `docker/` | Docker Compose, MariaDB, Redis, Kafka, MinIO, Mailpit | Local infrastructure and service definitions |
| `device/` | Reserved | Embedded or ESP32 client work |

## Implemented backend capabilities

### Authentication

- Registration and login
- Access and refresh tokens
- Logout and logout-all
- Email verification and password reset
- RS256 signing with a JWKS endpoint
- Role and permission administration
- Service tokens and token introspection

### Users

- User profile and settings
- Avatar upload through MinIO presigned URLs
- Follow and unfollow operations
- Follower and following lists

### Content

- Track, album, artist, and genre catalog
- Track lyrics and credits
- Public discovery, popular/trending data, and search
- Likes and saved albums
- Play history and play counters
- Playlists and playlist track ordering
- Artist studio uploads and publishing
- Presigned audio and cover upload URLs
- Short-lived presigned streaming URLs
- Content reports and administrative moderation

### Notifications

- Kafka-based notification commands
- Email and in-app notification delivery
- Redis-backed notification state
- Notification inbox and delivery-related administration

## Frontend capabilities

The Next.js frontend includes:

- Authentication screens
- Search and genre views
- Track discovery and favorites
- Album and playlist views
- Playlist creation and track management
- Listening history
- User profile views
- Responsive desktop/mobile navigation
- Theme selection
- Persistent audio playback

Frontend API calls are server-side and use `BACKEND_URL`
(default: `http://localhost:8080`) through `frontend/lib/backend.ts`.
There is no Prisma database setup required for the current frontend.

## Architecture

```mermaid
flowchart LR
    Browser[Next.js web player]
    Gateway[API Gateway]
    Auth[Auth Service]
    User[User Service]
    Content[Content Service]
    Notify[Notification Service]
    MariaDB[(MariaDB)]
    Redis[(Redis)]
    Kafka[(Kafka)]
    MinIO[(MinIO)]
    Mailpit[(Mailpit)]

    Browser --> Gateway
    Gateway --> Auth
    Gateway --> User
    Gateway --> Content
    Gateway --> Notify
    Auth --> MariaDB
    User --> MariaDB
    Content --> MariaDB
    Notify --> MariaDB
    Auth --> Redis
    User --> Redis
    Content --> Redis
    Notify --> Redis
    Auth --> Kafka
    User --> Kafka
    Content --> Kafka
    Notify --> Kafka
    User --> MinIO
    Content --> MinIO
    Notify --> Mailpit
```

The public gateway routes are:

| Gateway path | Upstream |
| --- | --- |
| `/api/auth/**` | Auth service |
| `/api/users/**` | User service |
| `/api/content/**` | Content service |
| `/api/notifications/**` | Notification service |
| `/api/notification/**` | Notification service alias |

The gateway configuration and service controllers should be kept in sync,
especially route prefixes. API integration is still under active development.

## Prerequisites

- Docker Desktop with Docker Compose v2
- Java 21
- Maven Wrapper included in each backend module
- Node.js
- pnpm 10
- OpenSSL for generating stable local RSA signing keys

## Local environment setup

Run Compose commands from `docker/`:

```powershell
cd D:\HUST\after_uni\BitRhythm\docker

Copy-Item .\env\shared.env.example .\env\shared.env
Copy-Item .\env\redis.env.example .\env\redis.env
Copy-Item .\env\minio.env.example .\env\minio.env
Copy-Item .\env\auth.env.example .\env\auth.env
Copy-Item .\env\gateway.env.example .\env\gateway.env
Copy-Item .\env\user.env.example .\env\user.env
Copy-Item .\env\content.env.example .\env\content.env
Copy-Item .\env\notification.env.example .\env\notification.env
Copy-Item .\env\.env.example .\env\.env
```

Edit copied files and replace every `change-me-*` value. Never commit real
credentials or private JWT keys.

Keep these values consistent:

- `auth.env:DB_PASSWORD` matches `auth.env:MARIADB_PASSWORD`
- `TOKEN_ISSUER` matches the JWT issuer used by validating services
- `shared.env:INTERNAL_API_KEY` is the same header key used across services
- Content and user MinIO credentials match `minio.env`

Leaving `JWT_PRIVATE_KEY` and `JWT_PUBLIC_KEY` empty in `auth.env` enables an
ephemeral local key pair. A restart of the auth service invalidates existing
tokens.

## Docker Compose

`docker/docker-compose.yml` is the repository's recommended entrypoint. Its
current includes are:

- `docker-compose.common.yml`
- `docker-compose.auth.yml`

The auth application block in `docker-compose.auth.yml` is currently
commented out, so the entrypoint starts shared infrastructure and the auth
database, but not the auth application container. Additional standalone
Compose files exist for:

- `docker-compose.user.yml`
- `docker-compose.content.yml`
- `docker-compose.notification.yml`
- `docker-compose.gateway.yml`

You can inspect the merge explicitly:

```powershell
cd D:\HUST\after_uni\BitRhythm\docker

docker compose `
  --env-file .\env\.env `
  -f .\docker-compose.common.yml `
  -f .\docker-compose.auth.yml `
  -f .\docker-compose.user.yml `
  -f .\docker-compose.content.yml `
  -f .\docker-compose.notification.yml `
  -f .\docker-compose.gateway.yml `
  config
```

The main entrypoint remains available for infrastructure-focused development:

```powershell
docker compose --env-file .\env\.env -f .\docker-compose.yml up -d
docker compose --env-file .\env\.env -f .\docker-compose.yml ps
```

To start or stop a named service:

```powershell
docker compose --env-file .\env\.env -f .\docker-compose.yml stop
docker compose --env-file .\env\.env -f .\docker-compose.yml down
```

See [`docker/DOCKER_SETUP.md`](docker/DOCKER_SETUP.md) for environment,
ports, health checks, persistence, and reset behavior.

## Running services with Maven

The backend modules are independent Maven projects. Java 21 is required.

```powershell
cd D:\HUST\after_uni\BitRhythm\backend\auth_service
.\mvnw.cmd spring-boot:run

cd D:\HUST\after_uni\BitRhythm\backend\gateway
.\mvnw.cmd spring-boot:run

cd D:\HUST\after_uni\BitRhythm\backend\user_service
.\mvnw.cmd spring-boot:run

cd D:\HUST\after_uni\BitRhythm\backend\content_service
.\mvnw.cmd spring-boot:run

cd D:\HUST\after_uni\BitRhythm\backend\notification_service
.\mvnw.cmd spring-boot:run
```

Run tests with:

```powershell
cd D:\HUST\after_uni\BitRhythm\backend\<module>
.\mvnw.cmd test
```

Replace `<module>` with `core`, `auth_service`, `gateway`, `user_service`,
`content_service`, or `notification_service`.

## Running the frontend

Create `frontend/.env.local`:

```dotenv
BACKEND_URL=http://localhost:8080
```

Then run:

```powershell
cd D:\HUST\after_uni\BitRhythm\frontend
pnpm install
pnpm dev
```

The frontend is served by Next.js on `http://localhost:3000`.

Available commands:

```powershell
pnpm dev
pnpm build
pnpm start
pnpm lint
pnpm test:e2e
```

Playwright browser dependencies may need to be installed before the first
end-to-end run:

```powershell
pnpm exec playwright install
```

## Default local endpoints

| Component | URL |
| --- | --- |
| Frontend | http://localhost:3000 |
| API gateway | http://localhost:8080 |
| Auth service | http://localhost:8081 |
| User service | http://localhost:8082 |
| Content service | http://localhost:8083 |
| Notification service | http://localhost:8084 |
| Mailpit | http://localhost:8025 |
| MinIO API | http://localhost:9000 |
| MinIO console | http://localhost:9001 |
| Redis | localhost:6379 |
| Kafka external listener | localhost:9094 |

## Storage and reset behavior

Docker Compose persists database, Kafka, Redis, and MinIO state. Removing
containers does not remove named volumes. To perform a full local reset:

```powershell
docker compose --env-file .\env\.env -f .\docker-compose.yml down -v
```

`down -v` permanently deletes named-volume data. The local `docker/minio_data`
directory is not removed by this command.

## Development status

- The auth, user, content, notification, and gateway services contain substantial
  implementation and test code.
- Docker service definitions exist for all backend modules.
- The default `docker-compose.yml` currently includes only common infrastructure
  and the auth database.
- Full-stack Compose startup still requires the compose definitions and
  environment variables to be aligned.
- The ESP32 or embedded player area is reserved but not implemented.
- Frontend routes and gateway route prefixes are still under integration.

## License

The frontend is licensed under the [MIT License](frontend/LICENSE). A license
has not been declared for the backend or repository root.
