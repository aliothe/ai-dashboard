package se.acme.aidashboard.ui;

import com.fasterxml.jackson.annotation.JsonAlias;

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
     * Request to create a project with its project-level model team and default blueprint.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @param initialBlueprintTitle optional title for the default blueprint
     * @param initialBlueprintSummary optional Markdown summary for the default blueprint
     * @param priorityLevels optional priority tier count (1..10, default 3)
     * @param startImmediately optional flag to start the default blueprint immediately as {@code ACTIVE}
     */
    public record CreateProjectRequest(
            String name,
            String description,
            String orchestratorModelId,
            List<String> coderModelIds,
            List<String> reviewerModelIds,
            String initialBlueprintTitle,
            String initialBlueprintSummary,
            Integer priorityLevels,
            Boolean startImmediately )
    {
    }

    /**
     * Request to replace a project team or configure optional per-blueprint overrides.
     *
     * @param orchestratorModelId orchestrator model ID (optional on blueprint override)
     * @param coderModelIds coder model IDs (optional on blueprint override)
     * @param reviewerModelIds reviewer model IDs (optional on blueprint override)
     */
    public record TeamConfigRequest(
            String orchestratorModelId,
            List<String> coderModelIds,
            List<String> reviewerModelIds )
    {
    }

    /**
     * Request to create an additional blueprint under an existing project.
     *
     * @param title blueprint title
     * @param summaryMarkdown optional Markdown summary
     * @param priorityLevels optional priority level count (1..10, default 3)
     * @param orchestratorOverride optional orchestrator override
     * @param coderOverrides optional coder overrides
     * @param reviewerOverrides optional reviewer overrides
     * @param startImmediately optional flag to start immediately as {@code ACTIVE}
     * @param setAsDefault optional flag to make the new blueprint the project's default blueprint
     */
    public record CreateBlueprintRequest(
            String title,
            String summaryMarkdown,
            Integer priorityLevels,
            @JsonAlias( "orchestratorModelId" ) String orchestratorOverride,
            @JsonAlias( "coderModelIds" ) List<String> coderOverrides,
            @JsonAlias( "reviewerModelIds" ) List<String> reviewerOverrides,
            Boolean startImmediately,
            Boolean setAsDefault )
    {
    }

    /**
     * Request to update an existing blueprint.
     *
     * @param title optional new title
     * @param summaryMarkdown optional new summary Markdown
     * @param status optional new status ({@code DRAFT}, {@code ACTIVE}, {@code PAUSED}, {@code COMPLETED}, {@code ARCHIVED})
     * @param priorityLevels optional new priority level count (1..10)
     */
    public record UpdateBlueprintRequest(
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
     * Request to edit a task's title, description, or priority tier from the browser UI.
     *
     * @param title optional new title
     * @param description optional new description
     * @param priority optional new priority label ({@code P0..P(N-1)}) or rank
     */
    public record UpdateTaskRequest( String title, String description, String priority )
    {
    }

    /**
     * Request carrying a single text note/comment/reason for human intervention actions.
     *
     * @param note human comment, guidance, feedback, or reason
     */
    public record NoteRequest( String note )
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
