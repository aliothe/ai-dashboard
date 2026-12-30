package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Exposes a blueprint's effective model team alongside its owning project defaults and raw per-role blueprint overrides.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable lists.</p>
 *
 * @param effectiveTeam resolved effective model team for the blueprint
 * @param projectTeam default model team configured on the owning project
 * @param orchestratorOverride explicit blueprint-level orchestrator override, or {@code null} if inherited
 * @param coderOverrides explicit blueprint-level coder model overrides (empty if inherited)
 * @param reviewerOverrides explicit blueprint-level reviewer model overrides (empty if inherited)
 */
public record BlueprintTeamConfig(
        TeamConfig effectiveTeam,
        TeamConfig projectTeam,
        String orchestratorOverride,
        List<String> coderOverrides,
        List<String> reviewerOverrides )
{
    public BlueprintTeamConfig
    {
        Objects.requireNonNull( effectiveTeam, "effectiveTeam must not be null" );
        Objects.requireNonNull( projectTeam, "projectTeam must not be null" );
        orchestratorOverride = ( orchestratorOverride == null || orchestratorOverride.isBlank() )
                ? null
                : orchestratorOverride.trim();
        coderOverrides = coderOverrides == null ? List.of() : List.copyOf( coderOverrides );
        reviewerOverrides = reviewerOverrides == null ? List.of() : List.copyOf( reviewerOverrides );
    }
}
