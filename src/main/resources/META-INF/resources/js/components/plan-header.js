import { escapeHtml } from '../utils.js';

/**
 * Displays the active overview plan metadata, priority gate indicator, priority-level count, and plan switcher tabs.
 */
class PlanHeader extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._snapshot = null;
    this._plans = [];
  }

  set data({ snapshot, plans }) {
    this._snapshot = snapshot;
    this._plans = plans || [];
    this.render();
  }

  render() {
    if (!this._snapshot) {
      this.shadowRoot.innerHTML = '';
      return;
    }
    const { plan, activePriorityTier, totalTasks, completedTasks, completionPercent } = this._snapshot;

    const planTabs = this._plans.length > 1
      ? `<div class="plan-tabs">
          ${this._plans.map((p) => `
            <button class="tab ${p.id === plan.id ? 'active' : ''}" data-plan-id="${escapeHtml(p.id)}">
              ${escapeHtml(p.title)}
              <span class="tab-badge">${p.priorityLevels} tiers</span>
            </button>
          `).join('')}
          <button class="tab add-tab" id="add-plan-tab">+ Add plan</button>
        </div>`
      : '';

    const gateBanner = activePriorityTier
      ? `<div class="gate active">
           <span class="dot"></span>
           <span>Active priority gate: <strong>${escapeHtml(activePriorityTier)}</strong> &mdash; lower tiers stay locked until all ${escapeHtml(activePriorityTier)} tasks are coded and approved</span>
         </div>`
      : `<div class="gate complete">
           <span class="dot"></span>
           <span>All tasks in this plan are complete</span>
         </div>`;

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
        .plan-tabs {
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
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-sm);
          padding: 6px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
          display: inline-flex;
          align-items: center;
          gap: 6px;
        }
        .tab.active {
          background: var(--accent-primary-bg);
          color: var(--accent-primary);
          border-color: var(--accent-primary);
        }
        .tab.add-tab {
          background: transparent;
          border-style: dashed;
        }
        .tab-badge {
          font-size: 10px;
          font-family: var(--font-mono);
          opacity: 0.8;
        }
        .top {
          display: flex;
          flex-wrap: wrap;
          align-items: flex-start;
          justify-content: space-between;
          gap: 12px;
        }
        h1 {
          margin: 0 0 4px 0;
          font-size: 20px;
          font-weight: 700;
        }
        .summary {
          margin: 0;
          color: var(--text-secondary);
          font-size: 13px;
          max-width: 78ch;
          white-space: pre-wrap;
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
          padding: 7px 11px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        button.action-btn.primary {
          background: var(--accent-primary);
          border-color: var(--accent-primary);
          color: #ffffff;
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
          background: var(--border-subtle);
          border-radius: 999px;
          overflow: hidden;
        }
        .fill {
          height: 100%;
          background: linear-gradient(90deg, var(--accent-primary), var(--accent-success));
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
          padding: 9px 12px;
          border-radius: var(--radius-sm);
          display: flex;
          align-items: center;
          gap: 9px;
          font-size: 12px;
        }
        .gate.active {
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
        }
        .gate.complete {
          background: var(--accent-success-bg);
          color: var(--accent-success);
        }
        .dot {
          width: 8px;
          height: 8px;
          border-radius: 50%;
          background: currentColor;
          flex-shrink: 0;
        }
      </style>
      ${planTabs}
      <div class="top">
        <div>
          <h1>${escapeHtml(plan.title)}</h1>
          <p class="summary">${escapeHtml(plan.summaryMarkdown || 'No overview plan summary provided yet.')}</p>
        </div>
        <div class="actions">
          <button class="action-btn primary" id="add-task-btn">+ Add task</button>
          ${this._plans.length <= 1 ? `<button class="action-btn" id="add-plan-btn">+ Add plan</button>` : ''}
          <button class="action-btn" id="edit-plan-btn">Plan settings (${plan.priorityLevels} priorities)</button>
        </div>
      </div>
      <div class="progress-row">
        <div class="track"><div class="fill" style="width:${completionPercent}%"></div></div>
        <div class="stats">${completedTasks}/${totalTasks} done (${completionPercent}%)</div>
      </div>
      ${gateBanner}
    `;

    this.shadowRoot.getElementById('add-task-btn').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-task', { detail: { priority: activePriorityTier || 'P0' }, bubbles: true, composed: true }));
    });
    const addPlanBtn = this.shadowRoot.getElementById('add-plan-btn') || this.shadowRoot.getElementById('add-plan-tab');
    if (addPlanBtn) {
      addPlanBtn.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('open-new-plan', { bubbles: true, composed: true }));
      });
    }
    this.shadowRoot.getElementById('edit-plan-btn').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-edit-plan', { detail: { plan }, bubbles: true, composed: true }));
    });
    this.shadowRoot.querySelectorAll('.tab[data-plan-id]').forEach((tab) => {
      tab.addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('select-plan', {
          detail: { planId: tab.dataset.planId },
          bubbles: true,
          composed: true
        }));
      });
    });
  }
}

customElements.define('plan-header', PlanHeader);
