import { BRIEF_HARNESSES } from '../orchestrator-brief.js';
import { escapeHtml, renderSimpleMarkdown } from '../utils.js';

/**
 * Displays the always-visible blueprint switcher tab bar, active blueprint metadata, lifecycle controls
 * (Approve, Pause, Resume, Complete, Archive, Unarchive, Set as default), priority gate indicator,
 * and one-click Orchestrator brief copy.
 */
class BlueprintHeader extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._snapshot = null;
    this._blueprintSummaries = [];
    this._showArchived = false;
    this._projectName = '';
  }

  set data({ snapshot, blueprintSummaries, blueprints, showArchived, projectName }) {
    this._snapshot = snapshot;
    const rawList = blueprintSummaries || blueprints || [];
    this._blueprintSummaries = rawList.map((item) => (
      item && item.blueprint
        ? item
        : {
            blueprint: item,
            activePriorityTier: null,
            totalTasks: 0,
            completedTasks: 0,
            completionPercent: 0,
            awaitingUserInputCount: 0,
            needsHumanCount: 0,
            blueprintOverrideApplied: false
          }
    ));
    this._showArchived = Boolean(showArchived);
    this._projectName = projectName || '';
    this.render();
  }

  render() {
    if (!this._snapshot) {
      this.shadowRoot.innerHTML = '';
      return;
    }
    const { blueprint, activePriorityTier, totalTasks, completedTasks, completionPercent } = this._snapshot;
    const archivedCount = this._blueprintSummaries.filter((bs) => bs.blueprint.status === 'ARCHIVED').length;
    const visibleBlueprints = this._showArchived
      ? this._blueprintSummaries
      : this._blueprintSummaries.filter((bs) => bs.blueprint.status !== 'ARCHIVED' || bs.blueprint.id === blueprint.id);

    const blueprintTabs = `
      <div class="blueprint-bar">
        <div class="blueprint-tabs" role="tablist" aria-label="Blueprints in ${escapeHtml(this._projectName || 'project')}">
          ${visibleBlueprints.map((bs) => {
            const b = bs.blueprint;
            const isActive = b.id === blueprint.id;
            const progressText = bs.activePriorityTier
              ? `${bs.activePriorityTier} · ${bs.completedTasks}/${bs.totalTasks}`
              : (bs.totalTasks > 0 ? `${bs.completedTasks}/${bs.totalTasks}` : `${b.priorityLevels} tiers`);
            const attentionPill = bs.awaitingUserInputCount > 0
              ? `<span class="tab-waiting" title="${bs.awaitingUserInputCount} task(s) waiting on you"><span class="pulse-dot"></span>${bs.awaitingUserInputCount}</span>`
              : (bs.needsHumanCount > 0
                  ? `<span class="tab-attention" title="${bs.needsHumanCount} item(s) need attention">!${bs.needsHumanCount}</span>`
                  : '');
            return `
              <button
                type="button"
                role="tab"
                aria-selected="${isActive ? 'true' : 'false'}"
                class="tab ${isActive ? 'active' : ''} ${b.status === 'ARCHIVED' ? 'is-archived' : ''}"
                data-blueprint-id="${escapeHtml(b.id)}"
              >
                ${b.defaultBlueprint ? `<span class="default-star" title="Default blueprint">&#9733;</span>` : ''}
                <span class="tab-title">${escapeHtml(b.title)}</span>
                <span class="tab-status ${b.status.toLowerCase()}">${escapeHtml(b.status)}</span>
                <span class="tab-badge">${escapeHtml(progressText)}</span>
                ${attentionPill}
              </button>
            `;
          }).join('')}
        </div>
        <div class="blueprint-bar-actions">
          <button type="button" class="tab add-tab" id="add-blueprint-tab">+ New blueprint</button>
          ${archivedCount > 0 ? `<button type="button" class="tab archive-toggle" id="toggle-archived" aria-pressed="${this._showArchived ? 'true' : 'false'}">${this._showArchived ? 'Hide archived' : `Show archived (${archivedCount})`}</button>` : ''}
        </div>
      </div>
    `;

    const statusBadgeText = {
      DRAFT: 'Draft · Awaiting approval',
      ACTIVE: 'Active',
      PAUSED: 'Paused',
      COMPLETED: 'Completed',
      ARCHIVED: 'Archived'
    }[blueprint.status] || blueprint.status;

    let lifecycleButtons = '';
    if (blueprint.status === 'DRAFT') {
      lifecycleButtons = `<button type="button" class="action-btn approve" id="approve-blueprint-btn">Approve &amp; start blueprint</button>`;
    } else if (blueprint.status === 'ACTIVE') {
      lifecycleButtons = `
        <button type="button" class="action-btn pause" id="pause-blueprint-btn">Pause claiming</button>
        <button type="button" class="action-btn" id="complete-blueprint-btn">Complete</button>
      `;
    } else if (blueprint.status === 'PAUSED') {
      lifecycleButtons = `
        <button type="button" class="action-btn approve" id="resume-blueprint-btn">Resume blueprint</button>
        <button type="button" class="action-btn" id="complete-blueprint-btn">Complete</button>
      `;
    } else if (blueprint.status === 'ARCHIVED') {
      lifecycleButtons = `<button type="button" class="action-btn approve" id="unarchive-blueprint-btn">Unarchive to draft</button>`;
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
          <span><strong>Archived blueprint:</strong> Read-only historical snapshot. Click <strong>Unarchive to draft</strong> to reopen it.</span>
        </div>`;
    } else if (blueprint.status === 'COMPLETED') {
      gateBanner = `
        <div class="gate complete">
          <span class="dot"></span>
          <span><strong>Blueprint completed:</strong> Marked complete (${completedTasks}/${totalTasks} tasks done).</span>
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
        .blueprint-bar {
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 10px;
          margin-bottom: 14px;
          padding-bottom: 12px;
          border-bottom: 1px solid var(--border-subtle);
          flex-wrap: wrap;
        }
        .blueprint-tabs {
          display: flex;
          align-items: center;
          gap: 6px;
          flex: 1 1 320px;
          min-width: 0;
          overflow-x: auto;
          padding-bottom: 2px;
          scrollbar-width: thin;
        }
        .blueprint-bar-actions {
          display: flex;
          align-items: center;
          gap: 6px;
          flex-shrink: 0;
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
          white-space: nowrap;
          flex-shrink: 0;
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
        .tab.is-archived {
          opacity: 0.78;
        }
        .tab.add-tab {
          background: var(--bg-surface-elevated);
          border-style: dashed;
          border-color: var(--accent-primary-border);
          color: var(--accent-primary);
        }
        .tab.add-tab:hover {
          background: var(--accent-primary-bg);
        }
        .tab.archive-toggle {
          background: transparent;
          border-style: dashed;
        }
        .default-star {
          color: var(--accent-warning);
          font-size: 11px;
        }
        .tab-title {
          max-width: 190px;
          overflow: hidden;
          text-overflow: ellipsis;
        }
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
        .tab-status.completed { background: var(--accent-primary-bg); color: var(--accent-primary); }
        .tab-badge {
          font-size: 11px;
          font-family: var(--font-mono);
          color: var(--text-muted);
        }
        .tab-waiting {
          display: inline-flex;
          align-items: center;
          gap: 4px;
          font-family: var(--font-mono);
          font-size: 10px;
          font-weight: 700;
          padding: 1px 6px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning);
        }
        .tab-attention {
          font-family: var(--font-mono);
          font-size: 10px;
          font-weight: 700;
          padding: 1px 6px;
          border-radius: 999px;
          background: var(--accent-danger-bg);
          color: var(--accent-danger);
        }
        .pulse-dot {
          width: 6px;
          height: 6px;
          border-radius: 50%;
          background: currentColor;
          animation: bp-tab-pulse 1.4s infinite;
        }
        @keyframes bp-tab-pulse {
          0%, 100% { opacity: 1; }
          50% { opacity: 0.35; }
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
        .project-crumb {
          font-size: 11px;
          font-weight: 600;
          text-transform: uppercase;
          letter-spacing: 0.05em;
          color: var(--text-muted);
          margin-bottom: 3px;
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
        .status-pill.completed { background: var(--accent-primary-bg); color: var(--accent-primary); border-color: var(--accent-primary-border); }
        .status-pill.archived { background: var(--bg-pill-neutral); color: var(--text-secondary); border-color: var(--border-strong); }
        .default-pill {
          font-size: 11px;
          font-weight: 600;
          padding: 2px 8px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning-border);
        }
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
          ${this._projectName ? `<div class="project-crumb">${escapeHtml(this._projectName)}</div>` : ''}
          <div class="title-row">
            <h1>${escapeHtml(blueprint.title)}</h1>
            <span class="status-pill ${blueprint.status.toLowerCase()}">${escapeHtml(statusBadgeText)}</span>
            ${blueprint.defaultBlueprint ? `<span class="default-pill">&#9733; Default</span>` : ''}
          </div>
          ${blueprint.summaryMarkdown && blueprint.summaryMarkdown.trim()
            ? `<div class="summary-box">${renderSimpleMarkdown(blueprint.summaryMarkdown)}</div>`
            : `<p class="summary-empty">No blueprint summary provided yet.</p>`}
        </div>
        <div class="actions">
          ${lifecycleButtons}
          ${blueprint.status !== 'ARCHIVED' ? `<button type="button" class="action-btn primary" id="add-task-btn">+ Add task</button>` : ''}
          ${BRIEF_HARNESSES.map((harness) => `<button type="button" class="action-btn" data-brief-harness="${harness}">Copy ${harness} brief</button>`).join('')}
          <button type="button" class="action-btn" id="edit-blueprint-btn">Settings (${blueprint.priorityLevels} tiers)</button>
          ${!blueprint.defaultBlueprint && blueprint.status !== 'ARCHIVED' ? `<button type="button" class="action-btn" id="set-default-blueprint-btn">Set as default</button>` : ''}
          ${blueprint.status !== 'ARCHIVED' ? `<button type="button" class="action-btn" id="archive-blueprint-btn">Archive</button>` : ''}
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
    this.shadowRoot.getElementById('complete-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('complete-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('archive-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('archive-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('unarchive-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('unarchive-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('set-default-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('set-default-blueprint', { detail: { blueprintId: blueprint.id }, bubbles: true, composed: true }));
    });
    for (const button of this.shadowRoot.querySelectorAll('[data-brief-harness]')) {
      button.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('copy-orchestrator-brief', {
          detail: { blueprintId: blueprint.id, harness: button.dataset.briefHarness },
          bubbles: true,
          composed: true
        }));
      });
    }
    this.shadowRoot.getElementById('add-blueprint-tab')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-blueprint', { bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('toggle-archived')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('toggle-show-archived', { bubbles: true, composed: true }));
    });
    this.shadowRoot.getElementById('edit-blueprint-btn')?.addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-edit-blueprint', { detail: { blueprint }, bubbles: true, composed: true }));
    });
    const tabs = [...this.shadowRoot.querySelectorAll('.tab[data-blueprint-id]')];
    tabs.forEach((tab, idx) => {
      tab.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('select-blueprint', {
          detail: { blueprintId: tab.dataset.blueprintId },
          bubbles: true,
          composed: true
        }));
      });
      tab.addEventListener('keydown', (e) => {
        if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') {
          return;
        }
        e.preventDefault();
        const nextIdx = e.key === 'ArrowRight'
          ? (idx + 1) % tabs.length
          : (idx - 1 + tabs.length) % tabs.length;
        const nextTab = tabs[nextIdx];
        if (nextTab) {
          nextTab.focus();
          this.dispatchEvent(new CustomEvent('select-blueprint', {
            detail: { blueprintId: nextTab.dataset.blueprintId },
            bubbles: true,
            composed: true
          }));
        }
      });
    });
  }
}

customElements.define('blueprint-header', BlueprintHeader);
