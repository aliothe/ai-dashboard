import { modelLabel } from '../orchestrator-brief.js';
import { escapeHtml } from '../utils.js';

/**
 * Interactive selector for 1 Orchestrator model, 1+ Coder models, and 1+ Reviewer models.
 * Supports both project-level defaults and per-blueprint overrides with clear per-role inheritance badges.
 */
class TeamConfigPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._models = [];
    this._team = null;
    this._teamDetails = null;
    this._blueprintId = null;
    this._blueprintTitle = '';
    this._projectName = '';
    this._expanded = false;
    this._lastSignature = '';
  }

  set data({ models, team, teamDetails, blueprintId, blueprintTitle, projectName, expanded }) {
    const nextTeam = teamDetails?.effectiveTeam || team || null;
    const assignedIds = nextTeam ? [
      nextTeam.orchestratorModelId, ...nextTeam.coderModelIds, ...nextTeam.reviewerModelIds
    ] : [];
    const nextModels = (models || []).filter((model) => model.enabled || assignedIds.includes(model.id));
    const nextBlueprintId = blueprintId || null;
    const nextTitle = blueprintTitle || '';
    const nextProjectName = projectName || '';
    const blueprintChanged = nextBlueprintId !== this._blueprintId;

    const signature = JSON.stringify({
      blueprintId: nextBlueprintId,
      blueprintTitle: nextTitle,
      projectName: nextProjectName,
      team: nextTeam,
      teamDetails: teamDetails || null,
      modelOptions: nextModels.map((model) => [model.id, model.enabled, modelLabel(model)])
    });

    this._models = nextModels;
    this._team = nextTeam;
    this._teamDetails = teamDetails || null;
    this._blueprintId = nextBlueprintId;
    this._blueprintTitle = nextTitle;
    this._projectName = nextProjectName;

    if (typeof expanded === 'boolean') {
      this._expanded = expanded;
    } else if (blueprintChanged) {
      this._expanded = false;
    }

    // Do not clobber in-progress form edits during SSE refreshes when the underlying team data hasn't changed.
    if (this._expanded && signature === this._lastSignature) {
      return;
    }
    this._lastSignature = signature;
    this.render();
  }

  render() {
    if (!this._team) {
      this.shadowRoot.innerHTML = '';
      return;
    }
    const t = this._team;
    const d = this._teamDetails;
    const isBlueprintOverride = Boolean(t.blueprintOverrideApplied);
    const orchOverridden = Boolean(d?.orchestratorOverride);
    const coderOverridden = Array.isArray(d?.coderOverrides) && d.coderOverrides.length > 0;
    const reviewerOverridden = Array.isArray(d?.reviewerOverrides) && d.reviewerOverrides.length > 0;

    const roleScopeTag = (overridden) => {
      if (!isBlueprintOverride || !d) {
        return '';
      }
      return overridden
        ? `<span class="role-tag override" title="Overridden for this blueprint">override</span>`
        : `<span class="role-tag inherited" title="Inherited from project defaults">inherited</span>`;
    };

    const scopeBadge = isBlueprintOverride
      ? `<span class="override-badge">Override for &lsquo;${escapeHtml(this._blueprintTitle || 'this blueprint')}&rsquo;</span>`
      : `<span class="inherit-badge">Project defaults (${escapeHtml(this._projectName ? `all blueprints in ${this._projectName}` : 'all blueprints')})</span>`;

    const summaryPills = `
      <div class="summary-bar">
        <div class="role-group">
          <span class="role-label">Orchestrator</span>
          <span class="pill orch">${escapeHtml(t.orchestratorModelId)}</span>
          ${roleScopeTag(orchOverridden)}
        </div>
        <div class="role-group">
          <span class="role-label">Coders</span>
          ${t.coderModelIds.map((m) => `<span class="pill coder">${escapeHtml(m)}</span>`).join('')}
          ${roleScopeTag(coderOverridden)}
        </div>
        <div class="role-group">
          <span class="role-label">Reviewers</span>
          ${t.reviewerModelIds.map((m) => `<span class="pill reviewer">${escapeHtml(m)}</span>`).join('')}
          ${roleScopeTag(reviewerOverridden)}
        </div>
        <div class="summary-actions">
          ${scopeBadge}
          <button type="button" class="btn-secondary" id="toggle-edit" aria-expanded="${this._expanded ? 'true' : 'false'}">${this._expanded ? 'Close team editor' : 'Configure models'}</button>
        </div>
      </div>
    `;

    const orchestratorOptions = this._models.map((m) => `
      <option value="${escapeHtml(m.id)}" ${m.id === t.orchestratorModelId ? 'selected' : ''} ${!m.enabled && m.id !== t.orchestratorModelId ? 'disabled' : ''}>
        ${escapeHtml(modelLabel(m))}${m.enabled ? '' : ' (disabled)'}
      </option>
    `).join('');

    const renderChips = (roleName, selectedList) => this._models.map((m) => {
      const checked = selectedList.includes(m.id) ? 'checked' : '';
      return `
        <label class="chip">
          <input type="checkbox" name="${roleName}" value="${escapeHtml(m.id)}" ${checked} ${!m.enabled && !checked ? 'disabled' : ''}>
          <span>${escapeHtml(modelLabel(m))}${m.enabled ? '' : ' (disabled)'}</span>
        </label>
      `;
    }).join('');

    const projectDefaultsHint = d?.projectTeam && isBlueprintOverride
      ? `<div class="defaults-hint">
           Project defaults: Orch <code>${escapeHtml(d.projectTeam.orchestratorModelId)}</code>
           &middot; Coders <code>${escapeHtml(d.projectTeam.coderModelIds.join(', '))}</code>
           &middot; Reviewers <code>${escapeHtml(d.projectTeam.reviewerModelIds.join(', '))}</code>
         </div>`
      : '';

    const editorHtml = this._expanded ? `
      <form class="editor" id="team-form">
        ${projectDefaultsHint}
        <div class="editor-grid">
          <div class="field">
            <label for="orch-select">Orchestrator (single model) ${roleScopeTag(orchOverridden)}</label>
            <select id="orch-select" name="orchestrator">${orchestratorOptions}</select>
          </div>
          <div class="field">
            <label>Coders (select 1 or more) ${roleScopeTag(coderOverridden)}</label>
            <div class="chip-grid">${renderChips('coder', t.coderModelIds)}</div>
          </div>
          <div class="field">
            <label>Reviewers (select 1 or more) ${roleScopeTag(reviewerOverridden)}</label>
            <div class="chip-grid">${renderChips('reviewer', t.reviewerModelIds)}</div>
          </div>
        </div>
        <div class="editor-footer">
          <button type="submit" class="btn-primary" data-target="PROJECT">Save as project defaults (all blueprints)</button>
          <button type="button" class="btn-secondary" id="save-blueprint-override">Apply override for &lsquo;${escapeHtml(this._blueprintTitle || 'this blueprint')}&rsquo;</button>
          ${isBlueprintOverride ? `<button type="button" class="btn-danger" id="clear-blueprint-override">Reset &lsquo;${escapeHtml(this._blueprintTitle || 'blueprint')}&rsquo; to project defaults</button>` : ''}
        </div>
      </form>
    ` : '';

    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: block;
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 12px 14px;
        }
        .summary-bar {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 14px;
          justify-content: space-between;
        }
        .role-group {
          display: flex;
          align-items: center;
          flex-wrap: wrap;
          gap: 6px;
        }
        .role-label {
          font-size: 11px;
          text-transform: uppercase;
          letter-spacing: 0.05em;
          color: var(--text-muted);
          font-weight: 600;
        }
        .pill {
          font-family: var(--font-mono);
          font-size: 11px;
          padding: 3px 8px;
          border-radius: 999px;
          font-weight: 600;
        }
        .pill.orch { background: var(--accent-primary-bg); color: var(--accent-primary); border: 1px solid var(--accent-primary-border); }
        .pill.coder { background: var(--accent-purple-bg); color: var(--accent-purple); border: 1px solid var(--accent-purple-border); }
        .pill.reviewer { background: var(--accent-success-bg); color: var(--accent-success); border: 1px solid var(--accent-success-border); }
        .role-tag {
          font-size: 10px;
          font-weight: 600;
          padding: 1px 6px;
          border-radius: 4px;
        }
        .role-tag.override {
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
        }
        .role-tag.inherited {
          background: var(--bg-pill-neutral);
          color: var(--text-muted);
        }
        .summary-actions {
          display: flex;
          align-items: center;
          flex-wrap: wrap;
          gap: 8px;
          margin-left: auto;
        }
        .override-badge {
          font-size: 11px;
          padding: 3px 8px;
          border-radius: 999px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
          border: 1px solid var(--accent-warning-border);
          font-weight: 600;
        }
        .inherit-badge {
          font-size: 11px;
          color: var(--text-muted);
        }
        .editor {
          margin-top: 14px;
          padding-top: 14px;
          border-top: 1px solid var(--border-subtle);
        }
        .defaults-hint {
          margin-bottom: 12px;
          padding: 8px 10px;
          border-radius: var(--radius-sm);
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          font-size: 11px;
          color: var(--text-secondary);
        }
        .defaults-hint code {
          font-family: var(--font-mono);
          color: var(--text-primary);
        }
        .editor-grid {
          display: grid;
          grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
          gap: 14px;
        }
        .field label {
          display: flex;
          align-items: center;
          gap: 6px;
          font-size: 12px;
          font-weight: 600;
          color: var(--text-secondary);
          margin-bottom: 6px;
        }
        select {
          width: 100%;
          padding: 8px 10px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          font-size: 13px;
        }
        .chip-grid {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
        }
        .chip {
          display: inline-flex !important;
          align-items: center;
          gap: 6px;
          padding: 5px 9px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          cursor: pointer;
          font-size: 12px !important;
          font-weight: 500 !important;
          color: var(--text-primary) !important;
          margin-bottom: 0 !important;
        }
        .chip small {
          color: var(--text-muted);
          font-size: 10px;
        }
        .editor-footer {
          display: flex;
          flex-wrap: wrap;
          gap: 8px;
          margin-top: 14px;
        }
        button {
          border-radius: var(--radius-sm);
          padding: 7px 12px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        button:focus-visible,
        select:focus-visible,
        input:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .btn-primary {
          background: var(--btn-primary-bg);
          color: var(--btn-primary-text);
          border: none;
        }
        .btn-primary:hover {
          background: var(--btn-primary-hover);
        }
        .btn-secondary {
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
        }
        .btn-danger {
          background: var(--accent-danger-bg);
          color: var(--accent-danger);
          border: 1px solid var(--accent-danger-border);
        }
      </style>
      ${summaryPills}
      ${editorHtml}
    `;

    this.shadowRoot.getElementById('toggle-edit').addEventListener('click', () => {
      this._expanded = !this._expanded;
      this.render();
    });

    const form = this.shadowRoot.getElementById('team-form');
    if (form) {
      const readSelection = () => ({
        orchestratorModelId: this.shadowRoot.getElementById('orch-select').value,
        coderModelIds: [...form.querySelectorAll('input[name="coder"]:checked')].map((el) => el.value),
        reviewerModelIds: [...form.querySelectorAll('input[name="reviewer"]:checked')].map((el) => el.value)
      });

      form.addEventListener('submit', (e) => {
        e.preventDefault();
        this.dispatchEvent(new CustomEvent('save-project-team', {
          detail: readSelection(),
          bubbles: true,
          composed: true
        }));
      });

      this.shadowRoot.getElementById('save-blueprint-override').addEventListener('click', () => {
        this.dispatchEvent(new CustomEvent('save-blueprint-team-override', {
          detail: readSelection(),
          bubbles: true,
          composed: true
        }));
      });

      const clearBtn = this.shadowRoot.getElementById('clear-blueprint-override');
      if (clearBtn) {
        clearBtn.addEventListener('click', () => {
          this.dispatchEvent(new CustomEvent('clear-blueprint-team-override', {
            bubbles: true,
            composed: true
          }));
        });
      }
    }
  }
}

customElements.define('team-config-panel', TeamConfigPanel);
