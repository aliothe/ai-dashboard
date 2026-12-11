import { escapeHtml, formatTime, statusLabel } from '../utils.js';

/**
 * Slide-over detail drawer displaying task description, agent audit trail, and manual human overrides.
 */
class TaskDetailDrawer extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._task = null;
    this._events = [];
  }

  set data({ task, events }) {
    this._task = task;
    this._events = events || [];
    this.render();
  }

  render() {
    const t = this._task;
    if (!t) {
      this.shadowRoot.innerHTML = '';
      return;
    }

    const canBlock = t.status === 'TODO' || t.status === 'IN_PROGRESS';
    const canUnblock = t.status === 'BLOCKED' && t.blockedReason === 'MANUAL';
    const canCancel = t.status !== 'DONE' && t.status !== 'CANCELLED';
    const canReopen = t.status === 'DONE' || t.status === 'CANCELLED';

    const eventsHtml = this._events.length === 0
      ? `<div class="empty">No events recorded yet.</div>`
      : this._events.map((ev) => `
          <div class="event">
            <div class="event-head">
              <span class="ev-type">${escapeHtml(ev.eventType)}</span>
              <span class="ev-meta">${escapeHtml(ev.agentRole)}${ev.modelId ? ` &middot; ${escapeHtml(ev.modelId)}` : ''} &middot; ${escapeHtml(ev.agentId)}</span>
              <span class="ev-time">${escapeHtml(formatTime(ev.createdAt))}</span>
            </div>
            <div class="ev-msg">${escapeHtml(ev.message)}</div>
          </div>
        `).join('');

    this.shadowRoot.innerHTML = `
      <style>
        .backdrop {
          position: fixed;
          inset: 0;
          background: rgba(0, 0, 0, 0.55);
          display: flex;
          justify-content: flex-end;
          z-index: 40;
        }
        .drawer {
          width: min(520px, 95vw);
          height: 100%;
          background: var(--bg-surface);
          border-left: 1px solid var(--border-strong);
          display: flex;
          flex-direction: column;
          box-shadow: var(--shadow-md);
        }
        .head {
          padding: 16px 20px;
          border-bottom: 1px solid var(--border-subtle);
          display: flex;
          justify-content: space-between;
          align-items: flex-start;
          gap: 12px;
        }
        h3 { margin: 0 0 6px 0; font-size: 17px; }
        .sub {
          font-family: var(--font-mono);
          font-size: 11px;
          color: var(--text-muted);
        }
        .close {
          background: transparent;
          border: 1px solid var(--border-strong);
          color: var(--text-primary);
          border-radius: var(--radius-sm);
          padding: 5px 10px;
          cursor: pointer;
        }
        .body {
          flex: 1;
          overflow-y: auto;
          padding: 18px 20px;
          display: flex;
          flex-direction: column;
          gap: 16px;
        }
        .meta-grid {
          display: grid;
          grid-template-columns: repeat(2, 1fr);
          gap: 10px;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 12px;
          font-size: 12px;
        }
        .meta-label {
          color: var(--text-muted);
          font-size: 11px;
          text-transform: uppercase;
        }
        .meta-val {
          font-weight: 600;
          margin-top: 2px;
          font-family: var(--font-mono);
          word-break: break-word;
        }
        .section-title {
          font-size: 12px;
          text-transform: uppercase;
          letter-spacing: 0.05em;
          color: var(--text-muted);
          margin: 0 0 6px 0;
        }
        .desc {
          margin: 0;
          color: var(--text-secondary);
          white-space: pre-wrap;
        }
        .actions {
          display: flex;
          flex-wrap: wrap;
          gap: 8px;
        }
        .actions button {
          border-radius: var(--radius-sm);
          padding: 7px 11px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
        }
        .actions button.danger {
          border-color: var(--accent-danger);
          color: var(--accent-danger);
          background: var(--accent-danger-bg);
        }
        .actions button.success {
          border-color: var(--accent-success);
          color: var(--accent-success);
          background: var(--accent-success-bg);
        }
        .timeline {
          display: flex;
          flex-direction: column;
          gap: 8px;
        }
        .event {
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-sm);
          padding: 9px 11px;
        }
        .event-head {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
          align-items: center;
          font-size: 11px;
          margin-bottom: 4px;
        }
        .ev-type {
          font-family: var(--font-mono);
          font-weight: 700;
          color: var(--accent-primary);
        }
        .ev-meta { color: var(--text-secondary); }
        .ev-time { margin-left: auto; color: var(--text-muted); font-family: var(--font-mono); }
        .ev-msg { font-size: 12px; color: var(--text-primary); }
        .empty { font-size: 12px; color: var(--text-muted); }
      </style>
      <div class="backdrop" id="backdrop">
        <aside class="drawer" aria-label="Task details">
          <div class="head">
            <div>
              <h3>${escapeHtml(t.title)}</h3>
              <div class="sub">${escapeHtml(t.priority.label || `P${t.priority.rank}`)} &middot; ${escapeHtml(statusLabel(t.status))} &middot; ID ${escapeHtml(t.id)}</div>
            </div>
            <button class="close" id="close-btn">Close</button>
          </div>
          <div class="body">
            <div class="meta-grid">
              <div><div class="meta-label">Status</div><div class="meta-val">${escapeHtml(t.status)}</div></div>
              <div><div class="meta-label">Progress</div><div class="meta-val">${t.progressPercent}%</div></div>
              <div><div class="meta-label">Coder</div><div class="meta-val">${escapeHtml(t.coderModelId || 'Unassigned')}${t.coderAgent ? ` (${escapeHtml(t.coderAgent)})` : ''}</div></div>
              <div><div class="meta-label">Reviewer</div><div class="meta-val">${escapeHtml(t.reviewerModelId || 'Unassigned')}${t.reviewerAgent ? ` (${escapeHtml(t.reviewerAgent)})` : ''}</div></div>
              <div><div class="meta-label">Blocked reason</div><div class="meta-val">${escapeHtml(t.blockedReason)}</div></div>
              <div><div class="meta-label">Version</div><div class="meta-val">v${t.version}</div></div>
            </div>
            <div>
              <h4 class="section-title">Description</h4>
              <p class="desc">${escapeHtml(t.description || 'No description provided.')}</p>
            </div>
            <div>
              <h4 class="section-title">Manual controls</h4>
              <div class="actions">
                ${canBlock ? `<button data-action="BLOCK_MANUAL">Block manually</button>` : ''}
                ${canUnblock ? `<button class="success" data-action="UNBLOCK_MANUAL">Unblock to TODO</button>` : ''}
                ${canReopen ? `<button data-action="REOPEN">Reopen to TODO</button>` : ''}
                ${canCancel ? `<button class="danger" data-action="CANCEL">Cancel task</button>` : ''}
              </div>
            </div>
            <div>
              <h4 class="section-title">Chronological audit trail (${this._events.length})</h4>
              <div class="timeline">${eventsHtml}</div>
            </div>
          </div>
        </aside>
      </div>
    `;

    const close = () => this.dispatchEvent(new CustomEvent('close-drawer', { bubbles: true, composed: true }));
    this.shadowRoot.getElementById('close-btn').addEventListener('click', close);
    this.shadowRoot.getElementById('backdrop').addEventListener('click', (e) => {
      if (e.target.id === 'backdrop') {
        close();
      }
    });
    this.shadowRoot.querySelectorAll('button[data-action]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const action = btn.dataset.action;
        const note = window.prompt(`Optional note for ${action}:`, '') ?? '';
        this.dispatchEvent(new CustomEvent('task-action', {
          detail: { taskId: t.id, action, note },
          bubbles: true,
          composed: true
        }));
      });
    });
  }
}

customElements.define('task-detail-drawer', TaskDetailDrawer);
