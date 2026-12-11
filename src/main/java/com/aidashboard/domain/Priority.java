package com.aidashboard.domain;

import java.util.Locale;
import java.util.Objects;

/**
 * Represents a zero-based priority rank within an overview plan, where {@code 0} ({@code P0}) is the highest priority.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param rank non-negative zero-based priority rank
 */
public record Priority( int rank ) implements Comparable<Priority>
{
    /** Minimum allowed number of priority levels per overview plan. */
    public static final int MIN_LEVELS = 1;

    /** Maximum allowed number of priority levels per overview plan. */
    public static final int MAX_LEVELS = 10;

    /** Default number of priority levels when none is specified. */
    public static final int DEFAULT_LEVELS = 3;

    public Priority
    {
        if( rank < 0 || rank >= MAX_LEVELS )
        {
            throw new DomainValidationException(
                    "Priority rank must be between 0 and " + ( MAX_LEVELS - 1 ) + ", got: " + rank );
        }
    }

    /**
     * Creates a {@link Priority} from a zero-based integer rank.
     *
     * @param rank zero-based priority rank
     * @return the corresponding {@link Priority}
     * @throws DomainValidationException if {@code rank} is outside {@code [0, MAX_LEVELS - 1]}
     */
    public static Priority ofRank( final int rank )
    {
        return new Priority( rank );
    }

    /**
     * Parses a priority label such as {@code "P0"}, {@code "p1"}, or a numeric rank string such as {@code "0"}.
     *
     * @param raw priority label or numeric string; must not be {@code null} or blank
     * @return the parsed {@link Priority}
     * @throws DomainValidationException if {@code raw} cannot be parsed into a valid priority rank
     */
    public static Priority parse( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "Priority must not be blank" );
        }
        final String normalized = raw.trim().toUpperCase( Locale.ROOT );
        final String digits = normalized.startsWith( "P" ) ? normalized.substring( 1 ) : normalized;
        try
        {
            return ofRank( Integer.parseInt( digits ) );
        }
        catch( final NumberFormatException e )
        {
            throw new DomainValidationException( "Invalid priority value: '" + raw + "'. Expected P0..P9 or 0..9." );
        }
    }

    /**
     * Validates that a plan priority level count is within {@link #MIN_LEVELS} and {@link #MAX_LEVELS}.
     *
     * @param priorityLevels configured number of priority tiers
     * @throws DomainValidationException if {@code priorityLevels} is out of bounds
     */
    public static void validateLevelCount( final int priorityLevels )
    {
        if( priorityLevels < MIN_LEVELS || priorityLevels > MAX_LEVELS )
        {
            throw new DomainValidationException(
                    "priorityLevels must be between " + MIN_LEVELS + " and " + MAX_LEVELS
                            + ", got: " + priorityLevels );
        }
    }

    /**
     * Verifies that this priority fits within the configured priority levels of a plan.
     *
     * @param priorityLevels configured number of priority tiers on the plan
     * @throws DomainValidationException if {@code rank >= priorityLevels}
     */
    public void validateWithin( final int priorityLevels )
    {
        validateLevelCount( priorityLevels );
        if( rank >= priorityLevels )
        {
            throw new DomainValidationException(
                    "Priority " + label() + " exceeds the plan's configured " + priorityLevels
                            + " priority levels (allowed: P0..P" + ( priorityLevels - 1 ) + ")" );
        }
    }

    /**
     * Returns the display label for this priority (for example, {@code "P0"}).
     *
     * @return the priority label
     */
    public String label()
    {
        return "P" + rank;
    }

    /**
     * Returns {@code true} if this priority strictly outranks {@code other}.
     *
     * @param other the priority to compare against; must not be {@code null}
     * @return {@code true} when {@code this.rank < other.rank}
     */
    public boolean isHigherThan( final Priority other )
    {
        Objects.requireNonNull( other, "other must not be null" );
        return this.rank < other.rank;
    }

    @Override
    public int compareTo( final Priority other )
    {
        return Integer.compare( this.rank, other.rank );
    }
}
