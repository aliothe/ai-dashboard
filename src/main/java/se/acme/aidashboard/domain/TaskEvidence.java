package se.acme.aidashboard.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;
import java.util.Objects;

/**
 * Structured work evidence attached by a Coder when submitting a task for review.
 *
 * <p>Thread safety: Immutable value object containing an unmodifiable file list.</p>
 *
 * @param branchOrCommit git branch name or commit SHA, or empty string
 * @param changedFiles list of modified file paths
 * @param testCommand test command executed by the agent, or empty string
 * @param testSummary concise test outcome summary (for example, {@code "28 passed, 0 failed"})
 * @param diffSummary concise summary of behavioral changes
 */
public record TaskEvidence(
        String branchOrCommit,
        List<String> changedFiles,
        String testCommand,
        String testSummary,
        String diffSummary )
{
    private static final TaskEvidence EMPTY = new TaskEvidence( "", List.of(), "", "", "" );

    public TaskEvidence
    {
        branchOrCommit = branchOrCommit == null ? "" : branchOrCommit.trim();
        changedFiles = changedFiles == null
                ? List.of()
                : changedFiles.stream()
                        .filter( Objects::nonNull )
                        .map( String::trim )
                        .filter( s -> !s.isEmpty() )
                        .distinct()
                        .toList();
        testCommand = testCommand == null ? "" : testCommand.trim();
        testSummary = testSummary == null ? "" : testSummary.trim();
        diffSummary = diffSummary == null ? "" : diffSummary.trim();
    }

    /**
     * Returns the shared empty {@link TaskEvidence} singleton.
     *
     * @return empty {@link TaskEvidence}
     */
    public static TaskEvidence empty()
    {
        return EMPTY;
    }

    /**
     * Returns {@code true} if no evidence fields have been populated.
     *
     * @return {@code true} when all fields are empty
     */
    @JsonIgnore
    public boolean isEmpty()
    {
        return branchOrCommit.isEmpty()
                && changedFiles.isEmpty()
                && testCommand.isEmpty()
                && testSummary.isEmpty()
                && diffSummary.isEmpty();
    }
}
