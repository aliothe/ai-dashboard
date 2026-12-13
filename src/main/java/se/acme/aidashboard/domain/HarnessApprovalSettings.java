package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Current Web UI approval settings, active browser count, session auto-allow rules, and per-run CSRF token.
 *
 * <p>Thread safety: Immutable value object containing an unmodifiable rule list.</p>
 *
 * @param interactiveEnabled {@code true} when Web UI approvals are enabled
 * @param connectedBrowsers number of active browser SSE connections
 * @param sessionRules active in-memory workspace+tool session allow rules
 * @param csrfToken ephemeral per-startup token required on approval decision mutations
 */
public record HarnessApprovalSettings(
        boolean interactiveEnabled,
        int connectedBrowsers,
        List<WorkspaceToolRule> sessionRules,
        String csrfToken )
{
    public HarnessApprovalSettings
    {
        sessionRules = List.copyOf( Objects.requireNonNull( sessionRules, "sessionRules must not be null" ) );
        Objects.requireNonNull( csrfToken, "csrfToken must not be null" );
    }
}
