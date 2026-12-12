package com.aidashboard.domain;

import java.util.Locale;

/**
 * Decision returned to an Antigravity {@code PreToolUse} lifecycle hook.
 */
public enum HarnessApprovalDecision
{
    ALLOW( "allow" ),
    DENY( "deny" ),
    ASK( "ask" );

    private final String hookValue;

    HarnessApprovalDecision( final String hookValue )
    {
        this.hookValue = hookValue;
    }

    /**
     * Returns the lowercase protocol string expected by Antigravity {@code PreToolUse} hooks.
     *
     * @return {@code "allow"}, {@code "deny"}, or {@code "ask"}
     */
    public String hookValue()
    {
        return hookValue;
    }

    /**
     * Parses a decision string case-insensitively.
     *
     * @param raw input string (for example, {@code "ALLOW"}, {@code "deny"}, or {@code "ask"})
     * @return matching {@link HarnessApprovalDecision}
     * @throws DomainValidationException if {@code raw} is blank or unrecognized
     */
    public static HarnessApprovalDecision parse( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "decision must not be blank; expected ALLOW, DENY, or ASK" );
        }
        try
        {
            return HarnessApprovalDecision.valueOf( raw.trim().toUpperCase( Locale.ROOT ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException(
                    "Invalid decision '" + raw + "'. Expected ALLOW, DENY, or ASK." );
        }
    }
}
