import { escapeHtml, formatDuration, formatTime, statusLabel } from '../utils.js';

/**
 * Slide-over detail drawer displaying task description, inline editing/reprioritization, guidance comments,
 * blocker resolution, claim release, human review decisions, and chronological audit trail.
 */
class TaskDetailDrawer extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._task = null;
    this._events = [];
    this._priorityLevels = 3;
    this._health = null;
    this._editing = false;
  }

  set data({ task, events, priorityLevels, health }) {
    const changedTask = this._task?.id !== task?.id;
    this._task = task;
    this._events = events || [];
    this._priorityLevels = priorityLevels || 3;
    this._health = health || null;
    if (changedTask) {
      this._editing = false;
    }
    this.render();
  }

  render() {
    const t = this._task;
    if (!t) {
      this.shadowRoot.innerHTML = '';
      return;
    }

    const canBlock = t.status === 'TODO' || t.status === 'IN_PROGRESS';
    const isAwaitingInput = t.status === 'BLOCKED' && t.blockedReason === 'AWAITING_USER_INPUT';
    const canUnblock = t.status === 'BLOCKED' && (t.blockedReason === 'MANUAL' || isAwaitingInput);
    const canRelease = t.status === 'IN_PROGRESS' || (t.status === 'IN_REVIEW' && Boolean(t.reviewerAgent));
    const canReview = t.status === 'IN_REVIEW';
    const canCancel = t.status !== 'DONE' && t.status !== 'CANCELLED';
    const canReopen = t.status === 'DONE' || t.status === 'CANCELLED';
    const isTerminal = t.status === 'DONE' || t.status === 'CANCELLED';
    const priorityLabel = t.priority?.label || `P${t.priority?.rank ?? 0}`;

    const priorityOptions = Array.from({ length: this._priorityLevels }, (_, i) => `P${i}`)
      .map((label) => `<option value="${label}" ${label === priorityLabel ? 'selected' : ''}>${label}</option>`)
      .join('');

    const editSection = this._editing ? `
      <form class="panel" id="edit-form">
        <h4 class="section-title">Edit task &amp; priority</h4>
        <div class="field">
          <label>Title</label>
          <input type="text" name="title" required value="${escapeHtml(t.title)}">
        </div>
        <div class="field">
          <label>Description</label>
          <textarea name="description">${escapeHtml(t.description || '')}</textarea>
        </div>
        ${!isTerminal ? `
        <div class="field">
          <label>Priority tier</label>
          <select name="priority">${priorityOptions}</select>
          <div class="hint">Promoting above running lower-priority tasks automatically moves them to BLOCKED.</div>
        </div>` : ''}
        <div class="row-actions">
          <button type="submit" class="btn primary">Save task</button>
          <button type="button" class="btn" id="cancel-edit">Cancel</button>
        </div>
      </form>
    ` : '';

    const unblockSection = canUnblock ? `
      <form class="panel ${isAwaitingInput ? 'highlight-review' : 'highlight-warn'}" id="unblock-form">
        <h4 class="section-title">${isAwaitingInput ? 'Waiting on your input' : 'Answer blocker &amp; unblock'}</h4>
        ${isAwaitingInput && t.latestNote ? `<p class="desc" style="margin-bottom:10px; color:var(--text-primary);">${escapeHtml(t.latestNote)}</p>` : ''}
        <div class="field">
          <textarea name="note" required placeholder="${isAwaitingInput ? 'Type your answer or decision for the agent...' : "Answer the agent's question or describe how the blocker is resolved..."}"></textarea>
        </div>
        <button type="submit" class="btn success">${isAwaitingInput ? 'Send answer &amp; return to TODO' : 'Post answer &amp; return to TODO'}</button>
      </form>
    ` : '';

    const humanReviewSection = canReview ? `
      <form class="panel highlight-review" id="review-form">
        <h4 class="section-title">Human review decision</h4>
        <div class="field">
          <textarea name="note" placeholder="Review feedback (required when requesting changes, optional when approving)..."></textarea>
        </div>
        <div class="row-actions">
          <button type="button" class="btn success" id="human-approve-btn">Approve as human</button>
          <button type="button" class="btn warn" id="human-changes-btn">Request changes</button>
        </div>
      </form>
    ` : '';

    const ev = t.evidence;
    const hasEvidence = ev && (ev.branchOrCommit || ev.testCommand || ev.testSummary || ev.diffSummary || (ev.changedFiles && ev.changedFiles.length > 0));
    const evidenceSection = hasEvidence ? `
      <div class="panel">
        <h4 class="section-title">Submitted work evidence</h4>
        <div class="meta-grid" style="margin-bottom:8px;">
          <div><div class="meta-label">Branch / commit</div><div class="meta-val">${escapeHtml(ev.branchOrCommit || '—')}</div></div>
          <div><div class="meta-label">Tests</div><div class="meta-val">${escapeHtml(ev.testSummary || '—')}</div></div>
        </div>
        ${ev.testCommand ? `<div class="hint" style="font-family:var(--font-mono); margin-bottom:6px;">$ ${escapeHtml(ev.testCommand)}</div>` : ''}
        ${ev.diffSummary ? `<p class="desc" style="margin-bottom:8px;">${escapeHtml(ev.diffSummary)}</p>` : ''}
        ${ev.changedFiles?.length ? `<div class="hint" style="font-family:var(--font-mono);">Files: ${ev.changedFiles.map((f) => escapeHtml(f)).join(', ')}</div>` : ''}
      </div>
    ` : '';

    const eventsHtml = this._events.length === 0
      ? `<div class="empty">No events recorded yet.</div>`
      : this._events.map((ev) => `
          <div class="event ${ev.eventType === 'HUMAN_GUIDANCE' ? 'guidance' : ''}">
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
          background: rgba(0, 0, 0, 0.58);
          display: flex;
          justify-content: flex-end;
          z-index: 40;
        }
        .drawer {
          width: min(560px, 96vw);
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
        .head-actions { display: flex; gap: 6px; }
        h3 { margin: 0 0 6px 0; font-size: 17px; }
        .sub {
          font-family: var(--font-mono);
          font-size: 11px;
          color: var(--text-muted);
        }
        .body {
          flex: 1;
          overflow-y: auto;
          padding: 16px 20px;
          display: flex;
          flex-direction: column;
          gap: 14px;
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
        .meta-label { color: var(--text-muted); font-size: 11px; text-transform: uppercase; }
        .meta-val { font-weight: 600; margin-top: 2px; font-family: var(--font-mono); word-break: break-word; }
        .section-title {
          font-size: 11px;
          text-transform: uppercase;
          letter-spacing: 0.06em;
          color: var(--text-muted);
          margin: 0 0 8px 0;
        }
        .desc { margin: 0; color: var(--text-secondary); white-space: pre-wrap; font-size: 13px; }
        .panel {
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-md);
          padding: 12px;
        }
        .panel.highlight-warn { border-color: var(--accent-danger); }
        .panel.highlight-review { border-color: var(--accent-warning); }
        .field { margin-bottom: 8px; }
        .field label { display: block; font-size: 11px; font-weight: 600; color: var(--text-secondary); margin-bottom: 4px; }
        input[type="text"], textarea, select {
          width: 100%;
          padding: 7px 9px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface);
          color: var(--text-primary);
          font-family: inherit;
          font-size: 12px;
          box-sizing: border-box;
        }
        textarea { min-height: 60px; resize: vertical; }
        input::placeholder,
        textarea::placeholder {
          color: var(--text-muted);
          opacity: 1;
        }
        button:focus-visible,
        input:focus-visible,
        textarea:focus-visible,
        select:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        .hint { font-size: 11px; color: var(--text-muted); margin-top: 4px; }
        .row-actions { display: flex; flex-wrap: wrap; gap: 7px; }
        .btn {
          border-radius: var(--radius-sm);
          padding: 6px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
        }
        .btn:hover { background: var(--bg-surface-hover); }
        .btn.primary { background: var(--btn-primary-bg); border-color: var(--btn-primary-bg); color: var(--btn-primary-text); }
        .btn.primary:hover { background: var(--btn-primary-hover); border-color: var(--btn-primary-hover); }
        .btn.success { background: var(--accent-success-bg); border-color: var(--accent-success-border); color: var(--accent-success); }
        .btn.warn { background: var(--accent-warning-bg); border-color: var(--accent-warning-border); color: var(--accent-warning); }
        .btn.danger { background: var(--accent-danger-bg); border-color: var(--accent-danger-border); color: var(--accent-danger); }
        .timeline { display: flex; flex-direction: column; gap: 8px; }
        .event {
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-sm);
          padding: 9px 11px;
        }
        .event.guidance { border-left: 3px solid var(--accent-primary); }
        .event-head {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
          align-items: center;
          font-size: 11px;
          margin-bottom: 4px;
        }
        .ev-type { font-family: var(--font-mono); font-weight: 700; color: var(--accent-primary); }
        .ev-meta { color: var(--text-secondary); }
        .ev-time { margin-left: auto; color: var(--text-muted); font-family: var(--font-mono); }
        .ev-msg { font-size: 12px; color: var(--text-primary); white-space: pre-wrap; }
        .empty { font-size: 12px; color: var(--text-muted); }
      </style>
      <div class="backdrop" id="backdrop">
        <aside class="drawer" aria-label="Task details">
          <div class="head">
            <div>
              <h3>${escapeHtml(t.title)}</h3>
              <div class="sub">${escapeHtml(priorityLabel)} &middot; ${escapeHtml(statusLabel(t.status))} &middot; ID ${escapeHtml(t.id)}</div>
            </div>
            <div class="head-actions">
              <button class="btn" id="toggle-edit">${this._editing ? 'Hide edit' : 'Edit'}</button>
              <button class="btn" id="close-btn">Close</button>
            </div>
          </div>
          <div class="body">
            ${editSection}
            <div class="meta-grid">
              <div><div class="meta-label">Status</div><div class="meta-val">${escapeHtml(t.status)}</div></div>
              <div><div class="meta-label">Progress</div><div class="meta-val">${t.progressPercent}%</div></div>
              <div><div class="meta-label">Coder</div><div class="meta-val">${escapeHtml(t.coderModelId || 'Unassigned')}${t.coderAgent ? ` (${escapeHtml(t.coderAgent)})` : ''}</div></div>
              <div><div class="meta-label">Reviewer</div><div class="meta-val">${escapeHtml(t.reviewerModelId || 'Unassigned')}${t.reviewerAgent ? ` (${escapeHtml(t.reviewerAgent)})` : ''}</div></div>
              <div><div class="meta-label">Blocked reason</div><div class="meta-val">${escapeHtml(t.blockedReason)}</div></div>
              <div><div class="meta-label">Health / idle</div><div class="meta-val">${this._health ? `${this._health.reviewCycles} reject(s) · ${escapeHtml(formatDuration(this._health.idleSeconds))} idle${this._health.stale ? ' · STALE' : ''}` : `v${t.version}`}</div></div>
              <div><div class="meta-label">Active time</div><div class="meta-val">${this._health ? `Coding ${escapeHtml(formatDuration(this._health.codingSeconds))} · Review ${escapeHtml(formatDuration(this._health.reviewSeconds))} · Total ${escapeHtml(formatDuration(this._health.totalWorkSeconds))}` : '&mdash;'}</div></div>
              <div><div class="meta-label">Lead time</div><div class="meta-val">${this._health ? escapeHtml(formatDuration(this._health.leadTimeSeconds)) : '&mdash;'}</div></div>
            </div>
            <div>
              <h4 class="section-title">Description</h4>
              <p class="desc">${escapeHtml(t.description || 'No description provided.')}</p>
            </div>
            ${evidenceSection}
            ${unblockSection}
            ${humanReviewSection}
            <form class="panel" id="comment-form">
              <h4 class="section-title">Post human guidance for agents</h4>
              <div class="field">
                <textarea name="comment" required placeholder="Add clarification, constraints, or hints — agents read this in get_task_events and latestNote..."></textarea>
              </div>
              <button type="submit" class="btn primary">Post guidance comment</button>
            </form>
            <div class="panel">
              <h4 class="section-title">Lifecycle &amp; claim controls</h4>
              <div class="field">
                <input type="text" id="action-note" placeholder="Optional reason/note for the action below">
              </div>
              <div class="row-actions">
                ${canRelease ? `<button type="button" class="btn warn" id="release-claim-btn">Release claim</button>` : ''}
                ${canBlock ? `<button type="button" class="btn" data-action="BLOCK_MANUAL">Block manually</button>` : ''}
                ${canReopen ? `<button type="button" class="btn" data-action="REOPEN">Reopen to TODO</button>` : ''}
                ${canCancel ? `<button type="button" class="btn danger" data-action="CANCEL">Cancel task</button>` : ''}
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
    this.shadowRoot.getElementById('toggle-edit').addEventListener('click', () => {
      this._editing = !this._editing;
      this.render();
    });
    this.shadowRoot.getElementById('cancel-edit')?.addEventListener('click', () => {
      this._editing = false;
      this.render();
    });

    this.shadowRoot.getElementById('edit-form')?.addEventListener('submit', (e) => {
      e.preventDefault();
      const form = e.target;
      this.dispatchEvent(new CustomEvent('task-edit', {
        detail: {
          taskId: t.id,
          title: form.title.value,
          description: form.description.value,
          priority: form.priority ? form.priority.value : null
        },
        bubbles: true,
        composed: true
      }));
      this._editing = false;
    });

    this.shadowRoot.getElementById('comment-form').addEventListener('submit', (e) => {
      e.preventDefault();
      const note = e.target.comment.value.trim();
      if (!note) {
        return;
      }
      this.dispatchEvent(new CustomEvent('task-comment', {
        detail: { taskId: t.id, note },
        bubbles: true,
        composed: true
      }));
      e.target.reset();
    });

    this.shadowRoot.getElementById('unblock-form')?.addEventListener('submit', (e) => {
      e.preventDefault();
      const note = e.target.note.value.trim();
      this.dispatchEvent(new CustomEvent('task-action', {
        detail: { taskId: t.id, action: 'UNBLOCK_MANUAL', note },
        bubbles: true,
        composed: true
      }));
    });

    this.shadowRoot.getElementById('human-approve-btn')?.addEventListener('click', () => {
      const note = this.shadowRoot.querySelector('#review-form textarea[name="note"]')?.value?.trim() || '';
      this.dispatchEvent(new CustomEvent('task-human-approve', {
        detail: { taskId: t.id, note },
        bubbles: true,
        composed: true
      }));
    });

    this.shadowRoot.getElementById('human-changes-btn')?.addEventListener('click', () => {
      const textarea = this.shadowRoot.querySelector('#review-form textarea[name="note"]');
      const note = textarea?.value?.trim() || '';
      if (!note) {
        textarea?.focus();
        return;
      }
      this.dispatchEvent(new CustomEvent('task-human-changes', {
        detail: { taskId: t.id, note },
        bubbles: true,
        composed: true
      }));
    });

    this.shadowRoot.getElementById('release-claim-btn')?.addEventListener('click', () => {
      const note = this.shadowRoot.getElementById('action-note')?.value?.trim() || '';
      this.dispatchEvent(new CustomEvent('task-release-claim', {
        detail: { taskId: t.id, note },
        bubbles: true,
        composed: true
      }));
    });

    this.shadowRoot.querySelectorAll('button[data-action]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const note = this.shadowRoot.getElementById('action-note')?.value?.trim() || '';
        this.dispatchEvent(new CustomEvent('task-action', {
          detail: { taskId: t.id, action: btn.dataset.action, note },
          bubbles: true,
          composed: true
        }));
      });
    });
  }
}

customElements.define('task-detail-drawer', TaskDetailDrawer);
