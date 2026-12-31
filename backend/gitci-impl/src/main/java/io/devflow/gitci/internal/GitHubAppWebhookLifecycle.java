package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppWebhook.action;
import static io.devflow.gitci.internal.GitHubAppWebhook.invalid;
import static io.devflow.gitci.internal.GitHubAppWebhook.positive;
import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.DUPLICATE;
import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.IGNORED;
import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.LIFECYCLE;
import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.UNVERIFIED;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.gitci.internal.GitHubWebhookService.AppOutcome;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Applies installation-wide receipts and access transitions in one database transaction. */
@Service
class GitHubAppWebhookLifecycle {
    private static final long PROBE_BUDGET = Duration.ofSeconds(5).toNanos();
    private static final String ROW = """
            SELECT id, workspace_id, connection_mode, app_access, binding_revision, installation_id, remote_repo_id,
                   removal_installation_id, removal_repository_id FROM repositories WHERE provider='GITHUB'
            """;
    private static final String INSTALLATION_TARGETS = ROW + """
             AND ((connection_mode='APP' AND installation_id=?)
                  OR (removal_pending AND removal_installation_id=?))
             ORDER BY id
            """;
    private static final RowMapper<Target> TARGET = (rs, row) -> new Target(
            rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
            rs.getLong(5), rs.getObject(6, Long.class), rs.getString(7),
            rs.getObject(8, Long.class), rs.getObject(9, Long.class));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final WorkspaceWriteFence fence;
    private final GitHubAppLifecycleAccess access;
    private final GitHubReadBindings readBindings;

    GitHubAppWebhookLifecycle(JdbcTemplate jdbc, PlatformTransactionManager manager, WorkspaceWriteFence fence,
                             GitHubAppLifecycleAccess access, GitHubReadBindings readBindings) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.tx.setTimeout(6);
        this.fence = fence;
        this.access = access;
        this.readBindings = readBindings;
    }

    AppOutcome receive(String event, JsonNode root, long installation, String delivery, String digest) {
        Change change = parseChange(event, root);
        if (change == null) return IGNORED;
        if (knownReceipt(delivery, digest)) return DUPLICATE;

        List<Target> targets = targets(installation, change);
        Map<UUID, Target> observed = targets.stream()
                .collect(Collectors.toMap(Target::id, Function.identity()));
        Set<Long> trackedRepositories = new HashSet<>();
        targets.forEach(target -> trackedRepositories.add(target.repository()));
        trackedRepositories.addAll(change.removed());
        trackedRepositories.addAll(change.added());
        Map<Long, Long> observedGenerations = repositoryGenerations(jdbc, installation, trackedRepositories);
        Set<UUID> confirmed = new HashSet<>();
        Set<UUID> checkedSelection = new HashSet<>();
        Set<Long> confirmedAdded = new HashSet<>();
        Set<Long> confirmedAbsent = new HashSet<>();
        Set<Long> presentOnLoss = new HashSet<>();
        Set<Long> unresolved = new HashSet<>();
        Set<Long> retryable = new HashSet<>();
        boolean installationPresent = false;
        Set<Long> eligibleRepositoryIds = new HashSet<>();
        Set<Long> ambiguous = new HashSet<>();
        for (Target target : targets) {
            if (target.isApp() && change.mayRestore(target.repository())
                    && !eligibleRepositoryIds.add(target.repository())) {
                ambiguous.add(target.repository());
            }
        }
        long deadline = System.nanoTime() + PROBE_BUDGET;
        for (Target target : targets) {
            long remote = target.repository();
            if (target.isApp() && !"ACTIVE".equals(target.state()) && change.mayRestore(remote)) {
                if (!ambiguous.contains(remote)
                        && access.verifyRepository(installation, remote, deadline)) {
                    confirmed.add(target.id());
                    if (change.added().contains(remote)) confirmedAdded.add(remote);
                } else {
                    unresolved.add(remote);
                    if (!ambiguous.contains(remote)) retryable.add(remote);
                }
            } else {
                if (change.shouldCheckSelection(target)) {
                    if (access.verifyRepository(installation, remote, deadline)) {
                        checkedSelection.add(target.id());
                    } else {
                        unresolved.add(remote);
                    }
                }
                if (change.added().contains(remote)) {
                    if (access.verifyRepository(installation, remote, deadline)) {
                        confirmedAdded.add(remote);
                    } else {
                        unresolved.add(remote);
                        retryable.add(remote);
                    }
                }
            }
            if (change.removed().contains(remote)) {
                if (access.verifyRepositoryAbsent(installation, remote, deadline)) {
                    confirmedAbsent.add(remote);
                } else if (target.isApp() && "ACTIVE".equals(target.state())
                        && access.verifyRepository(installation, remote, deadline)) {
                    presentOnLoss.add(remote);
                } else {
                    unresolved.add(remote);
                    if (!target.isApp()) retryable.add(remote);
                }
            }
            if (target.isApp() && change.installationLoss() != null
                    && !access.verifyRepositoryAbsent(installation, remote, deadline)) {
                if (access.verifyRepository(installation, remote, deadline)) {
                    presentOnLoss.add(remote);
                    if ("REMOVED".equals(change.installationLoss())) installationPresent = true;
                } else {
                    unresolved.add(remote);
                }
            }
        }

        List<Target> evict = new ArrayList<>();
        boolean installationSeenPresent = installationPresent;
        AppOutcome result = tx.execute(status -> {
            GitHubWebhookService.limitLocks(jdbc);
            Evidence evidence = lockInstallation(jdbc, installation);
            int inserted = jdbc.update("""
                    INSERT INTO github_app_lifecycle_receipts (delivery_id,payload_sha256)
                    VALUES (?,?) ON CONFLICT DO NOTHING
                    """, delivery, digest);
            if (inserted == 0) {
                if (!knownReceipt(delivery, digest)) throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
                return DUPLICATE;
            }
            Map<Long, Long> currentGenerations = repositoryGenerations(jdbc, installation, trackedRepositories);
            boolean unverified = unresolved.stream()
                    .anyMatch(remote -> !generationChanged(remote, observedGenerations, currentGenerations));
            boolean incomplete = retryable.stream()
                    .anyMatch(remote -> !generationChanged(remote, observedGenerations, currentGenerations));
            // Discover again under the installation lock. A bind can commit during provider I/O.
            List<Target> currentTargets = targets(installation, change);
            fence.requireAll(currentTargets.stream().map(Target::workspace).toList());
            List<Target> lockedTargets = new ArrayList<>();
            Map<UUID, Target> currentById = new HashMap<>();
            for (Target target : currentTargets) {
                var candidates = jdbc.query(ROW + " AND id=? AND workspace_id=? FOR UPDATE",
                        TARGET, target.id(), target.workspace());
                if (candidates.isEmpty()) continue;
                Target current = candidates.getFirst();
                if (!current.matchesInstallation(installation)) continue;
                lockedTargets.add(current);
                currentById.put(current.id(), current);
            }
            for (Target current : lockedTargets) {
                long remote = current.repository();
                String loss = change.loss(remote);
                boolean targetStable = repositoryStable(remote, observed, currentById,
                        observedGenerations, currentGenerations);
                boolean verifiedChanged = generationChanged(remote, observedGenerations, currentGenerations);
                if (current.isApp() && loss != null) {
                    // A newer verified state or a current provider-visible repository wins over stale loss.
                    if (verifiedChanged) {
                        // Superseded by verified evidence committed during provider I/O.
                    } else if (presentOnLoss.contains(remote)) {
                        if (targetStable) {
                            recordRepositoryPresence(jdbc, installation, remote);
                        } else {
                            incomplete = true;
                            unverified = true;
                        }
                    } else if (!targetStable) {
                        incomplete = true;
                        unverified = true;
                    } else {
                        transition(current, loss);
                        evict.add(current);
                    }
                } else if (confirmed.contains(current.id())) {
                    if (verifiedChanged) {
                        // Superseded by verified evidence committed during provider I/O.
                    } else if (targetStable && !evidence.removed() && reactivate(current)) {
                        clearRepositoryRemoval(jdbc, installation, remote);
                        evict.add(current);
                    } else if (!targetStable) {
                        incomplete = true;
                        unverified = true;
                    }
                } else if (change.shouldCheckSelection(current)) {
                    if (verifiedChanged) {
                        // Superseded by verified evidence committed during provider I/O.
                    } else if (targetStable && checkedSelection.contains(current.id())) {
                        recordRepositoryPresence(jdbc, installation, remote);
                    } else if (targetStable) {
                        transition(current, "UNAVAILABLE");
                        evict.add(current);
                    } else {
                        incomplete = true;
                        unverified = true;
                    }
                } else if (!current.isApp() && "REMOVED".equals(loss)) {
                    boolean permanent = "REMOVED".equals(change.installationLoss());
                    if (permanent) {
                        jdbc.update("""
                                UPDATE repositories SET removal_pending=false, removal_installation_id=null,
                                    removal_repository_id=null, updated_at=now() WHERE id=?
                                """, current.id());
                    } else if (verifiedChanged) {
                        // Superseded by verified evidence committed during provider I/O.
                    } else if (targetStable && confirmedAbsent.contains(remote)) {
                        jdbc.update("""
                                UPDATE repositories SET removal_pending=false, removal_installation_id=null,
                                    removal_repository_id=null, updated_at=now() WHERE id=?
                                """, current.id());
                    } else {
                        incomplete = true;
                        unverified = true;
                    }
                }
            }
            for (long remote : confirmedAdded) {
                if (repositoryStable(remote, observed, currentById, observedGenerations, currentGenerations)) {
                    clearRepositoryRemoval(jdbc, installation, remote);
                } else if (!generationChanged(remote, observedGenerations, currentGenerations)) {
                    incomplete = true;
                    unverified = true;
                }
            }
            for (long remote : confirmedAbsent) {
                if (repositoryStable(remote, observed, currentById, observedGenerations, currentGenerations)) {
                    recordRepositoryRemoval(jdbc, installation, remote);
                } else if (!generationChanged(remote, observedGenerations, currentGenerations)) {
                    incomplete = true;
                    unverified = true;
                }
            }
            boolean installationObservationStable = installationStable(observed, currentById,
                    observedGenerations, currentGenerations);
            boolean recordInstallationRemoval = "REMOVED".equals(change.installationLoss())
                    && installationObservationStable && !installationSeenPresent;
            recordEvidence(installation, recordInstallationRemoval);
            if (incomplete) {
                jdbc.update("""
                        DELETE FROM github_app_lifecycle_receipts
                        WHERE delivery_id=? AND payload_sha256=?
                        """, delivery, digest);
            }
            return incomplete || unverified ? UNVERIFIED : LIFECYCLE;
        });
        evict.forEach(target -> readBindings.evict(target.workspace(), target.id()));
        return result;
    }

    private List<Target> targets(long installation, Change change) {
        return jdbc.query(INSTALLATION_TARGETS, TARGET, installation, installation).stream()
                .filter(target -> change.affects(target.repository()) || change.shouldCheckSelection(target))
                .toList();
    }

    static long generation(JdbcTemplate jdbc, long installation) {
        return jdbc.query("""
                SELECT generation FROM github_app_lifecycle_evidence
                WHERE installation_id=? AND repository_id=0
                """, (rs, row) -> rs.getLong(1), installation).stream().findFirst().orElse(0L);
    }

    // Lock before workspace/repository rows, and never retain this lock during provider I/O.
    static Evidence lockInstallation(JdbcTemplate jdbc, long installation) {
        jdbc.update("""
                INSERT INTO github_app_lifecycle_evidence(installation_id,repository_id)
                VALUES (?,0) ON CONFLICT DO NOTHING
                """, installation);
        return jdbc.queryForObject("""
                SELECT generation,removed FROM github_app_lifecycle_evidence
                WHERE installation_id=? AND repository_id=0 FOR UPDATE
                """, (rs, row) -> new Evidence(rs.getLong(1), rs.getBoolean(2)), installation);
    }

    private void recordEvidence(long installation, boolean installationRemoval) {
        jdbc.update("""
                UPDATE github_app_lifecycle_evidence SET generation=generation+1, removed=removed OR ?
                WHERE installation_id=? AND repository_id=0
                """, installationRemoval, installation);
    }

    private static void recordRepositoryRemoval(JdbcTemplate jdbc, long installation, long remote) {
        jdbc.update("""
                INSERT INTO github_app_lifecycle_evidence(installation_id,repository_id,generation,removed)
                VALUES (?,?,1,true)
                ON CONFLICT (installation_id,repository_id) DO UPDATE SET
                    generation=github_app_lifecycle_evidence.generation+1, removed=true
                """, installation, remote);
    }

    private static void recordRepositoryPresence(JdbcTemplate jdbc, long installation, long remote) {
        jdbc.update("""
                INSERT INTO github_app_lifecycle_evidence(installation_id,repository_id,generation,removed)
                VALUES (?,?,1,false)
                ON CONFLICT (installation_id,repository_id) DO UPDATE SET
                    generation=github_app_lifecycle_evidence.generation+1
                """, installation, remote);
    }

    static void clearRepositoryRemoval(JdbcTemplate jdbc, long installation, long remote) {
        jdbc.update("""
                INSERT INTO github_app_lifecycle_evidence(installation_id,repository_id,generation,removed)
                VALUES (?,?,1,false)
                ON CONFLICT (installation_id,repository_id) DO UPDATE SET
                    generation=github_app_lifecycle_evidence.generation+1, removed=false
                """, installation, remote);
    }

    private static Map<Long, Long> repositoryGenerations(JdbcTemplate jdbc, long installation,
                                                         Set<Long> repositories) {
        Map<Long, Long> generations = new HashMap<>();
        for (long repository : repositories) {
            long generation = jdbc.query("""
                    SELECT generation FROM github_app_lifecycle_evidence
                    WHERE installation_id=? AND repository_id=?
                    """, (rs, row) -> rs.getLong(1), installation, repository)
                    .stream().findFirst().orElse(0L);
            generations.put(repository, generation);
        }
        return generations;
    }

    private static boolean generationChanged(long repository, Map<Long, Long> observedGenerations,
                                             Map<Long, Long> currentGenerations) {
        return !Objects.equals(observedGenerations.getOrDefault(repository, 0L),
                currentGenerations.getOrDefault(repository, 0L));
    }

    private static boolean repositoryStable(long repository, Map<UUID, Target> observed,
                                            Map<UUID, Target> current,
                                            Map<Long, Long> observedGenerations,
                                            Map<Long, Long> currentGenerations) {
        if (generationChanged(repository, observedGenerations, currentGenerations)) {
            return false;
        }
        for (Target target : observed.values()) {
            if (target.repository() == repository && !target.equals(current.get(target.id()))) {
                return false;
            }
        }
        for (Target target : current.values()) {
            if (target.repository() == repository && !observed.containsKey(target.id())) {
                return false;
            }
        }
        return true;
    }

    private static boolean installationStable(Map<UUID, Target> observed, Map<UUID, Target> current,
                                              Map<Long, Long> observedGenerations,
                                              Map<Long, Long> currentGenerations) {
        for (Target target : observed.values()) {
            if (target.isApp() && !repositoryStable(target.repository(), observed, current,
                    observedGenerations, currentGenerations)) {
                return false;
            }
        }
        for (Target target : current.values()) {
            if (target.isApp() && !observed.containsKey(target.id())) {
                return false;
            }
        }
        return true;
    }

    record Evidence(long generation, boolean removed) {}

    private void transition(Target target, String next) {
        String state = "REMOVED".equals(target.state()) && "SUSPENDED".equals(next) ? "REMOVED" : next;
        if (state.equals(target.state())) return;
        jdbc.update("""
                UPDATE repositories SET app_access=?, binding_revision=binding_revision+1, draft_enabled=false,
                    opt_in_revision=opt_in_revision+1, delivery_mode_started_at=clock_timestamp(),
                    updated_at=now() WHERE id=?
                """, state, target.id());
        invalidateGrants(target.id());
    }

    private boolean reactivate(Target target) {
        // Concurrent claims of the active repository are arbitrated by the partial unique index.
        jdbc.execute("SAVEPOINT github_app_reactivation");
        try {
            transition(target, "ACTIVE");
            return true;
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            jdbc.execute("ROLLBACK TO SAVEPOINT github_app_reactivation");
            return false;
        } finally {
            jdbc.execute("RELEASE SAVEPOINT github_app_reactivation");
        }
    }

    private void invalidateGrants(UUID repository) {
        jdbc.update("DELETE FROM github_app_flows WHERE repository_id=?", repository);
    }

    private boolean knownReceipt(String delivery, String digest) {
        var matches = jdbc.query("""
                SELECT delivery_id,payload_sha256 FROM github_app_lifecycle_receipts
                WHERE delivery_id=? OR payload_sha256=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getString(2)), delivery, digest);
        if (matches.stream().anyMatch(row -> delivery.equals(row.delivery()) && !digest.equals(row.digest())))
            throw new WebhookFailure(409, "WEBHOOK_DELIVERY_CONFLICT");
        return !matches.isEmpty();
    }

    private record Receipt(String delivery, String digest) {}

    private static Change parseChange(String event, JsonNode root) {
        String action = action(root);
        if ("installation".equals(event)) {
            return switch (action) {
                case "suspend" -> new Change("SUSPENDED", Set.of(), Set.of(), false, false);
                case "deleted" -> new Change("REMOVED", Set.of(), Set.of(), false, false);
                case "unsuspend", "new_permissions_accepted" -> new Change(null, Set.of(), Set.of(), true, false);
                case "created" -> new Change(null, Set.of(), repositories(root.path("repositories")), false, false);
                default -> null;
            };
        }
        if (!Set.of("added", "removed").contains(action)) return null;
        JsonNode removedEntries = root.path("repositories_removed");
        JsonNode addedEntries = root.path("repositories_added");
        if ("removed".equals(action) && !removedEntries.isArray()
                || "added".equals(action) && !addedEntries.isArray()) throw invalid();
        Set<Long> removed = repositories(removedEntries);
        Set<Long> added = repositories(addedEntries);
        if (!Collections.disjoint(removed, added)) throw invalid();
        // A switch from all repositories to selected can omit removed repository IDs.
        boolean checkSelection = removed.isEmpty() && "selected".equals(root.path("repository_selection").asText());
        return new Change(null, removed, added, false, checkSelection);
    }

    private static Set<Long> repositories(JsonNode nodes) {
        if (nodes.isMissingNode()) return Set.of();
        if (!nodes.isArray() || nodes.size() > 1000) throw invalid();
        Set<Long> ids = new HashSet<>();
        for (JsonNode node : nodes) ids.add(positive(node.path("id")));
        return Set.copyOf(ids);
    }

    private record Change(String installationLoss, Set<Long> removed, Set<Long> added, boolean restoreInstallation,
                          boolean checkSelection) {
        String loss(long remote) {
            if (installationLoss != null) return installationLoss;
            return removed.contains(remote) ? "REMOVED" : null;
        }

        boolean mayRestore(long remote) {
            return restoreInstallation || added.contains(remote);
        }

        boolean affects(long remote) {
            return loss(remote) != null || mayRestore(remote);
        }

        boolean shouldCheckSelection(Target target) {
            return checkSelection && target.isApp() && "ACTIVE".equals(target.state())
                    && !added.contains(target.repository());
        }
    }

    private record Target(UUID id, UUID workspace, String mode, String state, long revision, Long installation,
                          String remote, Long pendingInstallation, Long pendingRepository) {
        boolean isApp() {
            return "APP".equals(mode);
        }

        boolean matchesInstallation(long id) {
            return Long.valueOf(id).equals(isApp() ? installation : pendingInstallation);
        }

        long repository() {
            return isApp() ? Long.parseLong(remote) : pendingRepository;
        }
    }
}
