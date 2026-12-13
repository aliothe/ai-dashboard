package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents an in-flight harness tool call (such as a file edit or shell command) that has started {@code PreToolUse}
 * and has not yet completed {@code PostToolUse}, typically indicating an interactive approval prompt in the harness.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param toolCallId unique identifier of the pending tool call
 * @param conversationId harness conversation identifier
 * @param toolName tool name (for example, {@code "replace_file_content"}, {@code "write_to_file"}, or {@code "run_command"})
 * @param target human-readable target summary (for example, file path or command snippet)
 * @param workspacePath workspace directory reported by the harness
 * @param modelName model identifier reported by the harness
 * @param startedAt UTC instant when {@code PreToolUse} was received
 * @param interactive {@code true} when the harness hook is actively waiting for an Allow/Deny decision from the Web UI
 */
public record PendingToolApproval(
        String toolCallId,
        String conversationId,
        String toolName,
        String target,
        String workspacePath,
        String modelName,
        Instant startedAt,
        boolean interactive )
{
    public PendingToolApproval
    {
        if( toolCallId == null || toolCallId.isBlank() )
        {
            throw new DomainValidationException( "toolCallId must not be blank" );
        }
        if( toolName == null || toolName.isBlank() )
        {
            throw new DomainValidationException( "toolName must not be blank" );
        }
        toolCallId = toolCallId.trim();
        conversationId = conversationId == null ? "" : conversationId.trim();
        toolName = toolName.trim();
        target = target == null ? "" : target.trim();
        workspacePath = workspacePath == null ? "" : workspacePath.trim();
        modelName = modelName == null ? "" : modelName.trim();
        Objects.requireNonNull( startedAt, "startedAt must not be null" );
    }
}
