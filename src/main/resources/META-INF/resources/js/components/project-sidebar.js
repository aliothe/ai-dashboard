import { escapeHtml } from '../utils.js';

/**
 * Sidebar displaying top-level projects with multi-blueprint summaries, expandable nested blueprint trees,
 * active priority gates, waiting-on-you indicators, and quick creation actions.
 */
class ProjectSidebar extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._projects = [];
    this._selectedProjectId = null;
    this._selectedBlueprintId = null;
    this._showArchived = false;
    this._expandedProjects = new Set();
  }

  set data({ projects, selectedProjectId, selectedBlueprintId, showArchived }) {
    this._projects = projects || [];
    if (selectedProjectId && selectedProjectId !== this._selectedProjectId) {
      this._expandedProjects.add(selectedProjectId);
    }
    this._selectedProjectId = selectedProjectId || null;
    this._selectedBlueprintId = selectedBlueprintId || null;
    this._showArchived = Boolean(showArchived);
    this.render();
  }

  _computeProjectStatusPill(summary, nonArchivedBlueprints) {
    if (summary.activePriorityTier) {
      return `<span class="gate-pill active">${escapeHtml(summary.activePriorityTier)} active</span>`;
    }
    if (nonArchivedBlueprints.some((bs) => bs.blueprint.status === 'DRAFT')) {
      return `<span class="gate-pill draft">Draft</span>`;
    }
    if (nonArchivedBlueprints.some((bs) => bs.blueprint.status === 'PAUSED')) {
      return `<span class="gate-pill paused">Paused</span>`;
    }
    if (nonArchivedBlueprints.length > 0 && summary.totalTasks > 0 && summary.completedTasks >= summary.totalTasks) {
      return `<span class="gate-pill done">Complete</span>`;
    }
    if (nonArchivedBlueprints.length > 0) {
      return `<span class="gate-pill ready">Ready</span>`;
    }
    return `<span class="gate-pill archived">Archived</span>`;
  }

  _blueprintStatusBadge(bs) {
    const status = bs.blueprint.status;
    if (bs.activePriorityTier && status === 'ACTIVE') {
      return `<span class="bp-tier active">${escapeHtml(bs.activePriorityTier)}</span>`;
    }
    if (status === 'DRAFT') {
      return `<span class="bp-tier draft">Draft</span>`;
    }
    if (status === 'PAUSED') {
      return `<span class="bp-tier paused">Paused</span>`;
    }
    if (status === 'ARCHIVED') {
      return `<span class="bp-tier archived">Archived</span>`;
    }
    if (status === 'COMPLETED' || (bs.totalTasks > 0 && bs.completedTasks >= bs.totalTasks)) {
      return `<span class="bp-tier done">Done</span>`;
    }
    return `<span class="bp-tier ready">Ready</span>`;
  }

  render() {
    const itemsHtml = this._projects.length === 0
      ? `<div class="empty">No projects yet. Create one to configure your AI team and blueprints.</div>`
      : this._projects.map((summary) => {
          const p = summary.project;
          const isSelectedProject = p.id === this._selectedProjectId;
          const isExpanded = this._expandedProjects.has(p.id);
          const allBlueprints = summary.blueprints || [];
          const nonArchived = allBlueprints.filter((bs) => bs.blueprint.status !== 'ARCHIVED');
          const archivedCount = allBlueprints.length - nonArchived.length;
          const visibleBlueprints = this._showArchived
            ? allBlueprints
            : allBlueprints.filter((bs) => bs.blueprint.status !== 'ARCHIVED' || bs.blueprint.id === this._selectedBlueprintId);
          const hiddenArchivedCount = allBlueprints.length - visibleBlueprints.length;

          const bpCount = nonArchived.length > 0 ? nonArchived.length : (summary.blueprintCount || allBlueprints.length);
          const bpCountTitle = archivedCount > 0 ? `${bpCount} active/open, ${archivedCount} archived` : `${bpCount} blueprint${bpCount === 1 ? '' : 's'}`;
          const gatePill = this._computeProjectStatusPill(summary, nonArchived);
          const waitingPill = summary.awaitingUserInputCount > 0
            ? `<span class="waiting-pill" title="${summary.awaitingUserInputCount} task(s) waiting on your input">${summary.awaitingUserInputCount} waiting</span>`
            : '';

          const treeHtml = isExpanded ? `
            <div class="bp-tree" role="group" aria-label="Blueprints in ${escapeHtml(p.name)}">
              ${visibleBlueprints.map((bs) => {
                const b = bs.blueprint;
                const isSelectedBp = isSelectedProject && b.id === this._selectedBlueprintId;
                const statusClass = b.status.toLowerCase();
                const waitingChip = bs.awaitingUserInputCount > 0
                  ? `<span class="bp-waiting" title="${bs.awaitingUserInputCount} task(s) waiting on you"><span class="pulse-dot"></span>${bs.awaitingUserInputCount}</span>`
                  : (bs.needsHumanCount > 0
                      ? `<span class="bp-attention" title="${bs.needsHumanCount} item(s) need attention">!${bs.needsHumanCount}</span>`
                      : '');
                return `
                  <button
                    type="button"
                    class="bp-item ${isSelectedBp ? 'selected' : ''} ${statusClass}"
                    data-project-id="${escapeHtml(p.id)}"
                    data-blueprint-id="${escapeHtml(b.id)}"
                    ${isSelectedBp ? 'aria-current="page"' : ''}
                  >
                    <span class="bp-dot ${statusClass}" aria-hidden="true"></span>
                    <span class="bp-title" title="${escapeHtml(b.title)}">
                      ${b.defaultBlueprint ? `<span class="default-star" title="Default blueprint">&#9733;</span>` : ''}
                      ${escapeHtml(b.title)}
                    </span>
                    <span class="bp-meta">
                      ${waitingChip}
                      ${this._blueprintStatusBadge(bs)}
                      <span class="bp-count">${bs.completedTasks}/${bs.totalTasks}</span>
                    </span>
                  </button>
                `;
              }).join('')}
              ${hiddenArchivedCount > 0 ? `
                <div class="bp-archived-note">
                  <span>${hiddenArchivedCount} archived blueprint${hiddenArchivedCount === 1 ? '' : 's'} hidden</span>
                  ${isSelectedProject ? `<button type="button" class="link-btn" data-toggle-archived="true">Show</button>` : ''}
                </div>
              ` : ''}
              ${isSelectedProject ? `
                <button type="button" class="btn-add-bp" id="sidebar-add-blueprint">+ New blueprint</button>
              ` : ''}
            </div>
          ` : '';

          return `
            <div class="project-group ${isSelectedProject ? 'selected' : ''}">
              <div class="project-row">
                <button
                  type="button"
                  class="expand-btn"
                  data-toggle-project="${escapeHtml(p.id)}"
                  aria-expanded="${isExpanded}"
                  aria-label="${isExpanded ? 'Collapse' : 'Expand'} blueprints for ${escapeHtml(p.name)}"
                  title="${isExpanded ? 'Collapse blueprints' : 'Show blueprints'}"
                >${isExpanded ? '&#9662;' : '&#9656;'}</button>
                <button
                  type="button"
                  class="project-item ${isSelectedProject ? 'selected' : ''}"
                  data-project-id="${escapeHtml(p.id)}"
                  ${isSelectedProject ? 'aria-current="true"' : ''}
                >
                  <div class="row-top">
                    <span class="name" title="${escapeHtml(p.name)}">${escapeHtml(p.name)}</span>
                    <div class="pills">${waitingPill}${gatePill}</div>
                  </div>
                  <div class="meta">
                    <span class="orch" title="Project default Orchestrator: ${escapeHtml(summary.team.orchestratorModelId)}">Orch: ${escapeHtml(summary.team.orchestratorModelId)}</span>
                    <span class="counts" title="${escapeHtml(bpCountTitle)}">${bpCount} bp &middot; ${summary.completedTasks}/${summary.totalTasks}</span>
                  </div>
                  <div class="bar-track">
                    <div class="bar-fill" style="width:${summary.completionPercent}%"></div>
                  </div>
                </button>
              </div>
              ${treeHtml}
            </div>
          `;
        }).join('');

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: flex;
          flex-direction: column;
          height: 100%;
          background: var(--bg-surface);
          border-right: 1px solid var(--border-subtle);
        }
        .header {
          padding: 16px;
          border-bottom: 1px solid var(--border-subtle);
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 8px;
        }
        h2 {
          margin: 0;
          font-size: 13px;
          text-transform: uppercase;
          letter-spacing: 0.06em;
          color: var(--text-secondary);
        }
        .btn-new {
          background: var(--btn-primary-bg);
          color: var(--btn-primary-text);
          border: none;
          border-radius: var(--radius-sm);
          padding: 6px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        .btn-new:hover { background: var(--btn-primary-hover); }
        button:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .list {
          flex: 1;
          overflow-y: auto;
          padding: 10px;
          display: flex;
          flex-direction: column;
          gap: 10px;
        }
        .empty {
          padding: 16px;
          color: var(--text-muted);
          font-size: 13px;
          text-align: center;
        }
        .project-group {
          display: flex;
          flex-direction: column;
          gap: 4px;
        }
        .project-row {
          display: flex;
          align-items: stretch;
          gap: 4px;
        }
        .expand-btn {
          width: 22px;
          flex-shrink: 0;
          background: transparent;
          border: 1px solid transparent;
          border-radius: var(--radius-sm);
          color: var(--text-muted);
          cursor: pointer;
          font-size: 11px;
          padding: 0;
          display: grid;
          place-items: center;
        }
        .expand-btn:hover {
          background: var(--bg-surface-hover);
          color: var(--text-primary);
        }
        .project-item {
          text-align: left;
          flex: 1;
          min-width: 0;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 10px 11px;
          color: var(--text-primary);
          cursor: pointer;
          transition: border-color 0.15s ease, background 0.15s ease;
        }
        .project-item:hover {
          background: var(--bg-surface-hover);
          border-color: var(--border-strong);
        }
        .project-item.selected {
          border-color: var(--accent-primary);
          background: var(--accent-primary-bg);
        }
        .row-top {
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 6px;
          margin-bottom: 5px;
        }
        .name {
          font-weight: 600;
          font-size: 13px;
          overflow: hidden;
          text-overflow: ellipsis;
          white-space: nowrap;
        }
        .pills {
          display: flex;
          align-items: center;
          gap: 4px;
          flex-shrink: 0;
        }
        .waiting-pill {
          font-size: 10px;
          font-weight: 700;
          padding: 2px 6px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning);
          white-space: nowrap;
        }
        .gate-pill {
          flex-shrink: 0;
          font-family: var(--font-mono);
          font-size: 10px;
          padding: 2px 6px;
          border-radius: 999px;
          font-weight: 600;
        }
        .gate-pill.active, .gate-pill.paused {
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
        }
        .gate-pill.draft {
          background: var(--accent-purple-bg);
          color: var(--accent-purple);
        }
        .gate-pill.done {
          background: var(--accent-success-bg);
          color: var(--accent-success);
        }
        .gate-pill.ready, .gate-pill.archived {
          background: var(--bg-pill-neutral);
          color: var(--text-secondary);
        }
        .meta {
          display: flex;
          justify-content: space-between;
          font-size: 11px;
          color: var(--text-secondary);
          margin-bottom: 7px;
          gap: 6px;
        }
        .orch {
          font-family: var(--font-mono);
          font-size: 10px;
          overflow: hidden;
          text-overflow: ellipsis;
          white-space: nowrap;
        }
        .counts {
          flex-shrink: 0;
          font-family: var(--font-mono);
          font-size: 10px;
          color: var(--text-muted);
        }
        .bar-track {
          height: 4px;
          border-radius: 999px;
          background: var(--border-subtle);
          overflow: hidden;
        }
        .bar-fill {
          height: 100%;
          background: var(--accent-success);
          transition: width 0.25s ease;
        }
        .bp-tree {
          margin-left: 26px;
          padding-left: 8px;
          border-left: 1px solid var(--border-subtle);
          display: flex;
          flex-direction: column;
          gap: 4px;
        }
        .bp-item {
          display: flex;
          align-items: center;
          gap: 6px;
          width: 100%;
          text-align: left;
          background: transparent;
          border: 1px solid transparent;
          border-radius: var(--radius-sm);
          padding: 6px 8px;
          color: var(--text-secondary);
          font-size: 12px;
          cursor: pointer;
          transition: background 0.12s ease, border-color 0.12s ease;
        }
        .bp-item:hover {
          background: var(--bg-surface-hover);
          color: var(--text-primary);
          border-color: var(--border-subtle);
        }
        .bp-item.selected {
          background: var(--accent-primary-bg);
          border-color: var(--accent-primary-border);
          color: var(--text-primary);
          font-weight: 600;
        }
        .bp-item.archived {
          opacity: 0.72;
        }
        .bp-dot {
          width: 7px;
          height: 7px;
          border-radius: 50%;
          flex-shrink: 0;
          background: var(--text-muted);
        }
        .bp-dot.active { background: var(--accent-success); }
        .bp-dot.draft { background: var(--accent-purple); }
        .bp-dot.paused { background: var(--accent-warning); }
        .bp-dot.completed { background: var(--accent-primary); }
        .bp-dot.archived { background: var(--text-muted); }
        .bp-title {
          flex: 1;
          min-width: 0;
          overflow: hidden;
          text-overflow: ellipsis;
          white-space: nowrap;
        }
        .default-star {
          color: var(--accent-warning);
          font-size: 10px;
          margin-right: 2px;
        }
        .bp-meta {
          display: inline-flex;
          align-items: center;
          gap: 4px;
          flex-shrink: 0;
        }
        .bp-tier {
          font-family: var(--font-mono);
          font-size: 10px;
          padding: 1px 5px;
          border-radius: 4px;
          font-weight: 600;
        }
        .bp-tier.active { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .bp-tier.draft { background: var(--accent-purple-bg); color: var(--accent-purple); }
        .bp-tier.paused { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .bp-tier.done { background: var(--accent-success-bg); color: var(--accent-success); }
        .bp-tier.ready, .bp-tier.archived { background: var(--bg-pill-neutral); color: var(--text-secondary); }
        .bp-count {
          font-family: var(--font-mono);
          font-size: 10px;
          color: var(--text-muted);
        }
        .bp-waiting {
          display: inline-flex;
          align-items: center;
          gap: 3px;
          font-family: var(--font-mono);
          font-size: 10px;
          font-weight: 700;
          padding: 1px 5px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning);
        }
        .bp-attention {
          font-family: var(--font-mono);
          font-size: 10px;
          font-weight: 700;
          padding: 1px 5px;
          border-radius: 999px;
          background: var(--accent-danger-bg);
          color: var(--accent-danger);
        }
        .pulse-dot {
          width: 5px;
          height: 5px;
          border-radius: 50%;
          background: currentColor;
          animation: bp-pulse 1.4s infinite;
        }
        @keyframes bp-pulse {
          0%, 100% { opacity: 1; }
          50% { opacity: 0.35; }
        }
        .bp-archived-note {
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 6px;
          padding: 3px 8px;
          font-size: 11px;
          color: var(--text-muted);
        }
        .link-btn {
          background: transparent;
          border: none;
          color: var(--accent-primary);
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
          padding: 0;
        }
        .link-btn:hover { text-decoration: underline; }
        .btn-add-bp {
          width: 100%;
          text-align: left;
          background: transparent;
          color: var(--text-secondary);
          border: 1px dashed var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 5px 8px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
          margin-top: 2px;
        }
        .btn-add-bp:hover {
          color: var(--text-primary);
          border-color: var(--accent-primary);
          background: var(--bg-surface-hover);
        }
        .footer {
          padding: 12px 16px;
          border-top: 1px solid var(--border-subtle);
        }
        .btn-models {
          width: 100%;
          background: transparent;
          color: var(--text-secondary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 8px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        .btn-models:hover {
          color: var(--text-primary);
          background: var(--bg-surface-hover);
        }
      </style>
      <div class="header">
        <h2>Projects</h2>
        <button class="btn-new" id="new-project">+ Project</button>
      </div>
      <div class="list">${itemsHtml}</div>
      <div class="footer">
        <button class="btn-models" id="manage-models">Manage model catalog</button>
      </div>
    `;

    this.shadowRoot.getElementById('new-project').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-project', { bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('manage-models').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-models-modal', { bubbles: true, composed: true }));
    });
    this.shadowRoot.querySelectorAll('.expand-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const id = btn.dataset.toggleProject;
        if (this._expandedProjects.has(id)) {
          this._expandedProjects.delete(id);
        } else {
          this._expandedProjects.add(id);
        }
        this.render();
      });
    });
    this.shadowRoot.querySelectorAll('.project-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        this._expandedProjects.add(btn.dataset.projectId);
        this.dispatchEvent(new CustomEvent('select-project', {
          detail: { projectId: btn.dataset.projectId },
          bubbles: true,
          composed: true
        }));
      });
    });
    this.shadowRoot.querySelectorAll('.bp-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('select-project-blueprint', {
          detail: {
            projectId: btn.dataset.projectId,
            blueprintId: btn.dataset.blueprintId
          },
          bubbles: true,
          composed: true
        }));
      });
    });
    this.shadowRoot.getElementById('sidebar-add-blueprint')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-blueprint', { bubbles: true, composed: true }));
    });
    this.shadowRoot.querySelectorAll('[data-toggle-archived]').forEach((btn) => {
      btn.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('toggle-show-archived', { bubbles: true, composed: true }));
      });
    });
  }
}

customElements.define('project-sidebar', ProjectSidebar);
