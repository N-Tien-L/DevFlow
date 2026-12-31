package io.devflow.ai.api;

/**
 * Automatic analyses of one workspace.
 *
 * @param available the operator allows automatic analyses on this installation
 * @param usedToday automatic analyses of the current UTC day
 * @param canEdit   the caller is an owner or admin
 */
public record CiAnalysisSettings(
        boolean available, boolean enabled, int dailyLimit, String language, int usedToday, boolean canEdit) {}
