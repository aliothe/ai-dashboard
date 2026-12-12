import { escapeHtml, formatDuration } from '../utils.js';

/**
 * Collapsible panel showing lightweight per-model Coder and Reviewer performance metrics for the active project.
 */
class ModelTelemetryPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._rows = [];
    this._expanded = false;
  }

  set data(rows) {
    this._rows = rows || [];
    this.render();
  }

  render() {
    const count = this._rows.length;
    const tableHtml = this._expanded
      ? (count === 0
          ? `<div class="empty">No model activity recorded on this project yet.</div>`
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
          align-items: center;
          justify-content: space-between;
          gap: 10px;
        }
        .title {
          font-size: 12px;
          font-weight: 600;
          color: var(--text-secondary);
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
        .btn:focus-visible {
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
        <span class="title">Model telemetry (${count} active ${count === 1 ? 'model' : 'models'})</span>
        <button class="btn" id="toggle-btn">${this._expanded ? 'Hide telemetry' : 'Show telemetry'}</button>
      </div>
      ${tableHtml}
    `;

    this.shadowRoot.getElementById('toggle-btn').addEventListener('click', () => {
      this._expanded = !this._expanded;
      this.render();
    });
  }
}

customElements.define('model-telemetry-panel', ModelTelemetryPanel);
