import { escapeHtml } from '../utils.js';

/**
 * Renders a single priority tier lane (P0..P(N-1)) with lock/unlock badges and task cards.
 */
class PriorityLane extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._tier = null;
    this._taskHealth = {};
  }

  set data(payload) {
    if (payload && payload.tier) {
      this._tier = payload.tier;
      this._taskHealth = payload.taskHealth || {};
    } else {
      this._tier = payload;
      this._taskHealth = {};
    }
    this.render();
  }

  render() {
    const tier = this._tier;
    if (!tier) {
      this.shadowRoot.innerHTML = '';
      return;
    }

    const lockPill = tier.locked
      ? `<span class="pill locked" title="${escapeHtml(tier.blockingTasks.map((b) => `${b.priority} ${b.status}: ${b.title}`).join('; '))}">Locked by ${escapeHtml(tier.lockedByPriority)} (${tier.blockingTasks.length} blocking)</span>`
      : tier.active
        ? `<span class="pill active">Unlocked &middot; Active tier</span>`
        : `<span class="pill clear">Unlocked</span>`;

    const blockerNotice = tier.locked
      ? `<div class="lock-banner">
           Waiting on higher-priority tasks:
           ${tier.blockingTasks.slice(0, 4).map((b) => `<span class="blocker-chip">${escapeHtml(b.priority)} &middot; ${escapeHtml(b.title)} (${escapeHtml(b.status)})</span>`).join('')}
           ${tier.blockingTasks.length > 4 ? `<span class="blocker-chip">+${tier.blockingTasks.length - 4} more</span>` : ''}
         </div>`
      : '';

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: block;
          background: ${tier.locked ? 'var(--bg-locked)' : 'var(--bg-surface)'};
          border: 1px solid ${tier.active ? 'var(--accent-primary)' : 'var(--border-subtle)'};
          border-radius: var(--radius-lg);
          padding: 14px 16px;
        }
        .lane-header {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          justify-content: space-between;
          gap: 10px;
          margin-bottom: 12px;
        }
        .left {
          display: flex;
          align-items: center;
          gap: 10px;
          flex-wrap: wrap;
        }
        .tier-code {
          font-family: var(--font-mono);
          font-weight: 700;
          font-size: 14px;
          padding: 4px 9px;
          border-radius: var(--radius-sm);
          background: ${tier.rank === 0 ? 'var(--accent-danger-bg)' : tier.rank === 1 ? 'var(--accent-warning-bg)' : 'var(--accent-primary-bg)'};
          color: ${tier.rank === 0 ? 'var(--accent-danger)' : tier.rank === 1 ? 'var(--accent-warning)' : 'var(--accent-primary)'};
        }
        .count {
          font-size: 12px;
          color: var(--text-muted);
        }
        .pill {
          font-size: 11px;
          font-weight: 600;
          padding: 3px 9px;
          border-radius: 999px;
        }
        .pill.active {
          background: var(--accent-success-bg);
          color: var(--accent-success);
          border: 1px solid var(--accent-success-border);
        }
        .pill.locked {
          background: var(--accent-danger-bg);
          color: var(--accent-danger);
          border: 1px solid var(--accent-danger-border);
        }
        .pill.clear {
          background: var(--bg-pill-neutral);
          color: var(--text-secondary);
          border: 1px solid var(--border-subtle);
        }
        .btn-add {
          background: transparent;
          color: var(--text-secondary);
          border: 1px dashed var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 5px 9px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        .btn-add:hover {
          color: var(--text-primary);
          border-color: var(--accent-primary);
        }
        .btn-add:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .lock-banner {
          margin-bottom: 12px;
          padding: 8px 10px;
          border-radius: var(--radius-sm);
          background: var(--bg-surface-elevated);
          border: 1px dashed var(--border-strong);
          font-size: 12px;
          color: var(--text-secondary);
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 6px;
        }
        .blocker-chip {
          font-family: var(--font-mono);
          font-size: 11px;
          background: var(--accent-danger-bg);
          color: var(--accent-danger);
          padding: 2px 6px;
          border-radius: 4px;
        }
        .cards {
          display: grid;
          grid-template-columns: repeat(auto-fill, minmax(290px, 1fr));
          gap: 10px;
        }
        .empty {
          font-size: 12px;
          color: var(--text-muted);
          padding: 10px 4px;
        }
      </style>
      <div class="lane-header">
        <div class="left">
          <span class="tier-code">${escapeHtml(tier.label)}</span>
          ${lockPill}
          <span class="count">${tier.tasks.length} ${tier.tasks.length === 1 ? 'task' : 'tasks'}</span>
        </div>
        <button class="btn-add" id="add-tier-task">+ Add ${escapeHtml(tier.label)} task</button>
      </div>
      ${blockerNotice}
      <div class="cards" id="cards"></div>
      ${tier.tasks.length === 0 ? `<div class="empty">No tasks in ${escapeHtml(tier.label)}.</div>` : ''}
    `;

    const cardsContainer = this.shadowRoot.getElementById('cards');
    for (const task of tier.tasks) {
      const card = document.createElement('task-card');
      card.data = { task, locked: tier.locked, health: this._taskHealth[task.id] || null };
      cardsContainer.appendChild(card);
    }

    this.shadowRoot.getElementById('add-tier-task').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('open-new-task', {
        detail: { priority: tier.label },
        bubbles: true,
        composed: true
      }));
    });
  }
}

customElements.define('priority-lane', PriorityLane);
