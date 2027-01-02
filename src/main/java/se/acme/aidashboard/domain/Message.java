package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Represents a stored operator or agent message and its explicit acknowledgements.
 *
 * @param sequence cursor assigned by the store
 * @param id unique message identifier
 * @param threadId identifier of the first message in the thread
 * @param parentId identifier of the message this replies to, or {@code null}
 * @param sender sender identity and provenance
 * @param recipient durable mailbox address or {@code *} for a broadcast
 * @param recipientProvenance recipient identity mode, or {@code null} for an operator broadcast
 * @param subject thread subject
 * @param body message content
 * @param projectId referenced project, or {@code null}
 * @param blueprintId referenced blueprint, or {@code null}
 * @param taskId referenced task, or {@code null}
 * @param createdAt time the message was stored
 * @param acknowledgedBy addresses that acknowledged the message
 */
public record Message(
        long sequence, String id, String threadId, String parentId, Actor sender, String recipient,
        String recipientProvenance, String subject, String body, String projectId, String blueprintId, String taskId,
        Instant createdAt, List<String> acknowledgedBy )
{
    public Message
    {
        acknowledgedBy = List.copyOf( acknowledgedBy );
    }

    /**
     * Identifies a message sender or reader.
     *
     * @param address durable mailbox address
     * @param sessionId optional nonsecret client instance label
     * @param provenance source of the identity
     */
    public record Actor( String address, String sessionId, String provenance )
    {
        public static final String LOCAL_UNVERIFIED = "LOCAL_UNVERIFIED";
        public static final String AUTHENTICATED = "AUTHENTICATED";
        public static final String OPERATOR = "OPERATOR";
        public static final String OPERATOR_ADDRESS = "operator";
        public static final String BROADCAST = "*";

        private static final Pattern MAILBOX = Pattern.compile( "[A-Za-z0-9][A-Za-z0-9._/-]{0,127}" );

        public Actor
        {
            address = requireMailbox( address );
            if( OPERATOR.equals( provenance ) )
            {
                if( !OPERATOR_ADDRESS.equals( address ) || sessionId != null )
                {
                    throw new DomainValidationException( "The operator actor requires the reserved operator address" );
                }
            }
            else if( !( LOCAL_UNVERIFIED.equals( provenance ) || AUTHENTICATED.equals( provenance ) )
                    || OPERATOR_ADDRESS.equals( address ) )
            {
                throw new DomainValidationException( "Invalid messaging actor identity" );
            }
            if( sessionId != null )
            {
                sessionId = requireMailbox( sessionId );
            }
        }

        /**
         * Creates an actor with a client-reported identity.
         *
         * @param address reported mailbox address
         * @param sessionId optional nonsecret client instance label
         * @return the local actor
         * @throws DomainValidationException if the address or label is invalid
         */
        public static Actor local( final String address, final String sessionId )
        {
            return new Actor( address, sessionId, LOCAL_UNVERIFIED );
        }

        /**
         * Creates an actor with a verified transport principal.
         *
         * @param principalId principal identifier established by the transport
         * @param sessionId optional nonsecret client instance label
         * @return the authenticated actor
         * @throws DomainValidationException if the principal identifier or label is invalid
         */
        public static Actor authenticated( final String principalId, final String sessionId )
        {
            return new Actor( principalId, sessionId, AUTHENTICATED );
        }

        /**
         * Creates the authority reserved for operator requests.
         *
         * @return the operator actor
         */
        public static Actor operator()
        {
            return new Actor( OPERATOR_ADDRESS, null, OPERATOR );
        }

        /**
         * Validates a directed mailbox address.
         *
         * @param address address to validate
         * @return the validated address
         * @throws DomainValidationException if the address is invalid
         */
        public static String requireMailbox( final String address )
        {
            if( address == null || !MAILBOX.matcher( address ).matches()
                    || OPERATOR_ADDRESS.equalsIgnoreCase( address ) && !OPERATOR_ADDRESS.equals( address ) )
            {
                throw new DomainValidationException( "Invalid messaging mailbox address" );
            }
            return address;
        }
    }
}
