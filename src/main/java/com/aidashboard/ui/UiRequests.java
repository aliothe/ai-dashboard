package com.aidashboard.ui;

import java.util.List;

/**
 * Immutable request payloads accepted by the local browser UI endpoints under {@code /ui/api}.
 *
 * <p>Thread safety: All nested records are immutable value objects.</p>
 */
public final class UiRequests
{
    private UiRequests()
    {
    }

    /**
     * Request to register a new model in the local catalog.
     *
     * @param id unique model identifier
     * @param displayName human-readable label
     * @param provider provider or local runtime
     */
    public record RegisterModelRequest( String id, String displayName, String provider )
    {
    }

    /**
     * Request to update a model entry in the local catalog.
     *
     * @param displayName optional new display name
     * @param provider optional new provider
     * @param enabled optional enabled flag
     */
    public record UpdateModelRequest( String displayName, String provider, Boolean enabled )
    {
    }

    /**
     * Request to create a project with its project-level model team and default overview plan.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @param initialPlanTitle optional title for the default overview plan
     * @param initialPlanSummary optional Markdown summary for the default overview plan
     * @param priorityLevels optional priority tier count (1..10, default 3)
     */
    public record CreateProjectRequest(
            String name,
            String description,
            String orchestratorModelId,
            List<String> coderModelIds,
            List<String> reviewerModelIds,
            String initialPlanTitle,
            String initialPlanSummary,
            Integer priorityLevels )
    {
    }

    /**
     * Request to replace a project team or configure optional per-plan overrides.
     *
     * @param orchestratorModelId orchestrator model ID (optional on plan override)
     * @param coderModelIds coder model IDs (optional on plan override)
     * @param reviewerModelIds reviewer model IDs (optional on plan override)
     */
    public record TeamConfigRequest(
            String orchestratorModelId,
            List<String> coderModelIds,
            List<String> reviewerModelIds )
    {
    }

    /**
     * Request to create an additional overview plan under an existing project.
     *
     * @param title plan title
     * @param summaryMarkdown optional Markdown summary
     * @param priorityLevels optional priority level count (1..10, default 3)
     * @param orchestratorOverride optional orchestrator override
     * @param coderOverrides optional coder overrides
     * @param reviewerOverrides optional reviewer overrides
     */
    public record CreatePlanRequest(
            String title,
            String summaryMarkdown,
            Integer priorityLevels,
            String orchestratorOverride,
            List<String> coderOverrides,
            List<String> reviewerOverrides )
    {
    }

    /**
     * Request to update an existing overview plan.
     *
     * @param title optional new title
     * @param summaryMarkdown optional new summary Markdown
     * @param status optional new status ({@code ACTIVE}, {@code COMPLETED}, {@code ARCHIVED})
     * @param priorityLevels optional new priority level count (1..10)
     */
    public record UpdatePlanRequest(
            String title,
            String summaryMarkdown,
            String status,
            Integer priorityLevels )
    {
    }

    /**
     * Request to create a task from the browser UI.
     *
     * @param title task title
     * @param description optional task description
     * @param priority priority label ({@code P0..P(N-1)}) or zero-based rank
     */
    public record CreateTaskRequest( String title, String description, String priority )
    {
    }

    /**
     * Request for a human override action on a task from the browser UI.
     *
     * @param action action name: {@code BLOCK_MANUAL}, {@code UNBLOCK_MANUAL}, {@code CANCEL}, or {@code REOPEN}
     * @param note optional reason or note
     */
    public record TaskActionRequest( String action, String note )
    {
    }
}
