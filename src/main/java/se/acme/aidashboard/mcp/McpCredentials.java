package se.acme.aidashboard.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Message;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Singleton
final class McpCredentials
{
    private static final Pattern BEARER = Pattern.compile( "[A-Za-z0-9._~+/-]{32,}={0,2}" );

    private final List<Credential> credentials;
    private final boolean localMode;

    boolean localMode()
    {
        return localMode;
    }

    sealed interface Principal permits LocalClient, Credential
    {
        String principalId();

        boolean projectWrite();
    }

    enum LocalClient implements Principal
    {
        INSTANCE;

        @Override
        public String principalId()
        {
            return "local-unverified";
        }

        @Override
        public boolean projectWrite()
        {
            return true;
        }
    }

    @Inject
    McpCredentials(
            final ObjectMapper mapper,
            @ConfigProperty( name = "dashboard.mcp.credentials" ) final Optional<String> configuration,
            @ConfigProperty( name = "dashboard.operator.secret" ) final Optional<String> operatorSecret,
            @ConfigProperty( name = "dashboard.hook.secret" ) final Optional<String> hookSecret )
    {
        localMode = configuration.isEmpty();
        if( localMode )
        {
            credentials = List.of();
            return;
        }

        try
        {
            final List<Credential> entries = mapper.readerFor( new TypeReference<List<Credential>>() { } )
                    .with( JsonParser.Feature.STRICT_DUPLICATE_DETECTION )
                    .with( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES )
                    .with( DeserializationFeature.FAIL_ON_TRAILING_TOKENS )
                    .with( DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES )
                    .with( DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS )
                    .readValue( configuration.orElseThrow() );
            final Set<String> tokens = new HashSet<>();
            final Set<String> principalIds = new HashSet<>();
            for( final Credential entry : entries )
            {
                if( !tokens.add( entry.token() ) || !principalIds.add( entry.principalId() )
                        || operatorSecret.filter( entry.token()::equals ).isPresent()
                        || hookSecret.filter( entry.token()::equals ).isPresent() )
                {
                    throw new IllegalArgumentException();
                }
            }
            credentials = List.copyOf( entries );
        }
        catch( final JsonProcessingException | RuntimeException e )
        {
            // Parsing exceptions can include the original JSON and its credentials.
            throw new IllegalStateException( "Invalid dashboard.mcp.credentials. Check the credential format and uniqueness." );
        }
    }

    Credential authenticate( final List<String> authorization )
    {
        if( authorization.size() != 1 || !authorization.getFirst().regionMatches( true, 0, "Bearer ", 0, 7 ) )
        {
            return null;
        }
        final String bearer = authorization.getFirst().substring( 7 );
        if( !BEARER.matcher( bearer ).matches() )
        {
            return null;
        }
        final byte[] token = bearer.getBytes( StandardCharsets.US_ASCII );
        Credential match = null;
        for( final Credential credential : credentials )
        {
            if( MessageDigest.isEqual( credential.token().getBytes( StandardCharsets.US_ASCII ), token ) )
            {
                match = credential;
            }
        }
        return match;
    }

    record Credential(
            String token, String principalId, boolean projectWrite, Set<Actor> actors, Set<Delegation> delegations ) implements Principal
    {
        Credential
        {
            if( token == null || !BEARER.matcher( token ).matches() || !validPrincipalId( principalId ) )
            {
                throw new IllegalArgumentException();
            }
            actors = actors == null ? Set.of() : Set.copyOf( actors );
            delegations = delegations == null ? Set.of() : Set.copyOf( delegations );
            if( actors.stream().anyMatch( actor -> !principalId.equals( actor.agentId() ) )
                    || delegations.stream().anyMatch( grant -> principalId.equals( grant.agentId() ) ) )
            {
                throw new IllegalArgumentException();
            }
        }

        @Override
        public String toString()
        {
            return "MCP credential for " + principalId;
        }
    }

    record Actor( String agentId, AgentRole role, String modelId )
    {
        Actor
        {
            if( !identifier( agentId ) || role == null || !identifier( modelId ) )
            {
                throw new IllegalArgumentException();
            }
        }
    }

    record Delegation( BlueprintId blueprintId, String agentId, AgentRole role, String modelId )
    {
        Delegation
        {
            if( blueprintId == null || !identifier( agentId ) || !identifier( modelId )
                    || ( role != AgentRole.CODER && role != AgentRole.REVIEWER ) )
            {
                throw new IllegalArgumentException();
            }
        }
    }

    private static boolean validPrincipalId( final String value )
    {
        if( !identifier( value ) || Message.Actor.OPERATOR_ADDRESS.equalsIgnoreCase( value ) )
        {
            return false;
        }
        try
        {
            Message.Actor.requireMailbox( value );
            return true;
        }
        catch( final DomainValidationException e )
        {
            return false;
        }
    }

    private static boolean identifier( final String value )
    {
        return value != null && !value.isBlank() && value.equals( value.strip() )
                && value.codePoints().noneMatch( Character::isISOControl );
    }
}
