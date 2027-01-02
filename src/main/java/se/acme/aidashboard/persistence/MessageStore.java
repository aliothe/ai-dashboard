package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.Message;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persists messages and recipient acknowledgements.
 *
 * <p>Callers authorize writes and run related changes in one transaction. Stores scope
 * acknowledgement visibility to the reader's provenance.</p>
 */
public interface MessageStore
{
    /**
     * Loads a message by ID for an authorization check.
     *
     * @param id stored message identifier
     * @param viewer identity that determines acknowledgement visibility
     * @return the stored message, if present
     */
    Optional<Message> findById( String id, Message.Actor viewer );

    /**
     * Loads the original message for an idempotency key.
     *
     * @param sender identity that owns the key
     * @param requestId idempotency key within the sender mailbox
     * @return the stored message, if present
     */
    Optional<Message> findByRequest( Message.Actor sender, String requestId );

    /**
     * Persists a message and assigns its sequence.
     *
     * @param message message with a sequence of zero
     * @param requestId idempotency key within the sender mailbox
     * @return the stored message with its assigned sequence
     */
    Message insert( Message message, String requestId );

    /**
     * Records the first acknowledgement for a recipient mailbox.
     *
     * @param messageId stored message identifier
     * @param actor recipient mailbox identity
     * @param now acknowledgement timestamp
     * @return whether the store inserted a new acknowledgement
     */
    boolean acknowledge( String messageId, Message.Actor actor, Instant now );

    /**
     * Lists one page of visible messages in ascending sequence order.
     *
     * @param actor mailbox identity
     * @param folder inbox, sent, or all for the operator
     * @param afterSequence exclusive sequence cursor
     * @param limit maximum number of messages
     * @return immutable page of matching messages
     */
    List<Message> list( Message.Actor actor, String folder, long afterSequence, int limit );
}
