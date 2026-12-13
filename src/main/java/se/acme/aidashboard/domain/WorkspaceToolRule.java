package se.acme.aidashboard.domain;

/**
 * Ephemeral in-memory session rule allowing a specific harness tool inside a specific workspace without re-prompting.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param workspacePath absolute workspace directory path
 * @param toolName harness tool name (for example, {@code "replace_file_content"})
 */
public record WorkspaceToolRule( String workspacePath, String toolName )
{
    public WorkspaceToolRule
    {
        if( workspacePath == null || workspacePath.isBlank() )
        {
            throw new DomainValidationException( "workspacePath must not be blank" );
        }
        if( toolName == null || toolName.isBlank() )
        {
            throw new DomainValidationException( "toolName must not be blank" );
        }
        workspacePath = workspacePath.trim();
        toolName = toolName.trim();
    }
}
