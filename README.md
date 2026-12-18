# ArenaCore — Identity Service

Microservicio de **Identidad, Autenticación, Autorización (RBAC) y Auditoría de Seguridad** de la plataforma **ArenaCore**.

Es la única fuente de verdad para las cuentas de usuario, los roles, la emisión de tokens **JWT RS256** (tanto de usuario como técnicos entre microservicios), la publicación de la clave pública mediante **JWKS** (`/.well-known/jwks.json`), el registro de auditoría de seguridad y el flujo de aprobaciones excepcionales que los demás servicios consultan.

Este repositorio es autocontenido: incluye el código fuente, `Dockerfile`, `pom.xml`, migraciones Flyway, script de inicialización de PostgreSQL, contrato OpenAPI y su propio `docker-compose.yml`.

---

## ¿Qué hace este microservicio?

1. **Autenticación y registro de usuarios**
   - Permite el registro público de clientes/capitanes (`ROLE_CLIENTE`) y el inicio de sesión por correo y contraseña (hasheada con **BCrypt**).
   - Emite tokens **JWT firmados con RS256** (`token_type: "USER"`) con vigencia por defecto de **8 horas** (`28800 s`), incluyendo `sub` (UUID del usuario), `email`, `nombreCompleto`, `roles` e `iss` (`arenacore-identity`).
   - Rechaza el acceso a usuarios marcados como inactivos (`403`) o con credenciales inválidas (`401`).
2. **Emisión de tokens técnicos entre microservicios (`SERVICE_INTERNAL`)**
   - Autentica clientes internos registrados en `service_clients` (`courts-service`, `equipment-service`, `billing-service`) mediante `clientId` y `clientSecret`.
   - Emite JWT técnicos (`token_type: "SERVICE_INTERNAL"`, rol `ROLE_SERVICE_INTERNAL`) con vigencia por defecto de **1 hora** (`3600 s`).
   - Los demás microservicios presentan este token para consumir rutas `/internal/v1/**`.
3. **Publicación JWKS (Open Host Service)**
   - Expone la clave pública RSA vigente en `GET /.well-known/jwks.json` para que `Courts`, `Equipment` y `Billing` validen firmas JWT de forma autónoma y *stateless*, sin consultar la base de datos de Identity en cada petición.
4. **Gestión de usuarios y roles RBAC**
   - Permite al `ADMINISTRADOR` crear usuarios internos, listar/consultar cuentas, activar o desactivar usuarios y reemplazar sus roles (`ROLE_ADMINISTRADOR`, `ROLE_OPERADOR`, `ROLE_CLIENTE`).
5. **Autorizaciones excepcionales**
   - Gestiona solicitudes de autorización para casos especiales (por ejemplo, exonerar el cargo del 30% por cancelación tardía en `Courts`).
   - Un `OPERADOR` o `ADMINISTRADOR` solicita la autorización (`PENDIENTE`); solo un `ADMINISTRADOR` puede aprobarla (`APROBADA`) o rechazarla (`RECHAZADA`).
   - `Courts` verifica el estado por el endpoint interno `GET /internal/v1/autorizaciones/{id}`.
6. **Auditoría de seguridad**
   - Registra eventos relevantes en `auditoria_seguridad` junto con actor, correo/cliente e IP de origen: `LOGIN_EXITOSO`, `LOGIN_FALLIDO`, `USUARIO_CREADO`, `ROLES_ACTUALIZADOS`, `ESTADO_USUARIO_ACTUALIZADO`, `SERVICE_TOKEN_EMITIDO`, `SERVICE_TOKEN_RECHAZADO`, `AUTORIZACION_SOLICITADA`, `AUTORIZACION_APROBADA` y `AUTORIZACION_RECHAZADA`.

### ¿Qué NO hace?

- No gestiona sedes, canchas, reservas ni sesiones de juego (responsabilidad de `Courts`).
- No controla inventario ni préstamos de implementos (responsabilidad de `Equipment`).
- No calcula tarifas, liquidaciones, pagos ni caja (responsabilidad de `Billing`).
- No realiza llamadas HTTP salientes hacia otros microservicios.

---

## Arquitectura y comunicación

```mermaid
flowchart LR
    Client["Cliente / Frontend"] -->|"POST /api/auth/*<br/>GET/POST/PATCH /api/*"| ID["Identity Service (:8081)"]
    Courts["Courts Service (:8080)"] -->|"GET /.well-known/jwks.json<br/>POST /api/auth/service-token<br/>GET /internal/v1/autorizaciones/{id}"| ID
    Equip["Equipment Service (:8082)"] -->|"GET /.well-known/jwks.json<br/>POST /api/auth/service-token"| ID
    Bill["Billing Service (:8083)"] -->|"GET /.well-known/jwks.json"| ID
    ID --> DB[("PostgreSQL db_identity (:55431)")]
    ID --> Keys[("Volumen identity_jwt_keys<br/>/app/keys/jwt-private.pem")]
```

---

## Endpoints principales

Contrato completo: [openapi.yaml](./openapi.yaml).

### Autenticación y JWKS

| Método | Ruta | Acceso | Descripción |
| --- | --- | --- | --- |
| `GET` | `/.well-known/jwks.json` | Público | Publica el conjunto JWKS con la clave pública RSA vigente para validar JWT |
| `POST` | `/api/auth/login` | Público | Inicia sesión y devuelve JWT RS256 (`USER`) + perfil del usuario |
| `POST` | `/api/auth/register` | Público | Registra un cliente nuevo con rol `ROLE_CLIENTE` y devuelve su JWT |
| `POST` | `/api/auth/service-token` | Público (valida `clientId`/`clientSecret`) | Emite un token técnico `SERVICE_INTERNAL` para comunicación entre servicios |
| `GET` | `/api/auth/me` | Autenticado | Devuelve los datos del usuario asociado al token actual |
| `GET` | `/actuator/health` | Público | Estado de salud del servicio y conexión a PostgreSQL |
| `GET` | `/actuator/info` | Público | Información básica de la aplicación |

### Usuarios y roles (RBAC)

| Método | Ruta | Acceso | Descripción |
| --- | --- | --- | --- |
| `POST` | `/api/users` | `ADMINISTRADOR` | Crea un usuario con uno o varios roles |
| `GET` | `/api/users` | `ADMINISTRADOR` | Lista todos los usuarios registrados |
| `GET` | `/api/users/{id}` | `ADMINISTRADOR` | Consulta el detalle de un usuario por UUID |
| `PATCH` | `/api/users/{id}/estado` | `ADMINISTRADOR` | Activa o desactiva un usuario (`activo: true/false`) |
| `GET` | `/api/roles` | `ADMINISTRADOR` | Lista el catálogo de roles disponibles |
| `PUT` | `/api/users/{id}/roles` | `ADMINISTRADOR` | Reemplaza los roles asignados a un usuario |

### Autorizaciones excepcionales

| Método | Ruta | Acceso | Descripción |
| --- | --- | --- | --- |
| `POST` | `/api/autorizaciones` | `OPERADOR`, `ADMINISTRADOR` | Crea una solicitud en estado `PENDIENTE` asociada a una referencia externa |
| `GET` | `/api/autorizaciones` | `OPERADOR`, `ADMINISTRADOR` | Lista solicitudes (filtrable opcionalmente por `estado`) |
| `POST` | `/api/autorizaciones/{id}/aprobar` | `ADMINISTRADOR` | Marca la solicitud como `APROBADA` y registra observación y aprobador |
| `POST` | `/api/autorizaciones/{id}/rechazar` | `ADMINISTRADOR` | Marca la solicitud como `RECHAZADA` y registra observación y aprobador |
| `GET` | `/internal/v1/autorizaciones/{id}` | `SERVICE_INTERNAL` | Consulta interna usada por `Courts` para validar exoneraciones |

> Todas las rutas `/internal/v1/**` exigen **doble validación**: autoridad `ROLE_SERVICE_INTERNAL` y claim `token_type = "SERVICE_INTERNAL"`. Un JWT de usuario es rechazado con `403`.

---

## Modelo de datos (PostgreSQL + Flyway)

Al arrancar el contenedor de PostgreSQL, `docker/postgres/init-identity.sh` crea dos roles separados: `identity_migrator` (DDL para Flyway) e `identity_app` (solo DML para JPA). Flyway ejecuta `V1`–`V3` automáticamente al iniciar la app.

| Migración | Tabla | Propósito |
| --- | --- | --- |
| `V1` | `roles` | Catálogo de roles RBAC |
| `V1` | `usuarios` | Cuentas de usuario (correo, nombre, teléfono, hash BCrypt, estado `activo`) |
| `V1` | `usuario_roles` | Relación N:M entre usuarios y roles |
| `V1` | `identity_bootstrap_lock` | Control de concurrencia para la inicialización de arranque |
| `V2` | `autorizaciones_excepcionales` | Solicitudes y resoluciones (`PENDIENTE`, `APROBADA`, `RECHAZADA`) |
| `V2` | `auditoria_seguridad` | Registro de eventos de autenticación, cambios RBAC y autorizaciones |
| `V3` | `service_clients` | Clientes técnicos autorizados para solicitar tokens `SERVICE_INTERNAL` |

**Datos iniciales sembrados (`V3` + `BootstrapRunner`):**
- Roles: `ROLE_ADMINISTRADOR`, `ROLE_OPERADOR`, `ROLE_CLIENTE`.
- Usuarios iniciales configurables por variables de entorno (`admin@arenacore.local` y `operador@arenacore.local` por defecto).
- Clientes internos sincronizados en cada arranque contra `service_clients` usando `INTERNAL_CLIENT_COURTS_SECRET`, `INTERNAL_CLIENT_EQUIPMENT_SECRET` e `INTERNAL_CLIENT_BILLING_SECRET`.

---

## Especificaciones técnicas

| Elemento | Valor |
| --- | --- |
| Java | 21 |
| Framework | Spring Boot 3.5.14 (`spring-boot-starter-web`, `data-jpa`, `security`, `oauth2-resource-server`, `validation`, `actuator`) |
| Puerto de la app | `8081` |
| Base de datos | PostgreSQL 16 — `db_identity` (puerto host `55431`) |
| Migraciones Flyway | `V1`–`V3` |
| Healthcheck | `GET /actuator/health` |
| Contrato API | [openapi.yaml](./openapi.yaml) |
| Red Docker compartida | `arenacore-net` (externa) |

---

## Clave RSA persistente

Identity firma los JWT RS256 con una clave RSA de 2048 bits gestionada por `RsaKeyProvider` y guardada en el volumen nombrado `identity_jwt_keys` (montado en `/app/keys`) o leída desde `ARENACORE_JWT_PRIVATE_KEY` (PEM PKCS#8):

- En el primer arranque, si no existe el archivo, genera la clave en `ARENACORE_JWT_PRIVATE_KEY_PATH` con permisos `0600`.
- En arranques posteriores reutiliza la misma clave, manteniendo el `kid` y la validez de los tokens existentes.
- El `kid` se deriva del hash SHA-256 de la clave pública (`arenacore-<thumbprint>`) salvo que definas `ARENACORE_JWT_KEY_ID`.
- La clave privada nunca se versiona (`.gitignore` excluye `*.pem`, `*.key`, `keys/` y `.env*`). Si borras el volumen (`docker compose down -v`), se genera una clave nueva y los JWT previos dejan de validar.

---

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

### Ejecución con los otros servicios

Cuando los 4 repos standalone están levantados sobre `arenacore-net`, los servicios se resuelven por `identity-service`, `courts-service`, `equipment-service`, `billing-service` y `db-identity`, `db-courts`, `db-equipment`, `db-billing`.

> Para levantar los servicios juntos usa el Umbrella Workspace (`ProyectoDs3-ArenaCore`). No ejecutes a la vez el compose de este repo y el del Umbrella: los nombres de contenedor y puertos son fijos y colisionarían.

---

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
| `ARENACORE_JWT_PRIVATE_KEY` | vacío | Alternativa: PEM PKCS#8 en variable de entorno (no versionar) |
| `ARENACORE_JWT_KEY_ID` | vacío | `kid` explícito opcional; si está vacío se deriva de la clave |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Orígenes CORS permitidos (lista separada por comas) |

> **Secretos de servicio compartidos:** `INTERNAL_CLIENT_COURTS_SECRET` y `INTERNAL_CLIENT_EQUIPMENT_SECRET` deben coincidir exactamente con los configurados en `ProyectoDs3-ArenaCore-Courts` y `ProyectoDs3-ArenaCore-Equipment`. Identity sincroniza los hashes contra `service_clients` en cada arranque.

Los valores por defecto son solo para desarrollo local. Cámbialos antes de cualquier despliegue compartido.

---

## Pruebas

```bash
docker run --rm -v "$PWD":/app:Z -w /app maven:3.9-eclipse-temurin-21 mvn test
```

Clase de prueba actual: `JwtTokenServiceTest`:
- `shouldSignUserAndServiceTokensWithRs256AndValidateAgainstJwks`: verifica la firma RS256 de tokens de usuario y de servicio y su validación contra el JWKS publicado.
- `shouldPersistRsaKeyAndKeepStableKidAcrossRestarts`: verifica que la clave RSA persiste en disco y conserva el mismo `kid` entre reinicios.

---

## Solución de problemas

- **Red no encontrada:** ejecuta `docker network create arenacore-net`.
- **Fedora/SELinux:** los bind mounts del compose usan `:Z` para reetiquetar el contexto SELinux. Con Podman usa un proveedor Compose compatible (`podman compose` o `docker-compose`).
- **Conflicto de puertos:** ajusta `IDENTITY_PORT` o `DB_IDENTITY_PORT` en tu `.env` (si cambias `IDENTITY_PORT`, actualiza las URLs en los demás servicios).
- **Cambios en `init-identity.sh` no se aplican:** los scripts de inicialización solo corren con el volumen de datos vacío; usa `docker compose down -v` y vuelve a subir.
