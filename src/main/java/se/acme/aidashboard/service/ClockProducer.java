package se.acme.aidashboard.service;

import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

import java.time.Clock;

/**
 * Provides the UTC system {@link Clock} for CDI injection across imperative-shell services.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@Singleton
public final class ClockProducer
{
    /**
     * Produces the UTC system clock.
     *
     * @return {@link Clock#systemUTC()}
     */
    @Produces
    @Singleton
    public Clock systemUtcClock()
    {
        return Clock.systemUTC();
    }
}
