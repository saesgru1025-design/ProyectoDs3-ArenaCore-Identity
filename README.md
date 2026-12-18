# ArenaCore - Identity Service

Microservicio de Identidad y Seguridad: usuarios, roles RBAC, auditoría, autorizaciones excepcionales, emisión de JWT RS256, JWKS (`/.well-known/jwks.json`) y tokens `SERVICE_INTERNAL`.

Es la fuente de verdad de este microservicio y es autocontenido: incluye su código, `Dockerfile`, `pom.xml`, migraciones Flyway, script de inicialización de su base de datos y su propio `docker-compose.yml`.

## Especificaciones técnicas

| Elemento | Valor |
| --- | --- |
| Java | 21 |
| Framework | Spring Boot 3.5.14 |
| Puerto de la app | `8081` |
| Base de datos | PostgreSQL 16 — `db_identity` (puerto host `55431`) |
| Migraciones Flyway | `V1`–`V3` |
| Healthcheck | `GET /actuator/health` |
| Contrato API | [openapi.yaml](./openapi.yaml) |
| Red Docker compartida | `arenacore-net` (externa) |

## Ejecución aislada (servicio + su BD)

Requisitos: Docker Engine y Docker Compose v2.20+ (o Podman con proveedor Compose).

```bash
# Una sola vez en el host: red compartida para que los 4 servicios se resuelvan por hostname
docker network create arenacore-net

# Opcional: personalizar puertos/credenciales (los defaults funcionan sin .env)
cp .env.example .env

docker compose up --build -d
docker compose ps
curl http://localhost:8081/actuator/health
```

Detener sin borrar datos:

```bash
docker compose down
```

Detener y borrar datos y la clave RSA persistida (arranque limpio):

```bash
docker compose down -v
```

Al arrancar, el contenedor de PostgreSQL ejecuta `docker/postgres/init-identity.sh`, que crea los roles `identity_migrator` (Flyway) e `identity_app` (JPA) con las credenciales recibidas por variables de entorno y aplica los permisos. Flyway ejecuta las migraciones `V1`–`V3` automáticamente al iniciar la aplicación.

### Ejecución con los otros servicios

Cuando los 4 repos standalone están levantados sobre `arenacore-net`, los servicios se resuelven por los hostnames `identity-service`, `courts-service`, `equipment-service`, `billing-service` y `db-identity`, `db-courts`, `db-equipment`, `db-billing`.

Identity no realiza llamadas salientes a otros servicios; Courts y Equipment obtienen tokens `SERVICE_INTERNAL` llamando a `POST http://identity-service:8081/api/auth/service-token`.

> Para levantar los 4 servicios juntos usa el Umbrella Workspace (`ProyectoDs3-ArenaCore`). No ejecutes a la vez el compose de este repo y el del Umbrella: los nombres de contenedor y puertos son fijos y colisionarían.

## Variables de entorno

Copia `.env.example` a `.env` (nunca versiones `.env`). Todos tienen valores por defecto en `docker-compose.yml` para funcionar sin `.env`.

| Variable | Default | Uso |
| --- | --- | --- |
| `IDENTITY_PORT` | `8081` | Puerto host → 8081 del contenedor |
| `DB_IDENTITY_PORT` | `55431` | Puerto host → 5432 del contenedor PostgreSQL |
| `POSTGRES_SUPERUSER` / `POSTGRES_SUPERUSER_PASSWORD` | `postgres` / `arenacore_pg_root` | Usuario maestro de inicialización de PostgreSQL |
| `IDENTITY_MIGRATOR_USER` / `IDENTITY_MIGRATOR_PASSWORD` | `identity_migrator` / `identity_mig_pass` | Rol DDL usado por Flyway |
| `IDENTITY_APP_USER` / `IDENTITY_APP_PASSWORD` | `identity_app` / `identity_app_pass` | Rol de aplicación usado por JPA |
| `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD` | `admin@arenacore.local` / `Admin1234!` | Administrador inicial |
| `BOOTSTRAP_OPERATOR_EMAIL` / `BOOTSTRAP_OPERATOR_PASSWORD` | `operador@arenacore.local` / `Operador1234!` | Operador inicial |
| `INTERNAL_CLIENT_COURTS_SECRET` | `courts-internal-secret-2026` | Secreto del cliente `courts-service` |
| `INTERNAL_CLIENT_EQUIPMENT_SECRET` | `equipment-internal-secret-2026` | Secreto del cliente `equipment-service` |
| `INTERNAL_CLIENT_BILLING_SECRET` | `billing-internal-secret-2026` | Secreto del cliente `billing-service` |
| `ARENACORE_JWT_PRIVATE_KEY_PATH` | `/app/keys/jwt-private.pem` | Ruta de la clave RSA privada dentro del contenedor |
| `ARENACORE_JWT_PRIVATE_KEY` | vacío | Alternativa: PEM PKCS#8 de la clave privada en variable de entorno (no versionar) |
| `ARENACORE_JWT_KEY_ID` | vacío | `kid` explícito opcional; si está vacío se deriva de la clave |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Orígenes CORS permitidos (lista separada por comas) |

> **Secretos de servicio compartidos:** `INTERNAL_CLIENT_COURTS_SECRET` y `INTERNAL_CLIENT_EQUIPMENT_SECRET` deben coincidir exactamente con los configurados en los repos `ProyectoDs3-ArenaCore-Courts` y `ProyectoDs3-ArenaCore-Equipment`. Identity los sincroniza en cada arranque (`BootstrapRunner`) contra la tabla `service_clients`.

Los valores por defecto son solo para desarrollo local. Cámbialos antes de cualquier despliegue compartido.

## Clave RSA persistente

Identity firma los JWT RS256 con una clave RSA guardada en el volumen nombrado `identity_jwt_keys` (montado en `/app/keys`) o en la variable `ARENACORE_JWT_PRIVATE_KEY` (PEM PKCS#8):

- En el primer arranque, si no existe la clave, se genera una RSA de 2048 bits y se guarda en `ARENACORE_JWT_PRIVATE_KEY_PATH` con permisos `0600`.
- En arranques posteriores se carga la misma clave, por lo que el `kid` y la validez de los tokens sobreviven a reinicios y reinicios del contenedor.
- El `kid` se deriva del hash SHA-256 de la clave pública (`arenacore-<thumbprint>`) salvo que definas `ARENACORE_JWT_KEY_ID` explícitamente.
- La clave privada nunca se versiona (`.gitignore` excluye `*.pem`, `*.key`, `keys/` y `.env*`). Si borras el volumen (`docker compose down -v`) se generará una clave nueva y los JWT emitidos antes dejarán de validar.

## Pruebas

```bash
docker run --rm -v "$PWD":/app:Z -w /app maven:3.9-eclipse-temurin-21 mvn test
```

La suite incluye `JwtTokenServiceTest`, que valida la firma de tokens de usuario y de servicio, la publicación JWKS y la persistencia de la clave con `kid` estable entre reinicios.

## Solución de problemas

- **Red no encontrada:** ejecuta `docker network create arenacore-net`.
- **Fedora/SELinux:** los bind mounts del compose usan `:Z` para reetiquetar el contexto SELinux. Con Podman usa un proveedor Compose compatible (`podman compose` o `docker-compose`).
- **Conflicto de puertos:** ajusta `IDENTITY_PORT` o `DB_IDENTITY_PORT` en tu `.env` (el resto de servicios deben apuntar al nuevo puerto si cambias el de la app).
- **Cambios en `init-identity.sh` no se aplican:** los scripts de inicialización solo corren con el volumen de datos vacío; usa `docker compose down -v` y vuelve a subir.
