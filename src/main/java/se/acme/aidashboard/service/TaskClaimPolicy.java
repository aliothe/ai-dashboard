package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.InvalidTaskTransitionException;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskStatus;

import java.util.UUID;

/**
 * Checks reported worker identities against the current task assignment.
 *
 * <p>This stateless policy is thread-safe. It assumes the caller has checked team eligibility.</p>
 */
final class TaskClaimPolicy
{
    private TaskClaimPolicy()
    {
    }

    static void requireIndependentReviewer( final Task task, final String agentId )
    {
        if( agentId.trim().equals( task.coderAgent() ) )
        {
            throw new InvalidTaskTransitionException( "Assign a different worker to review this submission." );
        }
    }

    static void requireOwner(
            final Task task, final AgentRole role, final String agentId, final String modelId, final UUID claimId )
    {
        final boolean matches = switch( role )
        {
            case CODER -> task.status() == TaskStatus.IN_PROGRESS
                    && agentId.trim().equals( task.coderAgent() )
                    && modelId.trim().equals( task.coderModelId() );
            case REVIEWER -> task.status() == TaskStatus.IN_REVIEW
                    && agentId.trim().equals( task.reviewerAgent() )
                    && modelId.trim().equals( task.reviewerModelId() );
            case ORCHESTRATOR -> false;
        };
        if( !matches || claimId == null || !claimId.equals( task.claimId() ) )
        {
            throw new InvalidTaskTransitionException( "This worker has no matching active claim for task " + task.id() + "." );
        }
        if( role == AgentRole.REVIEWER )
        {
            requireIndependentReviewer( task, agentId );
        }
    }
}
