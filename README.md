# ArenaCore - Identity Service

Microservicio de Identidad y Seguridad: usuarios, roles RBAC, auditoria, autorizaciones excepcionales, emision de JWT RS256, JWKS (/.well-known/jwks.json) y tokens SERVICE_INTERNAL.

## Especificaciones Técnicas
- **Java:** 21
- **Framework:** Spring Boot 3.5.14
- **Puerto:** `8081`
- **Base de datos:** PostgreSQL 16 — `db_identity (puerto host 55431)`
- **Migraciones Flyway:** `V1-V3`
- **Contrato API:** ver [openapi.yaml](./openapi.yaml)

## Construcción y Ejecución con Docker

```bash
docker build -t arenacore-identity-service .
```

Para levantar toda la arquitectura completa (4 microservicios + 4 bases PostgreSQL 16), usar el repositorio orquestador principal: `ProyectoDs3-ArenaCore`.