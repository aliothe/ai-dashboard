import { escapeHtml, formatDuration, statusLabel } from '../utils.js';

/**
 * Displays a single prioritized task card with status, coder/reviewer model badges, preemption state, and progress.
 */
class TaskCard extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._task = null;
    this._locked = false;
    this._health = null;
  }

  set data({ task, locked, health }) {
    this._task = task;
    this._locked = Boolean(locked);
    this._health = health || null;
    this.render();
  }

  render() {
    const t = this._task;
    if (!t) {
      this.shadowRoot.innerHTML = '';
      return;
    }

    const statusClass = t.status.toLowerCase();
    const lockedBadge = this._locked
      ? `<span class="badge locked-tier">Tier locked</span>`
      : '';
    const isAwaitingUserInput = t.status === 'BLOCKED' && t.blockedReason === 'AWAITING_USER_INPUT';
    const awaitingInputBadge = isAwaitingUserInput
      ? `<span class="badge awaiting-input"><span class="pulse-dot"></span>Waiting on you</span>`
      : '';
    const preemptedBadge = (t.status === 'BLOCKED' && t.blockedReason === 'PREEMPTED_BY_HIGHER_PRIORITY')
      ? `<span class="badge preempted">Preempted by higher tier</span>`
      : '';
    const manualBlockBadge = (t.status === 'BLOCKED' && t.blockedReason === 'MANUAL')
      ? `<span class="badge manual">Manual blocker</span>`
      : '';
    const staleBadge = this._health?.stale
      ? `<span class="badge stale">Stale (${escapeHtml(formatDuration(this._health.idleSeconds))})</span>`
      : '';
    const loopBadge = this._health?.reviewLoop
      ? `<span class="badge loop">Review loop (${this._health.reviewCycles}x)</span>`
      : '';
    const durationBadge = (this._health && this._health.totalWorkSeconds > 0)
      ? `<span class="badge duration" title="Coding: ${escapeHtml(formatDuration(this._health.codingSeconds))} · Review: ${escapeHtml(formatDuration(this._health.reviewSeconds))} · Total active: ${escapeHtml(formatDuration(this._health.totalWorkSeconds))}">${escapeHtml(formatDuration(this._health.totalWorkSeconds))}</span>`
      : '';

    const hasEvidence = t.evidence && (t.evidence.branchOrCommit || t.evidence.testSummary || (t.evidence.changedFiles && t.evidence.changedFiles.length > 0));
    const evidenceStrip = hasEvidence
      ? `<div class="evidence-strip">
           ${t.evidence.branchOrCommit ? `<span class="ev-chip">${escapeHtml(t.evidence.branchOrCommit)}</span>` : ''}
           ${t.evidence.testSummary ? `<span class="ev-chip ok">${escapeHtml(t.evidence.testSummary)}</span>` : ''}
           ${t.evidence.changedFiles?.length ? `<span class="ev-chip">${t.evidence.changedFiles.length} files</span>` : ''}
         </div>`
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
          background: ${this._locked ? 'var(--bg-locked)' : 'var(--bg-surface-elevated)'};
          border: 1px ${this._locked ? 'dashed' : 'solid'} ${this._locked ? 'var(--border-strong)' : 'var(--border-subtle)'};
          border-radius: var(--radius-md);
          padding: 12px 14px;
          color: var(--text-primary);
          cursor: pointer;
          transition: border-color 0.15s ease, transform 0.12s ease;
        }
        .card.awaiting-input {
          border-style: solid;
          border-color: var(--accent-warning-border);
          box-shadow: 0 0 0 1px var(--accent-warning-bg);
        }
        .card:hover {
          border-color: var(--accent-primary);
          transform: translateY(-1px);
        }
        .card:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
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
        .badge.todo { background: var(--bg-pill-neutral); color: var(--text-secondary); }
        .badge.in_progress { background: var(--accent-primary-bg); color: var(--accent-primary); }
        .badge.in_review { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .badge.blocked { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .badge.done { background: var(--accent-success-bg); color: var(--accent-success); }
        .badge.cancelled { background: var(--bg-pill-neutral); color: var(--text-secondary); text-decoration: line-through; }
        .badge.locked-tier { background: var(--bg-pill-neutral); color: var(--text-secondary); border: 1px dashed var(--border-strong); }
        .badge.preempted { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .badge.manual { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .badge.awaiting-input {
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning);
          display: inline-flex;
          align-items: center;
          gap: 5px;
        }
        .pulse-dot {
          width: 6px;
          height: 6px;
          border-radius: 50%;
          background: currentColor;
          animation: pulse 1.5s infinite;
        }
        @keyframes pulse {
          0%, 100% { opacity: 1; transform: scale(1); }
          50% { opacity: 0.4; transform: scale(0.8); }
        }
        .user-prompt-callout {
          background: var(--accent-warning-bg);
          border-left: 3px solid var(--accent-warning);
          border-radius: var(--radius-sm);
          padding: 7px 9px;
          margin: 0 0 10px 0;
          font-size: 12px;
          color: var(--text-primary);
        }
        .user-prompt-callout strong {
          color: var(--accent-warning);
          display: block;
          font-size: 10px;
          text-transform: uppercase;
          letter-spacing: 0.05em;
          margin-bottom: 2px;
        }
        .badge.stale { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .badge.loop { background: var(--accent-warning-bg); color: var(--accent-warning); }
        .badge.duration {
          font-family: var(--font-mono);
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          color: var(--text-secondary);
        }
        .evidence-strip { display: flex; flex-wrap: wrap; gap: 5px; margin-bottom: 9px; }
        .ev-chip {
          font-family: var(--font-mono);
          font-size: 10px;
          padding: 2px 6px;
          border-radius: 4px;
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          color: var(--text-secondary);
        }
        .ev-chip.ok { color: var(--accent-success); border-color: var(--accent-success); }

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
      <button class="card ${isAwaitingUserInput ? 'awaiting-input' : ''}" id="open-task">
        <div class="top">
          <span class="title">${escapeHtml(t.title)}</span>
          <div class="badges">
            ${awaitingInputBadge}
            ${lockedBadge}
            <span class="badge ${statusClass}">${escapeHtml(statusLabel(t.status))}</span>
            ${durationBadge}
            ${preemptedBadge}
            ${manualBlockBadge}
            ${staleBadge}
            ${loopBadge}
          </div>
        </div>
        ${isAwaitingUserInput && t.latestNote
          ? `<div class="user-prompt-callout"><strong>Needs your input</strong>${escapeHtml(t.latestNote)}</div>`
          : (t.latestNote ? `<p class="note">${escapeHtml(t.latestNote)}</p>` : '')}
        ${evidenceStrip}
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
