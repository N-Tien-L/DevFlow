# Module Boundaries & Architecture Rules — DevFlow

This rule enforces the modular monolith boundaries documented in `docs/ARCHITECTURE.md` (Sections 2, 4, and 10). It is enforced both by policy and automated build-time tasks.

---

## 1. Core Principles

DevFlow retains the modular monolith as an isolated comparison harness during the T-085 split.

- **Modules:** `auth`, `board`, `gitci`, `ai`, `notification`
- **Shared Kernel:** `common`
- **Runners:** comparison `app`, five `service-*` owners and `gateway`

The primary goal of this architecture is to keep domain boundaries clean so that services could easily be extracted into standalone microservices in the future if scale demands it, without rewriting core business logic.

---

## 2. Dependency Matrix (Build-time Enforced)

The Gradle build strictly checks these dependency rules:

| Subproject | Allowed Dependencies | Prohibited Dependencies |
|---|---|---|
| `:common` | None | Any module |
| `:<module>-api` | `:common` only | Any `-impl`, other `-api`, `:app` |
| `:<module>-impl` | `:common`, its own `:<module>-api`, other modules' `:<module>-api` | **ANY other module's `-impl`** |
| `:app` | All domain APIs and implementations | Split databases and deployables |
| `:service-X` | `:common`, own implementation and approved APIs | Other implementations and runners |
| `:gateway` | Transport, security and management infrastructure | Project dependencies, persistence libraries and migrations |

Check compile and runtime classpaths. Shared sources under `backend/split/` may
not import domain code. Only the owner entry point may reference its own implementation.
The in-process patterns below apply inside a process. Follow T-085 design sections
2 and 4 across processes.

> [!WARNING]
> Adding an `implementation(project(":<module>-impl"))` dependency into another module's `build.gradle.kts` will cause `./gradlew :verifyModuleBoundaries` and `./gradlew check` to immediately FAIL the build.

---

## 3. Package & Import Isolation Rules

1. **No Internal Package Cross-Imports:**
   - Code in `io.devflow.board.internal.*` MUST NEVER import classes from `io.devflow.gitci.internal.*` or `io.devflow.auth.internal.*`.
   - Any class placed in an `.internal.` package is strictly private to that Gradle module.

2. **No Cross-Module Database/JPA Sharing:**
   - A module must NEVER inject or use a `Repository` belonging to another module.
   - A module must NEVER declare JPA `@ManyToOne`, `@OneToMany`, or foreign keys referencing an `@Entity` in another module.
   - Entity references across modules must be stored as raw IDs (`UUID userId`, `UUID boardId`, `UUID taskId`).

3. **Table Ownership:**
   - Each module strictly owns its tables. The authoritative list is `docs/ARCHITECTURE.md` Section 6 (Data layer) and `docs/DATABASE_DESIGN.md` Section 3; check there (or the Flyway migrations) before touching a table.

---

## 4. Cross-Module Communication

All inter-module interactions must follow one of these patterns:

### Pattern A: Asynchronous / Event-Driven (Standard & Preferred)
- Cross-module coordination is achieved via Spring's `ApplicationEventPublisher`.
- Events are `final` classes in `:common` (`io.devflow.common.event.*`) that **implement the `DevFlowEvent` interface** (`eventType()`, `occurredAt()`); there is no `source` argument.
- The publisher module fires the event:
  ```java
  eventPublisher.publishEvent(new TaskCreatedEvent(/* validated payload fields */));
  ```
- The consumer module listens after the publisher's transaction commits:
  ```java
  @Component
  public class NotificationEventListeners {
      @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
      public void onTaskCreated(TaskCreatedEvent event) {
          // Send notification...
      }
  }
  ```

- Cleanup of a deleted task or workspace joins the deleting transaction instead: `task.references_removed` (Board) and `workspace.deleted` (Auth) are consumed by a plain `@EventListener` with `@Transactional(propagation = MANDATORY)`, so the rows go (or stay) with the deletion.
- Events whose loss would corrupt another module's state go through a durable outbox written in the same transaction (`GitDomainEventOutbox`, `CiFailureEventOutbox` in `gitci-impl`).

### Pattern B: Synchronous In-Process API (Read-only Queries)
- When immediate return values are required, the consumer injects the interface exposed in the provider's `-api` module (`AuthApi`, `BoardApi`, `GitCiApi`, `NotificationApi`, `AiServiceApi`), never the implementing class from `-impl`.

### Pattern C: Synchronous Request/Decision Event (Write Guards)
- When a write must be authorized by another module (e.g. `WorkspaceMembershipCheckRequestedEvent`, `TaskReferencesResolveRequestedEvent`), the caller publishes the request event and the owning module's plain `@EventListener` records exactly one decision on it before `publishEvent` returns.
- The caller **fails closed** on a missing or duplicate decision. These listeners must never be async or transactional-after-commit.

---

## 5. Verification Commands

Before committing any backend code changes, run:

```bash
# In backend/ directory:
./gradlew :verifyModuleBoundaries
./gradlew check
```

If a violation is reported, you must refactor the interaction to use the module's `-api` interface or publish a domain event through `common`.
