import { escapeHtml, formatTime } from '../utils.js';

/**
 * Live activity sidebar showing real-time MCP agent check-ins, review verdicts, preemptions, and tier unlocks.
 */
class ActivityFeed extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._items = [];
  }

  set items(list) {
    this._items = list || [];
    this.render();
  }

  render() {
    const listHtml = this._items.length === 0
      ? `<div class="empty">Waiting for agent activity over MCP&hellip;</div>`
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
          padding: 16px;
          border-bottom: 1px solid var(--border-subtle);
        }
        h2 {
          margin: 0;
          font-size: 13px;
          text-transform: uppercase;
          letter-spacing: 0.06em;
          color: var(--text-secondary);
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
      <div class="header"><h2>Live activity</h2></div>
      <div class="feed">${listHtml}</div>
    `;
  }
}

customElements.define('activity-feed', ActivityFeed);
