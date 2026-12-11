package com.aidashboard.ui;

import com.aidashboard.domain.PendingToolApproval;
import com.aidashboard.service.HarnessApprovalService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;
import java.util.Objects;

/**
 * Local endpoints receiving passive lifecycle notifications from Antigravity hooks ({@code PreToolUse},
 * {@code PostToolUse}, and {@code Stop}) so the browser UI highlights pending file-edit or command approval prompts
 * in real time.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@Path( "/ui/api/harness/approvals" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiHarnessHookResource
{
    private final HarnessApprovalService approvalService;

    /**
     * Request payload sent by the {@code PreToolUse} hook.
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name (for example, {@code "edit_file"})
     * @param target file path or command snippet
     * @param workspacePath workspace directory path
     * @param modelName model identifier
     */
    public record StartApprovalRequest(
            String toolCallId,
            String conversationId,
            String toolName,
            String target,
            String workspacePath,
            String modelName )
    {
    }

    /**
     * Request payload sent by {@code PostToolUse} or {@code Stop} hooks.
     *
     * @param toolCallId optional completed tool call identifier
     * @param conversationId optional stopped conversation identifier
     */
    public record EndApprovalRequest( String toolCallId, String conversationId )
    {
    }

    /**
     * Acknowledgement returned when clearing pending approvals.
     *
     * @param cleared number of entries removed
     */
    public record ClearResponse( int cleared )
    {
    }

    /**
     * Creates a new {@link UiHarnessHookResource}.
     *
     * @param approvalService harness approval tracker; must not be {@code null}
     */
    @Inject
    public UiHarnessHookResource( final HarnessApprovalService approvalService )
    {
        this.approvalService = Objects.requireNonNull( approvalService, "approvalService must not be null" );
    }

    @GET
    public List<PendingToolApproval> listPendingApprovals()
    {
        return approvalService.listVisibleApprovals();
    }

    @POST
    @Path( "/start" )
    public PendingToolApproval recordStart( final StartApprovalRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return approvalService.recordToolStart(
                request.toolCallId(),
                request.conversationId(),
                request.toolName(),
                request.target(),
                request.workspacePath(),
                request.modelName() );
    }

    @POST
    @Path( "/end" )
    public ClearResponse recordEnd( final EndApprovalRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        int cleared = 0;
        if( request.toolCallId() != null && !request.toolCallId().isBlank() )
        {
            if( approvalService.recordToolEnd( request.toolCallId() ) )
            {
                cleared++;
            }
        }
        else if( request.conversationId() != null && !request.conversationId().isBlank() )
        {
            cleared += approvalService.clearConversation( request.conversationId() );
        }
        return new ClearResponse( cleared );
    }

    @DELETE
    @Path( "/{toolCallId}" )
    @Consumes( MediaType.WILDCARD )
    public ClearResponse dismiss( @PathParam( "toolCallId" ) final String toolCallId )
    {
        return new ClearResponse( approvalService.recordToolEnd( toolCallId ) ? 1 : 0 );
    }
}
