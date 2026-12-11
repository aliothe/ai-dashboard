import { escapeHtml, statusLabel } from '../utils.js';

/**
 * Displays a single prioritized task card with status, coder/reviewer model badges, preemption state, and progress.
 */
class TaskCard extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._task = null;
    this._locked = false;
  }

  set data({ task, locked }) {
    this._task = task;
    this._locked = Boolean(locked);
    this.render();
  }

  render() {
    const t = this._task;
    if (!t) {
      this.shadowRoot.innerHTML = '';
      return;
    }

    const statusClass = t.status.toLowerCase();
    const preemptedBadge = (t.status === 'BLOCKED' && t.blockedReason === 'PREEMPTED_BY_HIGHER_PRIORITY')
      ? `<span class="badge preempted">Preempted by higher tier</span>`
      : '';
    const manualBlockBadge = (t.status === 'BLOCKED' && t.blockedReason === 'MANUAL')
      ? `<span class="badge manual">Manual blocker</span>`
      : '';

    const coderChip = t.coderModelId
      ? `<span class="agent-chip coder">Coder: ${escapeHtml(t.coderModelId)}${t.coderAgent ? ` (${escapeHtml(t.coderAgent)})` : ''}</span>`
      : '';
    const reviewerChip = t.reviewerModelId
      ? `<span class="agent-chip reviewer">Reviewer: ${escapeHtml(t.reviewerModelId)}${t.reviewerAgent ? ` (${escapeHtml(t.reviewerAgent)})` : ''}</span>`
      : '';

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: block;
        }
        .card {
          width: 100%;
          text-align: left;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 12px 14px;
          color: var(--text-primary);
          cursor: pointer;
          transition: border-color 0.15s ease, transform 0.12s ease;
          opacity: ${this._locked ? '0.68' : '1'};
        }
        .card:hover {
          border-color: var(--accent-primary);
          transform: translateY(-1px);
        }
        .top {
          display: flex;
          align-items: flex-start;
          justify-content: space-between;
          gap: 10px;
          margin-bottom: 8px;
        }
        .title {
          font-weight: 600;
          font-size: 14px;
          line-height: 1.35;
        }
        .badges {
          display: flex;
          flex-wrap: wrap;
          gap: 5px;
          justify-content: flex-end;
          flex-shrink: 0;
        }
        .badge {
          font-size: 11px;
          font-weight: 600;
          padding: 2px 8px;
          border-radius: 999px;
          white-space: nowrap;
        }
        .badge.todo { background: var(--border-subtle); color: var(--text-secondary); }
        .badge.in_progress { background: var(--accent-primary-bg); color: var(--accent-primary); }
        .badge.in_review { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .badge.blocked { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .badge.done { background: var(--accent-success-bg); color: var(--accent-success); }
        .badge.cancelled { background: var(--border-subtle); color: var(--text-muted); text-decoration: line-through; }
        .badge.preempted { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .badge.manual { background: var(--accent-danger-bg); color: var(--accent-danger); }

        .note {
          font-size: 12px;
          color: var(--text-secondary);
          margin: 0 0 10px 0;
          overflow: hidden;
          display: -webkit-box;
          -webkit-line-clamp: 2;
          -webkit-box-orient: vertical;
        }
        .agents {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
          margin-bottom: 10px;
        }
        .agent-chip {
          font-family: var(--font-mono);
          font-size: 11px;
          padding: 2px 7px;
          border-radius: var(--radius-sm);
        }
        .agent-chip.coder { background: var(--accent-purple-bg); color: var(--accent-purple); }
        .agent-chip.reviewer { background: var(--accent-success-bg); color: var(--accent-success); }

        .progress-wrap {
          display: flex;
          align-items: center;
          gap: 8px;
        }
        .track {
          flex: 1;
          height: 6px;
          border-radius: 999px;
          background: var(--border-subtle);
          overflow: hidden;
        }
        .fill {
          height: 100%;
          border-radius: 999px;
          background: ${t.status === 'DONE' ? 'var(--accent-success)' : t.status === 'IN_REVIEW' ? 'var(--accent-warning)' : 'var(--accent-primary)'};
          transition: width 0.25s ease;
        }
        .pct {
          font-family: var(--font-mono);
          font-size: 11px;
          color: var(--text-muted);
          min-width: 34px;
          text-align: right;
        }
      </style>
      <button class="card" id="open-task">
        <div class="top">
          <span class="title">${escapeHtml(t.title)}</span>
          <div class="badges">
            <span class="badge ${statusClass}">${escapeHtml(statusLabel(t.status))}</span>
            ${preemptedBadge}
            ${manualBlockBadge}
          </div>
        </div>
        ${t.latestNote ? `<p class="note">${escapeHtml(t.latestNote)}</p>` : ''}
        ${(coderChip || reviewerChip) ? `<div class="agents">${coderChip}${reviewerChip}</div>` : ''}
        <div class="progress-wrap">
          <div class="track"><div class="fill" style="width:${t.progressPercent}%"></div></div>
          <span class="pct">${t.progressPercent}%</span>
        </div>
      </button>
    `;

    this.shadowRoot.getElementById('open-task').addEventListener('click', () => {
      this.dispatchEvent(new CustomEvent('select-task', {
        detail: { task: t },
        bubbles: true,
        composed: true
      }));
    });
  }
}

customElements.define('task-card', TaskCard);
