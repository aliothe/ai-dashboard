package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Outcome returned to a waiting Antigravity {@code PreToolUse} hook.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param decision lowercase protocol decision ({@code "auto_approve"}, {@code "deny"}, or {@code "ask"})
 * @param reason optional human-readable explanation
 */
public record ApprovalResolution( String decision, String reason )
{
    public ApprovalResolution
    {
        if( decision == null || decision.isBlank() )
        {
            throw new DomainValidationException( "decision must not be blank" );
        }
        decision = decision.trim();
        reason = reason == null ? "" : reason.trim();
    }

    /**
     * Creates an {@link ApprovalResolution} from a typed {@link HarnessApprovalDecision}.
     *
     * @param decision typed decision; must not be {@code null}
     * @param reason optional explanation
     * @return immutable {@link ApprovalResolution}
     */
    public static ApprovalResolution of( final HarnessApprovalDecision decision, final String reason )
    {
        Objects.requireNonNull( decision, "decision must not be null" );
        return new ApprovalResolution( decision.hookValue(), reason );
    }
}
