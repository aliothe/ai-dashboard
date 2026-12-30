import { escapeHtml, formatDuration } from '../utils.js';

/**
 * Collapsible panel showing per-model Coder and Reviewer performance metrics with a
 * "This blueprint" vs "Whole project" scope toggle.
 */
class ModelTelemetryPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._rows = [];
    this._scope = 'BLUEPRINT';
    this._blueprintTitle = '';
    this._projectName = '';
    this._expanded = false;
  }

  set data(payload) {
    if (Array.isArray(payload)) {
      this._rows = payload;
    } else if (payload && typeof payload === 'object') {
      this._rows = payload.rows || [];
      if (payload.scope) {
        this._scope = payload.scope;
      }
      this._blueprintTitle = payload.blueprintTitle || '';
      this._projectName = payload.projectName || '';
    } else {
      this._rows = [];
    }
    this.render();
  }

  render() {
    const count = this._rows.length;
    const scopeLabel = this._scope === 'BLUEPRINT'
      ? (this._blueprintTitle ? `Blueprint: ${this._blueprintTitle}` : 'This blueprint')
      : (this._projectName ? `Project: ${this._projectName}` : 'Whole project');
    const emptyTarget = this._scope === 'BLUEPRINT' ? 'this blueprint' : 'this project';

    const tableHtml = this._expanded
      ? (count === 0
          ? `<div class="empty">No model activity recorded on ${escapeHtml(emptyTarget)} yet.</div>`
          : `<div class="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>Model</th>
                    <th>Coded</th>
                    <th>Approved</th>
                    <th>First-pass %</th>
                    <th>Avg coding</th>
                    <th>Rejects recv</th>
                    <th>Reviewed</th>
                    <th>Approvals</th>
                    <th>Rejects sent</th>
                    <th>Avg review</th>
                    <th>Blocks</th>
                  </tr>
                </thead>
                <tbody>
                  ${this._rows.map((r) => `
                    <tr>
                      <td class="mono">${escapeHtml(r.modelId)}</td>
                      <td>${r.tasksCoded}</td>
                      <td>${r.tasksApprovedAsCoder}</td>
                      <td class="rate">${r.firstPassApprovalRatePercent === null || r.firstPassApprovalRatePercent === undefined ? '&mdash;' : `${r.firstPassApprovalRatePercent}%`}</td>
                      <td class="dur">${r.avgCodingSeconds === null || r.avgCodingSeconds === undefined ? '&mdash;' : escapeHtml(formatDuration(r.avgCodingSeconds))}</td>
                      <td>${r.changeRequestsReceived}</td>
                      <td>${r.tasksReviewed}</td>
                      <td>${r.approvalsIssued}</td>
                      <td>${r.changeRequestsIssued}</td>
                      <td class="dur">${r.avgReviewSeconds === null || r.avgReviewSeconds === undefined ? '&mdash;' : escapeHtml(formatDuration(r.avgReviewSeconds))}</td>
                      <td>${r.manualBlocks}</td>
                    </tr>
                  `).join('')}
                </tbody>
              </table>
            </div>`)
      : '';

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: block;
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 10px 14px;
        }
        .bar {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          justify-content: space-between;
          gap: 10px;
        }
        .title-group {
          display: flex;
          align-items: center;
          flex-wrap: wrap;
          gap: 8px;
        }
        .title {
          font-size: 12px;
          font-weight: 600;
          color: var(--text-secondary);
        }
        .scope-chip {
          font-size: 11px;
          color: var(--text-muted);
        }
        .controls {
          display: flex;
          align-items: center;
          gap: 8px;
        }
        .scope-group {
          display: inline-flex;
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          overflow: hidden;
        }
        .scope-btn {
          background: var(--bg-surface-elevated);
          color: var(--text-secondary);
          border: none;
          padding: 4px 9px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
        }
        .scope-btn + .scope-btn {
          border-left: 1px solid var(--border-strong);
        }
        .scope-btn.active {
          background: var(--accent-primary-bg);
          color: var(--accent-primary);
        }
        .btn {
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 5px 10px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
        }
        .btn:focus-visible,
        .scope-btn:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .table-wrap {
          margin-top: 12px;
          overflow-x: auto;
        }
        table {
          width: 100%;
          border-collapse: collapse;
          font-size: 12px;
        }
        th, td {
          text-align: left;
          padding: 7px 8px;
          border-bottom: 1px solid var(--border-subtle);
          white-space: nowrap;
        }
        th {
          font-size: 11px;
          color: var(--text-muted);
          font-weight: 600;
        }
        td.mono { font-family: var(--font-mono); color: var(--accent-primary); font-weight: 600; }
        td.rate { font-family: var(--font-mono); color: var(--accent-success); font-weight: 600; }
        td.dur { font-family: var(--font-mono); color: var(--text-secondary); }
        .empty { margin-top: 10px; font-size: 12px; color: var(--text-muted); }
      </style>
      <div class="bar">
        <div class="title-group">
          <span class="title">Model telemetry (${count} active ${count === 1 ? 'model' : 'models'})</span>
          <span class="scope-chip">&middot; ${escapeHtml(scopeLabel)}</span>
        </div>
        <div class="controls">
          <div class="scope-group" role="group" aria-label="Telemetry scope">
            <button type="button" class="scope-btn ${this._scope === 'BLUEPRINT' ? 'active' : ''}" data-scope="BLUEPRINT" aria-pressed="${this._scope === 'BLUEPRINT' ? 'true' : 'false'}">This blueprint</button>
            <button type="button" class="scope-btn ${this._scope === 'PROJECT' ? 'active' : ''}" data-scope="PROJECT" aria-pressed="${this._scope === 'PROJECT' ? 'true' : 'false'}">Whole project</button>
          </div>
          <button type="button" class="btn" id="toggle-btn" aria-expanded="${this._expanded ? 'true' : 'false'}">${this._expanded ? 'Hide telemetry' : 'Show telemetry'}</button>
        </div>
      </div>
      ${tableHtml}
    `;

    this.shadowRoot.getElementById('toggle-btn').addEventListener('click', () => {
      this._expanded = !this._expanded;
      this.render();
    });
    this.shadowRoot.querySelectorAll('.scope-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        const scope = btn.dataset.scope;
        if (scope && scope !== this._scope) {
          this._scope = scope;
          this.dispatchEvent(new CustomEvent('telemetry-scope-change', {
            detail: { scope },
            bubbles: true,
            composed: true
          }));
        }
      });
    });
  }
}

customElements.define('model-telemetry-panel', ModelTelemetryPanel);
