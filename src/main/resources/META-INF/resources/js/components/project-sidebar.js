import { escapeHtml } from '../utils.js';

/**
 * Sidebar displaying top-level projects, active priority gates, and quick actions.
 */
class ProjectSidebar extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._projects = [];
    this._selectedProjectId = null;
  }

  set data({ projects, selectedProjectId }) {
    this._projects = projects || [];
    this._selectedProjectId = selectedProjectId || null;
    this.render();
  }

  render() {
    const itemsHtml = this._projects.length === 0
      ? `<div class="empty">No projects yet. Create one to configure your AI team and blueprint.</div>`
      : this._projects.map((summary) => {
          const p = summary.project;
          const active = p.id === this._selectedProjectId ? 'selected' : '';
          const gatePill = summary.activePriorityTier
            ? `<span class="gate-pill">${escapeHtml(summary.activePriorityTier)} active</span>`
            : `<span class="gate-pill done">Complete</span>`;
          const waitingPill = summary.awaitingUserInputCount > 0
            ? `<span class="waiting-pill">${summary.awaitingUserInputCount} waiting on you</span>`
            : '';
          return `
            <button class="project-item ${active}" data-project-id="${escapeHtml(p.id)}">
              <div class="row-top">
                <span class="name">${escapeHtml(p.name)}</span>
                <div class="pills">${waitingPill}${gatePill}</div>
              </div>
              <div class="meta">
                <span class="orch">Orch: ${escapeHtml(summary.team.orchestratorModelId)}</span>
                <span>${summary.completedTasks}/${summary.totalTasks} tasks</span>
              </div>
              <div class="bar-track">
                <div class="bar-fill" style="width:${summary.completionPercent}%"></div>
              </div>
            </button>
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
          gap: 8px;
        }
        .empty {
          padding: 16px;
          color: var(--text-muted);
          font-size: 13px;
          text-align: center;
        }
        .project-item {
          text-align: left;
          width: 100%;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 11px 12px;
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
          margin-bottom: 6px;
        }
        .name {
          font-weight: 600;
          font-size: 14px;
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
          font-size: 11px;
          padding: 2px 6px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          font-weight: 600;
        }
        .gate-pill.done {
          background: var(--accent-success-bg);
          color: var(--accent-success);
        }
        .meta {
          display: flex;
          justify-content: space-between;
          font-size: 12px;
          color: var(--text-secondary);
          margin-bottom: 8px;
          gap: 6px;
        }
        .orch {
          font-family: var(--font-mono);
          font-size: 11px;
          overflow: hidden;
          text-overflow: ellipsis;
          white-space: nowrap;
        }
        .bar-track {
          height: 5px;
          border-radius: 999px;
          background: var(--border-subtle);
          overflow: hidden;
        }
        .bar-fill {
          height: 100%;
          background: var(--accent-success);
          transition: width 0.25s ease;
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
    this.shadowRoot.querySelectorAll('.project-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('select-project', {
          detail: { projectId: btn.dataset.projectId },
          bubbles: true,
          composed: true
        }));
      });
    });
  }
}

customElements.define('project-sidebar', ProjectSidebar);
