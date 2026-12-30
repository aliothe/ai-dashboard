package se.acme.aidashboard.service;

import se.acme.aidashboard.core.ObservabilityPolicy;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.ModelTelemetry;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.persistence.ProjectStore;
import se.acme.aidashboard.persistence.TaskStore;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;

/**
 * Computes lightweight per-model telemetry for a project or single blueprint by delegating to
 * {@link ObservabilityPolicy}.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class ModelTelemetryService
{
    private final ProjectStore projectStore;
    private final BlueprintStore blueprintStore;
    private final TaskStore taskStore;

    /**
     * Creates a new {@link ModelTelemetryService}.
     *
     * @param projectStore project persistence store; must not be {@code null}
     * @param blueprintStore blueprint persistence store; must not be {@code null}
     * @param taskStore task persistence store; must not be {@code null}
     */
    @Inject
    public ModelTelemetryService(
            final ProjectStore projectStore,
            final BlueprintStore blueprintStore,
            final TaskStore taskStore )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.blueprintStore = Objects.requireNonNull( blueprintStore, "blueprintStore must not be null" );
        this.taskStore = Objects.requireNonNull( taskStore, "taskStore must not be null" );
    }

    /**
     * Computes per-model Coder and Reviewer telemetry for {@code projectId}.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link ModelTelemetry}
     * @throws ResourceNotFoundException if the project does not exist
     */
    public List<ModelTelemetry> getProjectTelemetry( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
        final List<Task> tasks = taskStore.findByProjectId( projectId );
        final List<TaskEvent> events = taskStore.findEventsByProjectId( projectId );
        return ObservabilityPolicy.computeModelTelemetry( tasks, events );
    }

    /**
     * Computes per-model Coder and Reviewer telemetry scoped to a single {@code blueprintId}.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return unmodifiable list of {@link ModelTelemetry}
     * @throws ResourceNotFoundException if the blueprint does not exist
     */
    public List<ModelTelemetry> getBlueprintTelemetry( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        blueprintStore.findById( blueprintId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
        final List<Task> tasks = taskStore.findByBlueprintId( blueprintId );
        final List<TaskEvent> events = taskStore.findEventsByBlueprintId( blueprintId );
        return ObservabilityPolicy.computeModelTelemetry( tasks, events );
    }
}
