package se.acme.aidashboard.ui;

import se.acme.aidashboard.domain.ApprovalResolution;
import se.acme.aidashboard.domain.HarnessApprovalDecision;
import se.acme.aidashboard.domain.HarnessApprovalSettings;
import se.acme.aidashboard.domain.PendingToolApproval;
import se.acme.aidashboard.service.HarnessApprovalService;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Local endpoints receiving Antigravity lifecycle hook notifications ({@code PreToolUse}, {@code PostToolUse}, and
 * {@code Stop}) and serving CSRF-protected browser Allow/Deny decision controls.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@Path( "/ui/api/harness/approvals" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiHarnessHookResource
{
    private static final String CSRF_HEADER = "X-Dashboard-Token";

    private final HarnessApprovalService approvalService;

    /**
     * Request payload sent by the {@code PreToolUse} hook.
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name (for example, {@code "replace_file_content"})
     * @param target file path or command snippet
     * @param workspacePath workspace directory path
     * @param modelName model identifier
     * @param waitSeconds optional maximum wait duration in seconds for interactive {@code /wait}
     */
    public record StartApprovalRequest(
            String toolCallId,
            String conversationId,
            String toolName,
            String target,
            String workspacePath,
            String modelName,
            Integer waitSeconds )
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
     * Request payload sent by the browser UI when approving, denying, or deferring a pending tool call.
     *
     * @param decision {@code ALLOW}, {@code DENY}, or {@code ASK}
     * @param reason optional denial or decision note
     * @param allowForWorkspace when {@code true} with {@code ALLOW}, creates a session allow rule for workspace + tool
     */
    public record DecisionRequest( String decision, String reason, Boolean allowForWorkspace )
    {
    }

    /**
     * Request payload toggling interactive Web UI approvals on or off.
     *
     * @param interactiveEnabled {@code true} to enable interactive Web UI approvals
     */
    public record SettingsRequest( boolean interactiveEnabled )
    {
    }

    /**
     * Acknowledgement returned when clearing or resolving pending approvals.
     *
     * @param cleared number of entries affected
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

    @GET
    @Path( "/settings" )
    public HarnessApprovalSettings getSettings()
    {
        return approvalService.getSettings();
    }

    @PUT
    @Path( "/settings" )
    public HarnessApprovalSettings updateSettings(
            @HeaderParam( CSRF_HEADER ) final String token,
            @HeaderParam( "Origin" ) final String origin,
            @HeaderParam( "Sec-Fetch-Site" ) final String fetchSite,
            final SettingsRequest request )
    {
        assertBrowserAuthorized( token, origin, fetchSite );
        Objects.requireNonNull( request, "request must not be null" );
        return approvalService.setInteractiveEnabled( request.interactiveEnabled() );
    }

    @DELETE
    @Path( "/rules" )
    @Consumes( MediaType.WILDCARD )
    public HarnessApprovalSettings clearSessionRules(
            @HeaderParam( CSRF_HEADER ) final String token,
            @HeaderParam( "Origin" ) final String origin,
            @HeaderParam( "Sec-Fetch-Site" ) final String fetchSite )
    {
        assertBrowserAuthorized( token, origin, fetchSite );
        return approvalService.clearSessionRules();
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
    @Path( "/wait" )
    public Uni<ApprovalResolution> waitForDecision( final StartApprovalRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        final Duration timeout = request.waitSeconds() == null
                ? Duration.ofSeconds( 120 )
                : Duration.ofSeconds( request.waitSeconds() );
        return approvalService.waitForDecisionAsync(
                request.toolCallId(),
                request.conversationId(),
                request.toolName(),
                request.target(),
                request.workspacePath(),
                request.modelName(),
                timeout );
    }

    @POST
    @Path( "/{toolCallId}/decide" )
    public ClearResponse decide(
            @PathParam( "toolCallId" ) final String toolCallId,
            @HeaderParam( CSRF_HEADER ) final String token,
            @HeaderParam( "Origin" ) final String origin,
            @HeaderParam( "Sec-Fetch-Site" ) final String fetchSite,
            final DecisionRequest request )
    {
        assertBrowserAuthorized( token, origin, fetchSite );
        Objects.requireNonNull( request, "request must not be null" );
        final HarnessApprovalDecision decision = HarnessApprovalDecision.parse( request.decision() );
        final boolean resolved = approvalService.resolveDecision(
                toolCallId,
                decision,
                request.reason(),
                Boolean.TRUE.equals( request.allowForWorkspace() ) );
        return new ClearResponse( resolved ? 1 : 0 );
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
    public ClearResponse dismiss(
            @PathParam( "toolCallId" ) final String toolCallId,
            @HeaderParam( CSRF_HEADER ) final String token,
            @HeaderParam( "Origin" ) final String origin,
            @HeaderParam( "Sec-Fetch-Site" ) final String fetchSite )
    {
        assertBrowserAuthorized( token, origin, fetchSite );
        return new ClearResponse( approvalService.recordToolEnd( toolCallId ) ? 1 : 0 );
    }

    private void assertBrowserAuthorized( final String token, final String origin, final String fetchSite )
    {
        if( !approvalService.verifyCsrfToken( token ) )
        {
            throw new ForbiddenException( "Invalid or missing X-Dashboard-Token header." );
        }
        if( fetchSite != null && !fetchSite.isBlank() )
        {
            final String normalized = fetchSite.trim().toLowerCase( Locale.ROOT );
            if( !"same-origin".equals( normalized ) && !"none".equals( normalized ) )
            {
                throw new ForbiddenException( "Cross-site approval requests are forbidden." );
            }
        }
        if( origin != null && !origin.isBlank() )
        {
            final String normalized = origin.trim().toLowerCase( Locale.ROOT );
            if( !normalized.startsWith( "http://127.0.0.1:" )
                    && !normalized.startsWith( "http://localhost:" )
                    && !"http://127.0.0.1".equals( normalized )
                    && !"http://localhost".equals( normalized ) )
            {
                throw new ForbiddenException( "Untrusted Origin header: " + origin );
            }
        }
    }
}
