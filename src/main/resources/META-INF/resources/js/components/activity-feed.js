import { escapeHtml, formatTime } from '../utils.js';

/**
 * Live activity sidebar showing real-time MCP agent check-ins, review verdicts, preemptions,
 * and tier unlocks with a compact "This blueprint" / "This project" / "All" scope filter.
 */
class ActivityFeed extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._items = [];
    this._scope = 'ALL';
    this._hasBlueprint = false;
    this._hasProject = false;
  }

  set items(list) {
    this._items = list || [];
    this.render();
  }

  set data({ items, scope, hasBlueprint, hasProject }) {
    this._items = items || [];
    if (scope) {
      this._scope = scope;
    }
    this._hasBlueprint = Boolean(hasBlueprint);
    this._hasProject = Boolean(hasProject);
    this.render();
  }

  render() {
    const emptyMsg = this._scope === 'BLUEPRINT'
      ? 'No activity for this blueprint yet.'
      : this._scope === 'PROJECT'
        ? 'No activity for this project yet.'
        : 'Waiting for agent activity over MCP&hellip;';

    const listHtml = this._items.length === 0
      ? `<div class="empty">${emptyMsg}</div>`
      : this._items.map((item) => `
          <div class="entry ${escapeHtml(item.kind || '')}">
            <div class="top">
              <span class="type">${escapeHtml(item.type)}</span>
              <span class="time">${escapeHtml(formatTime(item.timestamp))}</span>
            </div>
            <div class="summary">${escapeHtml(item.summary)}</div>
          </div>
        `).join('');

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: flex;
          flex-direction: column;
          height: 100%;
          background: var(--bg-surface);
          border-left: 1px solid var(--border-subtle);
        }
        .header {
          padding: 14px 14px 12px 14px;
          border-bottom: 1px solid var(--border-subtle);
          display: flex;
          flex-direction: column;
          gap: 8px;
        }
        h2 {
          margin: 0;
          font-size: 13px;
          text-transform: uppercase;
          letter-spacing: 0.06em;
          color: var(--text-secondary);
        }
        .scope-bar {
          display: grid;
          grid-template-columns: repeat(3, 1fr);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          overflow: hidden;
        }
        .scope-btn {
          background: var(--bg-surface-elevated);
          color: var(--text-secondary);
          border: none;
          padding: 4px 6px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
          white-space: nowrap;
        }
        .scope-btn + .scope-btn {
          border-left: 1px solid var(--border-strong);
        }
        .scope-btn.active {
          background: var(--accent-primary-bg);
          color: var(--accent-primary);
        }
        .scope-btn:disabled {
          opacity: 0.45;
          cursor: not-allowed;
        }
        .scope-btn:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: -2px;
        }
        .feed {
          flex: 1;
          overflow-y: auto;
          padding: 12px;
          display: flex;
          flex-direction: column;
          gap: 8px;
        }
        .entry {
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-left: 3px solid var(--accent-primary);
          border-radius: var(--radius-sm);
          padding: 9px 10px;
          font-size: 12px;
        }
        .entry.unlock { border-left-color: var(--accent-success); }
        .entry.preempt { border-left-color: var(--accent-danger); }
        .entry.review { border-left-color: var(--accent-warning); }
        .top {
          display: flex;
          justify-content: space-between;
          gap: 6px;
          margin-bottom: 4px;
        }
        .type {
          font-family: var(--font-mono);
          font-size: 10px;
          font-weight: 700;
          color: var(--text-secondary);
        }
        .time {
          font-family: var(--font-mono);
          font-size: 10px;
          color: var(--text-muted);
        }
        .summary {
          color: var(--text-primary);
          line-height: 1.4;
        }
        .empty {
          color: var(--text-muted);
          font-size: 12px;
          text-align: center;
          padding: 16px;
        }
      </style>
      <div class="header">
        <h2>Live activity</h2>
        <div class="scope-bar" role="group" aria-label="Activity filter">
          <button type="button" class="scope-btn ${this._scope === 'BLUEPRINT' ? 'active' : ''}" data-scope="BLUEPRINT" aria-pressed="${this._scope === 'BLUEPRINT' ? 'true' : 'false'}" ${!this._hasBlueprint ? 'disabled' : ''}>Blueprint</button>
          <button type="button" class="scope-btn ${this._scope === 'PROJECT' ? 'active' : ''}" data-scope="PROJECT" aria-pressed="${this._scope === 'PROJECT' ? 'true' : 'false'}" ${!this._hasProject ? 'disabled' : ''}>Project</button>
          <button type="button" class="scope-btn ${this._scope === 'ALL' ? 'active' : ''}" data-scope="ALL" aria-pressed="${this._scope === 'ALL' ? 'true' : 'false'}">All</button>
        </div>
      </div>
      <div class="feed">${listHtml}</div>
    `;

    this.shadowRoot.querySelectorAll('.scope-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        const scope = btn.dataset.scope;
        if (scope && scope !== this._scope && !btn.disabled) {
          this._scope = scope;
          this.dispatchEvent(new CustomEvent('activity-scope-change', {
            detail: { scope },
            bubbles: true,
            composed: true
          }));
        }
      });
    });
  }
}

customElements.define('activity-feed', ActivityFeed);
