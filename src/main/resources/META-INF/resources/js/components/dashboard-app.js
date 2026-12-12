import { api } from '../api-client.js';
import { DashboardEventClient } from '../event-store.js';
import { escapeHtml, formatDuration } from '../utils.js';

const THEME_STORAGE_KEY = 'ai-dashboard-theme';
const BASE_DOCUMENT_TITLE = 'AI Agent Progress Dashboard';

/**
 * Top-level shell managing state, dark-mode default theme, live SSE updates, modals, and dashboard layout.
 */
class DashboardApp extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._models = [];
    this._projects = [];
    this._blueprints = [];
    this._selectedProjectId = null;
    this._selectedBlueprintId = null;
    this._snapshot = null;
    this._telemetry = [];
    this._selectedTask = null;
    this._selectedTaskEvents = [];
    this._activity = [];
    this._harnessApprovals = [];
    this._approvalBannerSignature = '';
    this._approvalSettings = { interactiveEnabled: true, connectedBrowsers: 0, sessionRules: [], csrfToken: '' };
    this._approvalTicker = null;
    this._sseConnected = false;
    this._toast = null;
    this._toastTimer = null;
    this._modal = null;
    this._theme = localStorage.getItem(THEME_STORAGE_KEY) || 'dark';
    this._eventClient = new DashboardEventClient();
  }

  connectedCallback() {
    document.documentElement.dataset.theme = this._theme;
    this.renderShell();
    this._bindEvents();
    this._eventClient.connect();
    this.loadInitialData();
  }

  disconnectedCallback() {
    this._eventClient.disconnect();
    clearInterval(this._approvalTicker);
  }

  async loadInitialData() {
    try {
      const [models, projects, recentEvents, harnessApprovals, approvalSettings] = await Promise.all([
        api.listModels(true),
        api.listProjects(),
        api.getRecentActivity(35),
        api.listHarnessApprovals(),
        api.getHarnessApprovalSettings()
      ]);
      this._models = models;
      this._projects = projects;
      this._harnessApprovals = harnessApprovals || [];
      this._approvalSettings = approvalSettings || this._approvalSettings;
      this._activity = recentEvents.map((ev) => ({
        type: ev.eventType,
        summary: `${ev.agentRole}${ev.modelId ? ` (${ev.modelId})` : ''}: ${ev.message}`,
        timestamp: ev.createdAt,
        kind: this._classifyEvent(ev.eventType)
      }));

      if (!this._selectedProjectId && projects.length > 0) {
        this._selectedProjectId = projects[0].project.id;
      }
      if (this._selectedProjectId) {
        await this.loadProjectBlueprints(this._selectedProjectId, true);
      } else {
        this._blueprints = [];
        this._snapshot = null;
      }
      this.syncViews();
    } catch (err) {
      this.showToast(err.message, 'error');
    }
  }

  async loadProjectBlueprints(projectId, keepBlueprintIfPresent = false) {
    const [blueprints, telemetry] = await Promise.all([
      api.listBlueprints(projectId),
      api.getProjectTelemetry(projectId)
    ]);
    this._blueprints = blueprints;
    this._telemetry = telemetry;
    const matchesExisting = keepBlueprintIfPresent && this._blueprints.some((b) => b.id === this._selectedBlueprintId);
    if (!matchesExisting) {
      this._selectedBlueprintId = this._blueprints.length > 0 ? this._blueprints[0].id : null;
    }
    if (this._selectedBlueprintId) {
      this._snapshot = await api.getBlueprintSnapshot(this._selectedBlueprintId);
    } else {
      this._snapshot = null;
    }
  }

  async refreshActiveState() {
    try {
      const [models, projects, harnessApprovals, approvalSettings] = await Promise.all([
        api.listModels(true),
        api.listProjects(),
        api.listHarnessApprovals(),
        api.getHarnessApprovalSettings()
      ]);
      this._models = models;
      this._projects = projects;
      this._harnessApprovals = harnessApprovals || [];
      this._approvalSettings = approvalSettings || this._approvalSettings;
      if (this._selectedProjectId && projects.some((p) => p.project.id === this._selectedProjectId)) {
        await this.loadProjectBlueprints(this._selectedProjectId, true);
      } else if (projects.length > 0) {
        this._selectedProjectId = projects[0].project.id;
        await this.loadProjectBlueprints(this._selectedProjectId, false);
      }
      if (this._selectedTask) {
        const allTasks = (this._snapshot?.tiers || []).flatMap((tier) => tier.tasks);
        const refreshedTask = allTasks.find((t) => t.id === this._selectedTask.id);
        if (refreshedTask) {
          this._selectedTask = refreshedTask;
          this._selectedTaskEvents = await api.getTaskEvents(refreshedTask.id);
        }
      }
      this.syncViews();
    } catch (err) {
      this.showToast(err.message, 'error');
    }
  }

  _bindEvents() {
    this._eventClient.addEventListener('connection-change', (e) => {
      this._sseConnected = e.detail.connected;
      this.syncHeader();
    });

    this._eventClient.addEventListener('dashboard-event', (e) => {
      const ev = e.detail;
      this._activity = [
        {
          type: ev.type,
          summary: ev.summary,
          timestamp: ev.timestamp,
          kind: this._classifyEvent(ev.type)
        },
        ...this._activity
      ].slice(0, 60);
      this.refreshActiveState();
    });

    this.shadowRoot.addEventListener('select-project', async (e) => {
      this._selectedProjectId = e.detail.projectId;
      this._selectedTask = null;
      await this.loadProjectBlueprints(this._selectedProjectId, false);
      this.syncViews();
    });

    this.shadowRoot.addEventListener('select-blueprint', async (e) => {
      this._selectedBlueprintId = e.detail.blueprintId;
      this._selectedTask = null;
      this._snapshot = await api.getBlueprintSnapshot(this._selectedBlueprintId);
      this.syncViews();
    });

    this.shadowRoot.addEventListener('select-task', async (e) => {
      this._selectedTask = e.detail.task;
      this._selectedTaskEvents = await api.getTaskEvents(this._selectedTask.id);
      this.syncDrawer();
    });

    this.shadowRoot.addEventListener('close-drawer', () => {
      this._selectedTask = null;
      this._selectedTaskEvents = [];
      this.syncDrawer();
    });

    this.shadowRoot.addEventListener('task-action', async (e) => {
      const { taskId, action, note } = e.detail;
      try {
        await api.performTaskAction(taskId, action, note);
        this.showToast(`Applied ${action}`, 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('task-edit', async (e) => {
      const { taskId, title, description, priority } = e.detail;
      try {
        const result = await api.updateTask(taskId, { title, description, priority });
        const extra = result.preemptedTasks.length > 0
          ? ` (preempted ${result.preemptedTasks.length} lower-priority task(s))`
          : result.unlockedPriorityTier
            ? ` (unlocked ${result.unlockedPriorityTier})`
            : '';
        this.showToast(`Updated task${extra}`, 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('task-comment', async (e) => {
      try {
        await api.addTaskComment(e.detail.taskId, e.detail.note);
        this.showToast('Posted guidance comment', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('task-release-claim', async (e) => {
      try {
        await api.releaseTaskClaim(e.detail.taskId, e.detail.note);
        this.showToast('Released agent claim', 'info');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('task-human-approve', async (e) => {
      try {
        const result = await api.approveTaskAsHuman(e.detail.taskId, e.detail.note);
        const unlock = result.unlockedPriorityTier ? ` — unlocked ${result.unlockedPriorityTier}` : '';
        this.showToast(`Approved task as human${unlock}`, 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('task-human-changes', async (e) => {
      try {
        await api.requestChangesAsHuman(e.detail.taskId, e.detail.note);
        this.showToast('Requested changes — returned task to TODO', 'info');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('save-project-team', async (e) => {
      if (!this._selectedProjectId) {
        return;
      }
      try {
        await api.updateProjectTeam(this._selectedProjectId, e.detail);
        this.showToast('Updated project default models', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('save-blueprint-team-override', async (e) => {
      if (!this._selectedBlueprintId) {
        return;
      }
      try {
        await api.setBlueprintTeamOverride(this._selectedBlueprintId, e.detail);
        this.showToast('Applied blueprint-level model override', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('clear-blueprint-team-override', async () => {
      if (!this._selectedBlueprintId) {
        return;
      }
      try {
        await api.clearBlueprintTeamOverride(this._selectedBlueprintId);
        this.showToast('Reset blueprint to project default models', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('open-new-project', () => this.openModal('new-project'));
    this.shadowRoot.addEventListener('open-models-modal', () => this.openModal('models'));
    this.shadowRoot.addEventListener('open-new-blueprint', () => this.openModal('new-blueprint'));
    this.shadowRoot.addEventListener('open-edit-blueprint', (e) => this.openModal('edit-blueprint', e.detail.blueprint));
    this.shadowRoot.addEventListener('open-new-task', (e) => this.openModal('new-task', e.detail));

    this.shadowRoot.addEventListener('approve-blueprint', async (e) => {
      try {
        await api.approveBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint approved — Coders and Reviewers can now claim tasks', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('pause-blueprint', async (e) => {
      try {
        await api.pauseBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint paused — agent claiming and progress are halted', 'info');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('resume-blueprint', async (e) => {
      try {
        await api.resumeBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint resumed — agents can continue executing tasks', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('archive-blueprint', async (e) => {
      try {
        await api.archiveBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint archived', 'info');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('copy-orchestrator-brief', async () => {
      await this.copyOrchestratorBrief();
    });
  }

  async copyOrchestratorBrief() {
    if (!this._snapshot) {
      return;
    }
    const { blueprint, effectiveTeam } = this._snapshot;
    const projectSummary = this._projects.find((p) => p.project.id === blueprint.projectId);
    const projectName = projectSummary?.project?.name || blueprint.projectId;
    const brief = [
      `# Orchestrator brief: ${projectName} / ${blueprint.title}`,
      '',
      `- MCP Server URL: ${window.location.origin}/mcp`,
      `- Project ID: ${blueprint.projectId}`,
      `- Blueprint ID: ${blueprint.id}`,
      `- Blueprint status: ${blueprint.status}`,
      `- Priority levels: ${blueprint.priorityLevels} (P0 highest .. P${blueprint.priorityLevels - 1} lowest)`,
      `- Orchestrator model: ${effectiveTeam.orchestratorModelId}`,
      `- Authorized Coder models: ${effectiveTeam.coderModelIds.join(', ')}`,
      `- Authorized Reviewer models: ${effectiveTeam.reviewerModelIds.join(', ')}`,
      '',
      '## Blueprint overview',
      blueprint.summaryMarkdown || '(No summary provided yet)',
      '',
      '## MCP workflow instructions',
      '0. Follow the ai-dashboard skill. In /swarm, act as the Coordinator-as-MCP-bridge: the coordinator handles all ai-dashboard MCP calls using each worker\'s real agentId and pinned modelId while Coder and Reviewer workers stay inside the workspace without calling MCP or reading ~/.gemini/.',
      `1. Call get_blueprint(blueprintId="${blueprint.id}") and get_team_config(blueprintId="${blueprint.id}") to inspect current state.`,
      '2. As Orchestrator, call create_task to populate prioritized tasks (P0..P(N-1)).',
      '3. If the blueprint status is DRAFT, ask the user to click "Approve & start blueprint" in the dashboard and reply "go" here.',
      '4. Once ACTIVE, dispatch authorized Coder workers (claim_next_task(role="CODER"), report_task_progress, submit_for_review) and verify builds/tests.',
      '5. Pipeline authorized Reviewer workers in parallel as soon as any task enters IN_REVIEW (claim_next_task(role="REVIEWER"), then relay each reviewer\'s independent approve_task or request_changes verdict).',
      '6. Keep looping across every priority tier (Code -> Review -> Unlock -> Next tier) until all tasks are complete, respecting strict priority gating.'
    ].join('\n');

    try {
      await navigator.clipboard.writeText(brief);
      this.showToast('Copied Orchestrator brief to clipboard', 'success');
    } catch {
      this.openModal('brief-fallback', brief);
    }
  }

  _classifyEvent(type) {
    const upper = String(type || '').toUpperCase();
    if (upper.includes('UNLOCK') || upper.includes('APPROVED') || upper.includes('RESOLVED')) return 'unlock';
    if (upper.includes('APPROVAL_PENDING') || upper.includes('AWAITING_USER_INPUT') || upper.includes('PREEMPT') || upper.includes('BLOCK')) return 'preempt';
    if (upper.includes('REVIEW')) return 'review';
    return '';
  }

  toggleTheme() {
    this._theme = this._theme === 'dark' ? 'light' : 'dark';
    localStorage.setItem(THEME_STORAGE_KEY, this._theme);
    document.documentElement.dataset.theme = this._theme;
    this.syncHeader();
  }

  showToast(message, level = 'info') {
    this._toast = { message, level };
    clearTimeout(this._toastTimer);
    this.syncToast();
    this._toastTimer = setTimeout(() => {
      this._toast = null;
      this.syncToast();
    }, 5000);
  }

  renderShell() {
    this.shadowRoot.innerHTML = `
      <style>
        :host {
          display: flex;
          flex-direction: column;
          height: 100vh;
          background: var(--bg-canvas);
          color: var(--text-primary);
        }
        header {
          height: 54px;
          padding: 0 18px;
          background: var(--bg-surface);
          border-bottom: 1px solid var(--border-subtle);
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 12px;
          flex-shrink: 0;
        }
        .brand {
          display: flex;
          align-items: center;
          gap: 10px;
          font-weight: 700;
          font-size: 15px;
        }
        .brand-mark {
          width: 24px;
          height: 24px;
          border-radius: 6px;
          background: var(--btn-primary-bg);
          display: grid;
          place-items: center;
          color: var(--btn-primary-text);
          font-size: 12px;
          font-family: var(--font-mono);
        }
        .status-bar {
          display: flex;
          align-items: center;
          gap: 10px;
          flex-wrap: wrap;
        }
        .mcp-pill {
          font-family: var(--font-mono);
          font-size: 11px;
          padding: 4px 9px;
          border-radius: var(--radius-sm);
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          color: var(--text-secondary);
        }
        .sse-pill {
          font-size: 11px;
          font-weight: 600;
          padding: 4px 9px;
          border-radius: 999px;
          display: inline-flex;
          align-items: center;
          gap: 6px;
        }
        .sse-pill.live { background: var(--accent-success-bg); color: var(--accent-success); }
        .sse-pill.offline { background: var(--accent-danger-bg); color: var(--accent-danger); }
        .sse-dot { width: 7px; height: 7px; border-radius: 50%; background: currentColor; }
        .theme-btn {
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 5px 10px;
          font-size: 12px;
          font-weight: 600;
          cursor: pointer;
        }
        .workspace {
          flex: 1;
          min-height: 0;
          display: grid;
          grid-template-columns: 270px minmax(0, 1fr) 300px;
        }
        @media (max-width: 1120px) {
          .workspace { grid-template-columns: 240px minmax(0, 1fr); }
          activity-feed { display: none; }
        }
        @media (max-width: 780px) {
          .workspace { grid-template-columns: 1fr; }
          project-sidebar { height: auto; border-right: none; border-bottom: 1px solid var(--border-subtle); }
        }
        main {
          overflow-y: auto;
          padding: 18px 20px;
          display: flex;
          flex-direction: column;
          gap: 14px;
        }
        .empty-state {
          margin: auto;
          max-width: 440px;
          text-align: center;
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-lg);
          padding: 28px 24px;
        }
        .empty-state h2 { margin: 0 0 8px 0; }
        .empty-state p { margin: 0 0 16px 0; color: var(--text-secondary); }
        .btn-primary {
          background: var(--btn-primary-bg);
          color: var(--btn-primary-text);
          border: none;
          border-radius: var(--radius-sm);
          padding: 8px 14px;
          font-size: 13px;
          font-weight: 600;
          cursor: pointer;
        }
        .btn-primary:hover { background: var(--btn-primary-hover); }
        button:focus-visible,
        input:focus-visible,
        textarea:focus-visible,
        select:focus-visible {
          outline: 2px solid var(--focus-ring);
          outline-offset: 2px;
        }
        input::placeholder,
        textarea::placeholder {
          color: var(--text-muted);
          opacity: 1;
        }
        .lanes {
          display: flex;
          flex-direction: column;
          gap: 12px;
        }
        .attention-bar {
          background: var(--accent-danger-bg);
          border: 1px solid var(--accent-danger);
          border-radius: var(--radius-md);
          padding: 10px 14px;
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 8px;
          font-size: 12px;
        }
        .attention-title {
          font-weight: 700;
          color: var(--accent-danger);
        }
        .attention-btn {
          background: var(--bg-surface);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 4px 8px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
        }
        .attention-btn:hover { border-color: var(--accent-primary); }
        .attention-btn.input-needed {
          background: var(--accent-warning-bg);
          border-color: var(--accent-warning);
          color: var(--accent-warning);
        }
        .harness-approval-banner {
          background: var(--accent-warning-bg);
          border: 2px solid var(--accent-warning);
          border-radius: var(--radius-md);
          padding: 12px 14px;
          display: flex;
          flex-direction: column;
          gap: 8px;
          box-shadow: var(--shadow-sm);
        }
        .harness-approval-head {
          display: flex;
          align-items: center;
          gap: 8px;
          font-size: 13px;
          font-weight: 700;
          color: var(--accent-warning);
        }
        .pulse-dot {
          width: 9px;
          height: 9px;
          border-radius: 50%;
          background: var(--accent-warning);
          animation: harness-pulse 1.4s infinite;
          flex-shrink: 0;
        }
        @keyframes harness-pulse {
          0%, 100% { opacity: 1; transform: scale(1); }
          50% { opacity: 0.35; transform: scale(0.8); }
        }
        .harness-approval-row {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          justify-content: space-between;
          gap: 8px;
          padding: 7px 10px;
          border-radius: var(--radius-sm);
          background: var(--bg-surface);
          border: 1px solid var(--border-subtle);
          font-size: 12px;
        }
        .harness-approval-meta {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 8px;
        }
        .harness-tool-pill {
          font-family: var(--font-mono);
          font-size: 11px;
          font-weight: 700;
          padding: 2px 7px;
          border-radius: 4px;
          background: var(--accent-warning-bg);
          color: var(--accent-warning);
        }
        .harness-target {
          font-family: var(--font-mono);
          color: var(--text-primary);
          word-break: break-all;
        }
        .harness-sub {
          font-size: 11px;
          color: var(--text-muted);
        }
        .harness-actions {
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 6px;
        }
        .approval-btn {
          border-radius: var(--radius-sm);
          padding: 5px 10px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
        }
        .approval-btn:hover { background: var(--bg-surface-hover); }
        .approval-btn.allow {
          background: var(--btn-approve-bg);
          border-color: var(--btn-approve-bg);
          color: var(--btn-approve-text);
        }
        .approval-btn.allow:hover {
          background: var(--btn-approve-hover);
          border-color: var(--btn-approve-hover);
        }
        .approval-btn.allow-ws {
          background: var(--accent-primary-bg);
          border-color: var(--accent-primary-border);
          color: var(--accent-primary);
        }
        .approval-btn.deny {
          background: var(--accent-danger-bg);
          border-color: var(--accent-danger-border);
          color: var(--accent-danger);
        }
        .deny-reason-input {
          padding: 4px 8px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          font-size: 11px;
          width: 180px;
        }
        .header-toggle {
          background: var(--bg-surface-elevated);
          color: var(--text-secondary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 5px 10px;
          font-size: 11px;
          font-weight: 600;
          cursor: pointer;
        }
        .header-toggle.on {
          background: var(--accent-success-bg);
          border-color: var(--accent-success-border);
          color: var(--accent-success);
        }
        .toast {
          position: fixed;
          bottom: 18px;
          right: 18px;
          max-width: 420px;
          padding: 11px 14px;
          border-radius: var(--radius-md);
          font-size: 13px;
          font-weight: 500;
          box-shadow: var(--shadow-md);
          z-index: 60;
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-strong);
          color: var(--text-primary);
        }
        .toast.error {
          background: var(--accent-danger-bg);
          border-color: var(--accent-danger);
          color: var(--accent-danger);
        }
        .toast.success {
          background: var(--accent-success-bg);
          border-color: var(--accent-success);
          color: var(--accent-success);
        }
        .modal-backdrop {
          position: fixed;
          inset: 0;
          background: rgba(0, 0, 0, 0.65);
          display: grid;
          place-items: center;
          z-index: 50;
          padding: 16px;
        }
        .modal {
          width: min(560px, 100%);
          max-height: 90vh;
          overflow-y: auto;
          background: var(--bg-surface);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-lg);
          padding: 20px;
          box-shadow: var(--shadow-md);
        }
        .modal h3 { margin: 0 0 14px 0; font-size: 18px; }
        .field { margin-bottom: 12px; }
        .field label {
          display: block;
          font-size: 12px;
          font-weight: 600;
          color: var(--text-secondary);
          margin-bottom: 5px;
        }
        .field input[type="text"],
        .field input[type="number"],
        .field textarea,
        .field select {
          width: 100%;
          padding: 8px 10px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          font-family: inherit;
          font-size: 13px;
        }
        .field textarea { min-height: 76px; resize: vertical; }
        .chips { display: flex; flex-wrap: wrap; gap: 6px; }
        .chip {
          display: inline-flex;
          align-items: center;
          gap: 6px;
          padding: 5px 9px;
          border-radius: var(--radius-sm);
          border: 1px solid var(--border-strong);
          background: var(--bg-surface-elevated);
          font-size: 12px;
          cursor: pointer;
        }
        .modal-actions {
          display: flex;
          justify-content: flex-end;
          gap: 8px;
          margin-top: 16px;
        }
        .btn-secondary {
          background: var(--bg-surface-elevated);
          color: var(--text-primary);
          border: 1px solid var(--border-strong);
          border-radius: var(--radius-sm);
          padding: 8px 13px;
          font-size: 13px;
          font-weight: 600;
          cursor: pointer;
        }
        .model-row {
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 10px;
          padding: 8px 10px;
          border-radius: var(--radius-sm);
          background: var(--bg-surface-elevated);
          border: 1px solid var(--border-subtle);
          margin-bottom: 6px;
          font-size: 12px;
        }
        .model-id { font-family: var(--font-mono); color: var(--text-muted); font-size: 11px; }
        .hint { font-size: 11px; color: var(--text-muted); margin-top: 4px; }
      </style>
      <header>
        <div class="brand">
          <span class="brand-mark">AI</span>
          <span>Agent Progress Dashboard</span>
        </div>
        <div class="status-bar">
          <span class="mcp-pill">MCP: ${escapeHtml(window.location.origin)}/mcp</span>
          <span class="sse-pill offline" id="sse-pill"><span class="sse-dot"></span><span id="sse-text">Connecting</span></span>
          <button class="header-toggle on" id="approval-mode-toggle" title="Toggle interactive Allow/Deny approvals in this Web UI"></button>
          <button class="header-toggle" id="clear-rules-btn" style="display:none;" title="Revoke all in-memory workspace session allow rules"></button>
          <button class="theme-btn" id="theme-toggle"></button>
        </div>
      </header>
      <div class="workspace">
        <project-sidebar id="sidebar"></project-sidebar>
        <main id="main">
          <div id="approval-banner-root"></div>
          <div id="main-content" style="display:flex; flex-direction:column; gap:14px;"></div>
        </main>
        <activity-feed id="feed"></activity-feed>
      </div>
      <task-detail-drawer id="drawer"></task-detail-drawer>
      <div id="modal-root"></div>
      <div id="toast-root"></div>
    `;

    this.shadowRoot.getElementById('theme-toggle').addEventListener('click', () => this.toggleTheme());
    this.shadowRoot.getElementById('approval-mode-toggle').addEventListener('click', async () => {
      try {
        const next = !this._approvalSettings.interactiveEnabled;
        this._approvalSettings = await api.updateHarnessApprovalSettings(next, this._approvalSettings.csrfToken);
        this.showToast(next ? 'Web UI approvals enabled' : 'Web UI approvals paused — prompts will show in terminal', 'info');
        this.syncHeader();
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });
    this.shadowRoot.getElementById('clear-rules-btn').addEventListener('click', async () => {
      try {
        this._approvalSettings = await api.clearHarnessApprovalRules(this._approvalSettings.csrfToken);
        this.showToast('Cleared all workspace session allow rules', 'info');
        this.syncHeader();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });
    this.syncHeader();
  }

  syncHeader() {
    const pill = this.shadowRoot.getElementById('sse-pill');
    const text = this.shadowRoot.getElementById('sse-text');
    const themeBtn = this.shadowRoot.getElementById('theme-toggle');
    const modeBtn = this.shadowRoot.getElementById('approval-mode-toggle');
    const rulesBtn = this.shadowRoot.getElementById('clear-rules-btn');
    if (pill && text) {
      pill.className = `sse-pill ${this._sseConnected ? 'live' : 'offline'}`;
      text.textContent = this._sseConnected ? 'Live SSE' : 'Reconnecting';
    }
    if (modeBtn) {
      const enabled = Boolean(this._approvalSettings?.interactiveEnabled);
      modeBtn.className = `header-toggle ${enabled ? 'on' : ''}`;
      modeBtn.textContent = enabled ? 'Web approvals: ON' : 'Web approvals: OFF';
    }
    if (rulesBtn) {
      const ruleCount = (this._approvalSettings?.sessionRules || []).length;
      if (ruleCount > 0) {
        rulesBtn.style.display = 'inline-block';
        rulesBtn.textContent = `Clear ${ruleCount} allow rule${ruleCount === 1 ? '' : 's'}`;
      } else {
        rulesBtn.style.display = 'none';
      }
    }
    if (themeBtn) {
      themeBtn.textContent = this._theme === 'dark' ? 'Switch to light' : 'Switch to dark';
    }
  }

  syncViews() {
    this.syncHeader();
    const sidebar = this.shadowRoot.getElementById('sidebar');
    if (sidebar) {
      sidebar.data = { projects: this._projects, selectedProjectId: this._selectedProjectId };
    }
    const feed = this.shadowRoot.getElementById('feed');
    if (feed) {
      feed.items = this._activity;
    }
    this.syncApprovalBanner();
    this.syncMain();
    this.syncDrawer();
    this.syncDocumentTitle();
    this.syncApprovalTicker();
  }

  syncApprovalBanner() {
    const root = this.shadowRoot.getElementById('approval-banner-root');
    if (!root) {
      return;
    }
    const signature = JSON.stringify((this._harnessApprovals || []).map((item) => [
      item.toolCallId,
      item.interactive,
      item.toolName,
      item.target
    ]));
    if (signature === this._approvalBannerSignature) {
      return;
    }
    this._approvalBannerSignature = signature;
    root.innerHTML = '';
    const banner = this._buildHarnessApprovalBanner();
    if (banner) {
      root.appendChild(banner);
    }
  }

  syncDocumentTitle() {
    const pendingApprovals = this._harnessApprovals.length;
    const waitingTasks = this._projects.reduce((sum, p) => sum + (p.awaitingUserInputCount || 0), 0);
    if (pendingApprovals > 0) {
      document.title = `(!) Approve ${pendingApprovals} action${pendingApprovals === 1 ? '' : 's'} — ${BASE_DOCUMENT_TITLE}`;
    } else if (waitingTasks > 0) {
      document.title = `(!) ${waitingTasks} waiting on you — ${BASE_DOCUMENT_TITLE}`;
    } else {
      document.title = BASE_DOCUMENT_TITLE;
    }
  }

  syncApprovalTicker() {
    clearInterval(this._approvalTicker);
    if (this._harnessApprovals.length > 0) {
      this._approvalTicker = setInterval(() => {
        const els = this.shadowRoot.querySelectorAll('[data-approval-started]');
        const nowMs = Date.now();
        els.forEach((el) => {
          const startedMs = Date.parse(el.dataset.approvalStarted);
          if (!Number.isNaN(startedMs)) {
            el.textContent = formatDuration(Math.max(0, Math.floor((nowMs - startedMs) / 1000)));
          }
        });
      }, 1000);
    }
  }

  _buildHarnessApprovalBanner() {
    if (!this._harnessApprovals || this._harnessApprovals.length === 0) {
      return null;
    }
    const banner = document.createElement('div');
    banner.className = 'harness-approval-banner';
    const nowMs = Date.now();
    const hasInteractive = this._harnessApprovals.some((item) => item.interactive);
    const rowsHtml = this._harnessApprovals.map((item) => {
      const startedMs = Date.parse(item.startedAt);
      const elapsedSec = Number.isNaN(startedMs) ? 0 : Math.max(0, Math.floor((nowMs - startedMs) / 1000));
      const isFileEdit = ['edit_file', 'write_file', 'write_to_file', 'replace_file_content', 'multi_replace_file_content'].includes(item.toolName);
      const isQuestion = item.toolName === 'ask_question';
      const label = isQuestion
        ? 'Question awaiting your answer in terminal'
        : !item.interactive
          ? 'Timed out or deferred — approve in terminal'
          : isFileEdit
            ? 'File edit awaiting approval'
            : 'Command / tool awaiting approval';
      const workspaceName = item.workspacePath ? item.workspacePath.split('/').filter(Boolean).pop() : '';
      const actionsHtml = item.interactive
        ? `<div class="harness-actions">
             <button class="approval-btn allow" data-decide-id="${escapeHtml(item.toolCallId)}" data-decision="ALLOW" data-allow-ws="false">Allow once</button>
             ${workspaceName ? `<button class="approval-btn allow-ws" data-decide-id="${escapeHtml(item.toolCallId)}" data-decision="ALLOW" data-allow-ws="true" title="Allow all ${escapeHtml(item.toolName)} calls in ${escapeHtml(item.workspacePath)} for this dashboard session">Allow ${escapeHtml(item.toolName)} in ${escapeHtml(workspaceName)}</button>` : ''}
             <input type="text" class="deny-reason-input" data-deny-reason="${escapeHtml(item.toolCallId)}" placeholder="Optional deny reason">
             <button class="approval-btn deny" data-decide-id="${escapeHtml(item.toolCallId)}" data-decision="DENY" data-allow-ws="false">Deny</button>
             <button class="approval-btn" data-decide-id="${escapeHtml(item.toolCallId)}" data-decision="ASK" data-allow-ws="false" title="Hand off to Antigravity terminal prompt">Terminal</button>
           </div>`
        : `<button class="attention-btn" data-dismiss-approval="${escapeHtml(item.toolCallId)}">Dismiss</button>`;
      return `
        <div class="harness-approval-row">
          <div class="harness-approval-meta">
            <span class="harness-tool-pill">${escapeHtml(item.toolName)}</span>
            <span class="harness-target">${escapeHtml(item.target || label)}</span>
            <span class="harness-sub">${escapeHtml(label)}${workspaceName ? ` · ${escapeHtml(workspaceName)}` : ''}${item.modelName ? ` · ${escapeHtml(item.modelName)}` : ''} · <span data-approval-started="${escapeHtml(item.startedAt)}">${escapeHtml(formatDuration(elapsedSec))}</span></span>
          </div>
          ${actionsHtml}
        </div>
      `;
    }).join('');
    banner.innerHTML = `
      <div class="harness-approval-head">
        <span class="pulse-dot"></span>
        <span>${hasInteractive ? `Approval needed in Antigravity (${this._harnessApprovals.length}) &mdash; approve or deny right here` : `Action needed in Antigravity (${this._harnessApprovals.length}) &mdash; approve or deny in your terminal`}</span>
      </div>
      ${rowsHtml}
    `;
    banner.querySelectorAll('[data-decide-id]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        const id = btn.dataset.decideId;
        const decision = btn.dataset.decision;
        const allowForWorkspace = btn.dataset.allowWs === 'true';
        const reasonInput = banner.querySelector(`[data-deny-reason="${CSS.escape(id)}"]`);
        const reason = reasonInput ? reasonInput.value.trim() : '';
        try {
          const result = await api.decideHarnessApproval(id, { decision, reason, allowForWorkspace }, this._approvalSettings.csrfToken);
          if (result && result.cleared === 0) {
            this.showToast('Hook already timed out or disconnected — approve in your terminal', 'info');
          } else {
            const toastLabel = decision === 'ALLOW'
              ? (allowForWorkspace ? 'Allowed and added session rule' : 'Approved tool call')
              : decision === 'DENY'
                ? 'Denied tool call'
                : 'Deferred to terminal prompt';
            this.showToast(toastLabel, decision === 'DENY' ? 'info' : 'success');
          }
          await this.refreshActiveState();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
    });
    banner.querySelectorAll('[data-dismiss-approval]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        try {
          await api.dismissHarnessApproval(btn.dataset.dismissApproval, this._approvalSettings.csrfToken);
          await this.refreshActiveState();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
    });
    return banner;
  }

  syncMain() {
    const main = this.shadowRoot.getElementById('main-content');
    if (!main) {
      return;
    }
    if (!this._snapshot) {
      main.innerHTML = `
        <div class="empty-state">
          <h2>Welcome to your local AI dashboard</h2>
          <p>Create a project to select your Orchestrator, Coder, and Reviewer models, configure priority levels, and connect MCP agents.</p>
          <button class="btn-primary" id="empty-new-project">Create first project</button>
        </div>
      `;
      main.querySelector('#empty-new-project')?.addEventListener('click', () => this.openModal('new-project'));
      return;
    }

    main.innerHTML = '';
    const blueprintHeader = document.createElement('blueprint-header');
    blueprintHeader.data = { snapshot: this._snapshot, blueprints: this._blueprints };
    main.appendChild(blueprintHeader);

    const teamPanel = document.createElement('team-config-panel');
    teamPanel.data = {
      models: this._models,
      team: this._snapshot.effectiveTeam,
      scope: this._snapshot.effectiveTeam.blueprintOverrideApplied ? 'BLUEPRINT' : 'PROJECT'
    };
    main.appendChild(teamPanel);

    const telemetryPanel = document.createElement('model-telemetry-panel');
    telemetryPanel.data = this._telemetry;
    main.appendChild(telemetryPanel);

    const attention = this._snapshot.attention;
    if (attention && attention.needsHumanCount > 0) {
      const allTasks = (this._snapshot.tiers || []).flatMap((tier) => tier.tasks);
      const taskById = new Map(allTasks.map((t) => [t.id, t]));
      const bar = document.createElement('div');
      bar.className = 'attention-bar';
      const buttons = [];
      if (attention.awaitingBlueprintApproval) {
        buttons.push(`<button class="attention-btn" data-approve-now="true">Approve draft blueprint</button>`);
      }
      for (const id of (attention.awaitingUserInputTaskIds || [])) {
        const task = taskById.get(id);
        if (task) buttons.push(`<button class="attention-btn input-needed" data-jump-task="${escapeHtml(id)}">Waiting on you: ${escapeHtml(task.title)}</button>`);
      }
      for (const id of attention.manualBlockedTaskIds) {
        const task = taskById.get(id);
        if (task) buttons.push(`<button class="attention-btn" data-jump-task="${escapeHtml(id)}">Blocked: ${escapeHtml(task.title)}</button>`);
      }
      for (const id of attention.staleTaskIds) {
        const task = taskById.get(id);
        if (task) buttons.push(`<button class="attention-btn" data-jump-task="${escapeHtml(id)}">Stale: ${escapeHtml(task.title)}</button>`);
      }
      for (const id of attention.reviewLoopTaskIds) {
        const task = taskById.get(id);
        if (task) buttons.push(`<button class="attention-btn" data-jump-task="${escapeHtml(id)}">Review loop: ${escapeHtml(task.title)}</button>`);
      }
      bar.innerHTML = `<span class="attention-title">Needs human attention (${attention.needsHumanCount})</span>${buttons.join('')}`;
      bar.querySelector('[data-approve-now]')?.addEventListener('click', () => {
        this.shadowRoot.dispatchEvent(new CustomEvent('approve-blueprint', { detail: { blueprintId: this._snapshot.blueprint.id } }));
      });
      bar.querySelectorAll('[data-jump-task]').forEach((btn) => {
        btn.addEventListener('click', async () => {
          const task = taskById.get(btn.dataset.jumpTask);
          if (task) {
            this._selectedTask = task;
            this._selectedTaskEvents = await api.getTaskEvents(task.id);
            this.syncDrawer();
          }
        });
      });
      main.appendChild(bar);
    }

    const lanes = document.createElement('div');
    lanes.className = 'lanes';
    const healthMap = attention?.taskHealth || {};
    for (const tier of this._snapshot.tiers) {
      const lane = document.createElement('priority-lane');
      lane.data = { tier, taskHealth: healthMap };
      lanes.appendChild(lane);
    }
    main.appendChild(lanes);
  }

  syncDrawer() {
    const drawer = this.shadowRoot.getElementById('drawer');
    if (drawer) {
      const healthMap = this._snapshot?.attention?.taskHealth || {};
      drawer.data = {
        task: this._selectedTask,
        events: this._selectedTaskEvents,
        priorityLevels: this._snapshot?.blueprint?.priorityLevels ?? 3,
        health: this._selectedTask ? (healthMap[this._selectedTask.id] || null) : null
      };
    }
  }

  syncToast() {
    const root = this.shadowRoot.getElementById('toast-root');
    if (!root) {
      return;
    }
    if (!this._toast) {
      root.innerHTML = '';
      return;
    }
    root.innerHTML = `<div class="toast ${escapeHtml(this._toast.level)}">${escapeHtml(this._toast.message)}</div>`;
  }

  openModal(kind, payload = null) {
    this._modal = { kind, payload };
    this.renderModal();
  }

  closeModal() {
    this._modal = null;
    const root = this.shadowRoot.getElementById('modal-root');
    if (root) {
      root.innerHTML = '';
    }
  }

  renderModal() {
    const root = this.shadowRoot.getElementById('modal-root');
    if (!root || !this._modal) {
      return;
    }
    const enabledModels = this._models.filter((m) => m.enabled);
    const { kind, payload } = this._modal;

    if (kind === 'new-project') {
      const firstId = enabledModels[0]?.id || '';
      const secondId = enabledModels[1]?.id || firstId;
      const thirdId = enabledModels[2]?.id || firstId;
      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>Create project</h3>
            <form id="modal-form">
              <div class="field">
                <label>Project name</label>
                <input type="text" name="name" required placeholder="e.g. Payments service">
              </div>
              <div class="field">
                <label>Description</label>
                <textarea name="description" placeholder="High-level goal of this project"></textarea>
              </div>
              <div class="field">
                <label>Default blueprint title</label>
                <input type="text" name="initialBlueprintTitle" value="Primary blueprint">
              </div>
              <div class="field">
                <label>Blueprint summary</label>
                <textarea name="initialBlueprintSummary" placeholder="Architecture notes, milestones, and deliverables"></textarea>
              </div>
              <div class="field">
                <label>Priority levels (1&ndash;10, default 3: P0, P1, P2)</label>
                <input type="number" name="priorityLevels" min="1" max="10" value="3" required>
              </div>
              <div class="field">
                <label class="chip" style="width:fit-content;">
                  <input type="checkbox" name="startImmediately">
                  Start blueprint immediately as ACTIVE (skip DRAFT human approval)
                </label>
              </div>
              <div class="field">
                <label>Orchestrator model (select 1)</label>
                <select name="orchestratorModelId" required>
                  ${enabledModels.map((m) => `<option value="${escapeHtml(m.id)}" ${m.id === firstId ? 'selected' : ''}>${escapeHtml(m.displayName)} (${escapeHtml(m.provider)})</option>`).join('')}
                </select>
              </div>
              <div class="field">
                <label>Coder models (select 1 or more)</label>
                <div class="chips">
                  ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="coderModelIds" value="${escapeHtml(m.id)}" ${m.id === secondId ? 'checked' : ''}> ${escapeHtml(m.displayName)}</label>`).join('')}
                </div>
              </div>
              <div class="field">
                <label>Reviewer models (select 1 or more)</label>
                <div class="chips">
                  ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="reviewerModelIds" value="${escapeHtml(m.id)}" ${m.id === thirdId ? 'checked' : ''}> ${escapeHtml(m.displayName)}</label>`).join('')}
                </div>
              </div>
              <div class="modal-actions">
                <button type="button" class="btn-secondary" id="cancel-modal">Cancel</button>
                <button type="submit" class="btn-primary">Create project</button>
              </div>
            </form>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      root.querySelector('#modal-form').addEventListener('submit', async (e) => {
        e.preventDefault();
        const form = e.target;
        try {
          const created = await api.createProject({
            name: form.name.value,
            description: form.description.value,
            initialBlueprintTitle: form.initialBlueprintTitle.value,
            initialBlueprintSummary: form.initialBlueprintSummary.value,
            priorityLevels: Number(form.priorityLevels.value),
            startImmediately: form.startImmediately.checked,
            orchestratorModelId: form.orchestratorModelId.value,
            coderModelIds: [...form.querySelectorAll('input[name="coderModelIds"]:checked')].map((el) => el.value),
            reviewerModelIds: [...form.querySelectorAll('input[name="reviewerModelIds"]:checked')].map((el) => el.value)
          });
          this._selectedProjectId = created.project.id;
          this._selectedBlueprintId = created.defaultBlueprint.id;
          this.closeModal();
          this.showToast(`Created project '${created.project.name}'`, 'success');
          await this.refreshActiveState();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
      return;
    }

    if (kind === 'new-blueprint' || kind === 'edit-blueprint') {
      const isEdit = kind === 'edit-blueprint';
      const blueprint = isEdit ? payload : null;
      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>${isEdit ? 'Blueprint settings' : 'Add blueprint'}</h3>
            <form id="modal-form">
              <div class="field">
                <label>Blueprint title</label>
                <input type="text" name="title" required value="${escapeHtml(blueprint?.title || '')}" placeholder="e.g. Phase 2: Hardening">
              </div>
              <div class="field">
                <label>Blueprint summary</label>
                <textarea name="summaryMarkdown">${escapeHtml(blueprint?.summaryMarkdown || '')}</textarea>
              </div>
              <div class="field">
                <label>Priority levels (1&ndash;10, default 3)</label>
                <input type="number" name="priorityLevels" min="1" max="10" value="${blueprint?.priorityLevels ?? 3}" required>
                <div class="hint">Tiers are numbered P0 (highest) through P(N-1).</div>
              </div>
              ${!isEdit ? `
              <div class="field">
                <label class="chip" style="width:fit-content;">
                  <input type="checkbox" name="startImmediately">
                  Start blueprint immediately as ACTIVE (skip DRAFT human approval)
                </label>
              </div>` : ''}
              <div class="modal-actions">
                <button type="button" class="btn-secondary" id="cancel-modal">Cancel</button>
                <button type="submit" class="btn-primary">${isEdit ? 'Save changes' : 'Create blueprint'}</button>
              </div>
            </form>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      root.querySelector('#modal-form').addEventListener('submit', async (e) => {
        e.preventDefault();
        const form = e.target;
        try {
          if (isEdit) {
            await api.updateBlueprint(blueprint.id, {
              title: form.title.value,
              summaryMarkdown: form.summaryMarkdown.value,
              priorityLevels: Number(form.priorityLevels.value)
            });
            this.showToast('Updated blueprint', 'success');
          } else {
            const created = await api.createBlueprint(this._selectedProjectId, {
              title: form.title.value,
              summaryMarkdown: form.summaryMarkdown.value,
              priorityLevels: Number(form.priorityLevels.value),
              startImmediately: form.startImmediately.checked
            });
            this._selectedBlueprintId = created.id;
            this.showToast(`Created blueprint '${created.title}'`, 'success');
          }
          this.closeModal();
          await this.refreshActiveState();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
      return;
    }

    if (kind === 'new-task') {
      const levels = this._snapshot?.blueprint?.priorityLevels ?? 3;
      const defaultPriority = payload?.priority || 'P0';
      const options = Array.from({ length: levels }, (_, i) => `P${i}`);
      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>Add task</h3>
            <form id="modal-form">
              <div class="field">
                <label>Task title</label>
                <input type="text" name="title" required placeholder="e.g. Implement rate limiter">
              </div>
              <div class="field">
                <label>Description</label>
                <textarea name="description" placeholder="Acceptance criteria and implementation notes"></textarea>
              </div>
              <div class="field">
                <label>Priority tier</label>
                <select name="priority">
                  ${options.map((p) => `<option value="${p}" ${p === defaultPriority ? 'selected' : ''}>${p}</option>`).join('')}
                </select>
                <div class="hint">Adding a higher-priority task automatically moves running lower-priority tasks to BLOCKED until this tier is approved.</div>
              </div>
              <div class="modal-actions">
                <button type="button" class="btn-secondary" id="cancel-modal">Cancel</button>
                <button type="submit" class="btn-primary">Add task</button>
              </div>
            </form>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      root.querySelector('#modal-form').addEventListener('submit', async (e) => {
        e.preventDefault();
        const form = e.target;
        try {
          const result = await api.createTask(this._selectedBlueprintId, {
            title: form.title.value,
            description: form.description.value,
            priority: form.priority.value
          });
          const preemptMsg = result.preemptedTasks.length > 0
            ? ` (preempted ${result.preemptedTasks.length} lower-priority task(s) to BLOCKED)`
            : '';
          this.closeModal();
          this.showToast(`Created ${result.task.priority.label || form.priority.value} task${preemptMsg}`, 'success');
          await this.refreshActiveState();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
      return;
    }

    if (kind === 'brief-fallback') {
      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>Orchestrator brief</h3>
            <div class="field">
              <textarea readonly style="min-height:260px; font-family:var(--font-mono); font-size:12px;">${escapeHtml(payload)}</textarea>
            </div>
            <div class="modal-actions">
              <button type="button" class="btn-primary" id="cancel-modal">Close</button>
            </div>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      return;
    }

    if (kind === 'models') {
      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>Model catalog</h3>
            <div id="model-list">
              ${this._models.map((m) => `
                <div class="model-row">
                  <div>
                    <strong>${escapeHtml(m.displayName)}</strong> (${escapeHtml(m.provider)})
                    <div class="model-id">${escapeHtml(m.id)}</div>
                  </div>
                  <button type="button" class="btn-secondary toggle-model" data-id="${escapeHtml(m.id)}" data-enabled="${m.enabled}">
                    ${m.enabled ? 'Disable' : 'Enable'}
                  </button>
                </div>
              `).join('')}
            </div>
            <form id="add-model-form" style="margin-top:16px; padding-top:14px; border-top:1px solid var(--border-subtle);">
              <div class="field">
                <label>Register new model ID</label>
                <input type="text" name="id" required placeholder="e.g. deepseek-r1-local">
              </div>
              <div class="field">
                <label>Display name</label>
                <input type="text" name="displayName" required placeholder="e.g. DeepSeek R1 (Local)">
              </div>
              <div class="field">
                <label>Provider</label>
                <input type="text" name="provider" required placeholder="e.g. Ollama, Anthropic, Google, OpenAI">
              </div>
              <div class="modal-actions">
                <button type="button" class="btn-secondary" id="cancel-modal">Close</button>
                <button type="submit" class="btn-primary">Register model</button>
              </div>
            </form>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      root.querySelectorAll('.toggle-model').forEach((btn) => {
        btn.addEventListener('click', async () => {
          const nextEnabled = btn.dataset.enabled !== 'true';
          try {
            await api.updateModel(btn.dataset.id, { enabled: nextEnabled });
            this._models = await api.listModels(true);
            this.renderModal();
            this.syncMain();
          } catch (err) {
            this.showToast(err.message, 'error');
          }
        });
      });
      root.querySelector('#add-model-form').addEventListener('submit', async (e) => {
        e.preventDefault();
        const form = e.target;
        try {
          await api.registerModel({
            id: form.id.value,
            displayName: form.displayName.value,
            provider: form.provider.value
          });
          this._models = await api.listModels(true);
          this.showToast(`Registered model '${form.id.value}'`, 'success');
          this.renderModal();
          this.syncMain();
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
    }
  }

  _wireModalClose(root) {
    root.querySelector('#cancel-modal')?.addEventListener('click', () => this.closeModal());
    root.querySelector('#backdrop')?.addEventListener('click', (e) => {
      if (e.target.id === 'backdrop') {
        this.closeModal();
      }
    });
  }
}

customElements.define('dashboard-app', DashboardApp);
