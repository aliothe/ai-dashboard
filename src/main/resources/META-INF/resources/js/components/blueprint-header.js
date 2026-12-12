import { escapeHtml, renderSimpleMarkdown } from '../utils.js';

/**
 * Displays the active blueprint metadata, DRAFT/ACTIVE/PAUSED lifecycle controls, priority gate indicator,
 * one-click Orchestrator brief copy, and blueprint switcher tabs.
 */
class BlueprintHeader extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._snapshot = null;
    this._blueprints = [];
    this._showArchived = false;
  }

  set data({ snapshot, blueprints }) {
    this._snapshot = snapshot;
    this._blueprints = blueprints || [];
    this.render();
  }

  render() {
    if (!this._snapshot) {
      this.shadowRoot.innerHTML = '';
      return;
    }
    const { blueprint, activePriorityTier, totalTasks, completedTasks, completionPercent } = this._snapshot;
    const archivedCount = this._blueprints.filter((b) => b.status === 'ARCHIVED').length;
    const visibleBlueprints = this._showArchived
      ? this._blueprints
      : this._blueprints.filter((b) => b.status !== 'ARCHIVED' || b.id === blueprint.id);

    const blueprintTabs = (visibleBlueprints.length > 1 || archivedCount > 0)
      ? `<div class="blueprint-tabs">
          ${visibleBlueprints.map((b) => `
            <button class="tab ${b.id === blueprint.id ? 'active' : ''}" data-blueprint-id="${escapeHtml(b.id)}">
              <span>${escapeHtml(b.title)}</span>
              <span class="tab-status ${b.status.toLowerCase()}">${escapeHtml(b.status)}</span>
              <span class="tab-badge">${b.priorityLevels} tiers</span>
            </button>
          `).join('')}
          <button class="tab add-tab" id="add-blueprint-tab">+ Add blueprint</button>
          ${archivedCount > 0 ? `<button class="tab archive-toggle" id="toggle-archived">${this._showArchived ? 'Hide archived' : `Show archived (${archivedCount})`}</button>` : ''}
        </div>`
      : '';

    const statusBadgeText = {
      DRAFT: 'Draft · Awaiting approval',
      ACTIVE: 'Active',
      PAUSED: 'Paused',
      COMPLETED: 'Completed',
      ARCHIVED: 'Archived'
    }[blueprint.status] || blueprint.status;

    let lifecycleButtons = '';
    if (blueprint.status === 'DRAFT') {
      lifecycleButtons = `<button class="action-btn approve" id="approve-blueprint-btn">Approve &amp; start blueprint</button>`;
    } else if (blueprint.status === 'ACTIVE') {
      lifecycleButtons = `<button class="action-btn pause" id="pause-blueprint-btn">Pause claiming</button>`;
    } else if (blueprint.status === 'PAUSED') {
      lifecycleButtons = `<button class="action-btn approve" id="resume-blueprint-btn">Resume blueprint</button>`;
    }

    let gateBanner = '';
    if (blueprint.status === 'DRAFT') {
      gateBanner = `
        <div class="gate draft">
          <span class="dot"></span>
          <span><strong>Draft mode:</strong> The Orchestrator and you can add or edit tasks, while Coders and Reviewers are blocked from claiming work until you click <strong>Approve &amp; start blueprint</strong>.</span>
        </div>`;
    } else if (blueprint.status === 'PAUSED') {
      gateBanner = `
        <div class="gate paused">
          <span class="dot"></span>
          <span><strong>Blueprint paused:</strong> Agent claiming, progress updates, and review approvals are paused. Click <strong>Resume blueprint</strong> when ready.</span>
        </div>`;
    } else if (blueprint.status === 'ARCHIVED') {
      gateBanner = `
        <div class="gate archived">
          <span class="dot"></span>
          <span><strong>Archived blueprint:</strong> Read-only historical snapshot.</span>
        </div>`;
    } else if (activePriorityTier) {
      gateBanner = `
        <div class="gate active">
          <span class="dot"></span>
          <span>Active priority gate: <strong>${escapeHtml(activePriorityTier)}</strong> &mdash; lower tiers stay locked until all ${escapeHtml(activePriorityTier)} tasks are coded and approved</span>
        </div>`;
    } else {
      gateBanner = `
        <div class="gate complete">
          <span class="dot"></span>
          <span>All tasks in this blueprint are complete</span>
        </div>`;
    }

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: block;
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-lg);
          padding: 16px 18px;
          box-shadow: var(--shadow-sm);
        }
        .blueprint-tabs {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
          margin-bottom: 14px;
          padding-bottom: 12px;
          border-bottom: 1px solid var(--border-subtle);
        }
        .tab {
          background: var(--bg-surface-elevated);
          color: var(--text-secondary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 6px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
          display: inline-flex;
          align-items: center;
          gap: 6px;
        }
        .tab:hover {
          background: var(--bg-surface-hover);
          color: var(--text-primary);
        }
        .tab:focus-visible,
        button.action-btn:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .tab.active {
          background: var(--accent-primary-bg);
          color: var(--accent-primary);
          border-color: var(--accent-primary-border);
        }
        .tab.add-tab, .tab.archive-toggle {
          background: transparent;
          border-style: dashed;
        }
        .tab.archive-toggle { margin-left: auto; }
        .tab-status {
          font-family: var(--font-mono);
          font-size: 10px;
          padding: 2px 6px;
          border-radius: 4px;
          background: var(--bg-pill-neutral);
          color: var(--text-secondary);
        }
        .tab-status.draft { background: var(--accent-purple-bg); color: var(--accent-purple); }
        .tab-status.active { background: var(--accent-success-bg); color: var(--accent-success); }
        .tab-status.paused { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .tab-badge {
          font-size: 11px;
          font-family: var(--font-mono);
          color: var(--text-muted);
        }
        .top {
          display: flex;
          flex-wrap: wrap;
          align-items: flex-start;
          justify-content: space-between;
          gap: 12px;
        }
        .title-row {
          display: flex;
          align-items: center;
          flex-wrap: wrap;
          gap: 8px;
          margin-bottom: 4px;
        }
        h1 {
          margin: 0;
          font-size: 20px;
          font-weight: 700;
          color: var(--text-primary);
        }
        .status-pill {
          font-family: var(--font-mono);
          font-size: 11px;
          font-weight: 700;
          padding: 3px 9px;
          border-radius: 999px;
          border: 1px solid transparent;
        }
        .status-pill.draft { background: var(--accent-purple-bg); color: var(--accent-purple); border-color: var(--accent-purple-border); }
        .status-pill.active { background: var(--accent-success-bg); color: var(--accent-success); border-color: var(--accent-success-border); }
        .status-pill.paused { background: var(--accent-warning-bg); color: var(--accent-warning); border-color: var(--accent-warning-border); }
        .status-pill.completed { background: var(--accent-success-bg); color: var(--accent-success); border-color: var(--accent-success-border); }
        .status-pill.archived { background: var(--bg-pill-neutral); color: var(--text-secondary); border-color: var(--border-strong); }
        .summary-box {
          margin-top: 10px;
          padding: 12px 14px;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          color: var(--text-secondary);
          font-size: 14px;
          line-height: 1.6;
          max-width: 82ch;
        }
        .summary-box p { margin: 0 0 8px 0; }
        .summary-box p:last-child,
        .summary-box ul:last-child { margin-bottom: 0; }
        .summary-box h3,
        .summary-box h4,
        .summary-box h5 {
          margin: 10px 0 5px 0;
          font-size: 13px;
          font-weight: 700;
          color: var(--text-primary);
          letter-spacing: 0.01em;
        }
        .summary-box h3:first-child,
        .summary-box h4:first-child,
        .summary-box h5:first-child { margin-top: 0; }
        .summary-box ul {
          margin: 0 0 8px 0;
          padding-left: 18px;
        }
        .summary-box li { margin-bottom: 4px; }
        .summary-box strong { color: var(--text-primary); font-weight: 600; }
        .summary-box code {
          font-family: var(--font-mono);
          font-size: 12px;
          background: var(--bg-pill-neutral);
          color: var(--text-primary);
          padding: 1px 5px;
          border-radius: 4px;
        }
        .summary-empty {
          margin: 4px 0 0 0;
          color: var(--text-muted);
          font-size: 13px;
        }
        .actions {
          display: flex;
          flex-wrap: wrap;
          gap: 8px;
          align-items: center;
        }
        button.action-btn {
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 7px 12px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        button.action-btn:hover { background: var(--bg-surface-hover); }
        button.action-btn.primary {
          background: var(--btn-primary-bg);
          border-color: var(--btn-primary-bg);
          color: var(--btn-primary-text);
        }
        button.action-btn.primary:hover {
          background: var(--btn-primary-hover);
          border-color: var(--btn-primary-hover);
        }
        button.action-btn.approve {
          background: var(--btn-approve-bg);
          border-color: var(--btn-approve-bg);
          color: var(--btn-approve-text);
        }
        button.action-btn.approve:hover {
          background: var(--btn-approve-hover);
          border-color: var(--btn-approve-hover);
        }
        button.action-btn.pause {
          background: var(--accent-warning-bg);
          border-color: var(--accent-warning-border);
          color: var(--accent-warning);
        }
        .progress-row {
          margin-top: 14px;
          display: flex;
          align-items: center;
          gap: 12px;
        }
        .track {
          flex: 1;
          height: 8px;
          background: var(--bg-pill-neutral);
          border: 1px solid var(--border-subtle);
          border-radius: 999px;
          overflow: hidden;
        }
        .fill {
          height: 100%;
          background: linear-gradient(90deg, var(--btn-primary-bg), var(--accent-success));
          transition: width 0.25s ease;
        }
        .stats {
          font-family: var(--font-mono);
          font-size: 12px;
          color: var(--text-secondary);
          white-space: nowrap;
        }
        .gate {
          margin-top: 12px;
          padding: 10px 12px;
          border-radius: var(--radius-sm);
          border: 1px solid transparent;
          display: flex;
          align-items: center;
          gap: 9px;
          font-size: 13px;
          line-height: 1.45;
        }
        .gate.active { background: var(--accent-warning-bg); color: var(--accent-warning); border-color: var(--accent-warning-border); }
        .gate.draft { background: var(--accent-purple-bg); color: var(--accent-purple); border-color: var(--accent-purple-border); }
        .gate.paused { background: var(--accent-danger-bg); color: var(--accent-danger); border-color: var(--accent-danger-border); }
        .gate.complete { background: var(--accent-success-bg); color: var(--accent-success); border-color: var(--accent-success-border); }
        .gate.archived { background: var(--bg-pill-neutral); color: var(--text-secondary); border-color: var(--border-strong); }
        .dot {
          width: 8px;
          height: 8px;
          border-radius: 50%;
          background: currentColor;
          flex-shrink: 0;
        }
      </style>
      ${blueprintTabs}
      <div class="top">
        <div>
          <div class="title-row">
            <h1>${escapeHtml(blueprint.title)}</h1>
            <span class="status-pill ${blueprint.status.toLowerCase()}">${escapeHtml(statusBadgeText)}</span>
          </div>
          ${blueprint.summaryMarkdown && blueprint.summaryMarkdown.trim()
            ? `<div class="summary-box">${renderSimpleMarkdown(blueprint.summaryMarkdown)}</div>`
            : `<p class="summary-empty">No blueprint summary provided yet.</p>`}
        </div>
        <div class="actions">
          ${lifecycleButtons}
          ${blueprint.status !== 'ARCHIVED' ? `<button class="action-btn primary" id="add-task-btn">+ Add task</button>` : ''}
          <button class="action-btn" id="copy-brief-btn">Copy Orchestrator brief</button>
          ${visibleBlueprints.length <= 1 && archivedCount === 0 ? `<button class="action-btn" id="add-blueprint-btn">+ Add blueprint</button>` : ''}
          <button class="action-btn" id="edit-blueprint-btn">Blueprint settings (${blueprint.priorityLevels} priorities)</button>
          ${blueprint.status !== 'ARCHIVED' ? `<button class="action-btn" id="archive-blueprint-btn">Archive</button>` : ''}
        </div>
      </div>
      <div class="progress-row">
        <div class="track"><div class="fill" style="width:${completionPercent}%"></div></div>
        <div class="stats">${completedTasks}/${totalTasks} done (${completionPercent}%)</div>
      </div>
      ${gateBanner}
    `;

    this.shadowRoot.getElementById('add-task-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-task', { detail: { priority: activePriorityTier || 'P0' }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('approve-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('approve-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('pause-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('pause-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('resume-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('resume-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('archive-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('archive-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('copy-brief-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('copy-orchestrator-brief', { bubbles: true, composed: true }));
    });
    const addBlueprintBtn = this.shadowRoot.getElementById('add-blueprint-btn') || this.shadowRoot.getElementById('add-blueprint-tab');
    if (addBlueprintBtn) {
      addBlueprintBtn.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('open-new-blueprint', { bubbles: true, composed: true }));
      });
    }
    this.shadowRoot.getElementById('toggle-archived')?.addEventListener('click', () => {
      this._showArchived = !this._showArchived;
      this.render();
    });
    this.shadowRoot.getElementById('edit-blueprint-btn').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-edit-blueprint', { detail: { blueprint }, bubbles: true, composed: true }));
    });
    this.shadowRoot.querySelectorAll('.tab[data-blueprint-id]').forEach((tab) => {
      tab.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('select-blueprint', {
          detail: { blueprintId: tab.dataset.blueprintId },
          bubbles: true,
          composed: true
        }));
      });
    });
  }
}

customElements.define('blueprint-header', BlueprintHeader);
