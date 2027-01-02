import './message-inbox.js';
import { api } from '../api-client.js';
import { buildOrchestratorBrief, modelLabel } from '../orchestrator-brief.js';
import { DashboardEventClient } from '../event-store.js';
import { escapeHtml, formatDuration } from '../utils.js';

const THEME_STORAGE_KEY = 'ai-dashboard-theme';
const LAST_PROJECT_STORAGE_KEY = 'ai-dashboard-last-project';
const LAST_BLUEPRINTS_STORAGE_KEY = 'ai-dashboard-last-blueprints';
const BASE_DOCUMENT_TITLE = 'AI Agent Progress Dashboard';
const SSE_REFRESH_DEBOUNCE_MS = 150;

/**
 * Top-level shell managing state, dark-mode default theme, live SSE updates, URL/localStorage persistence,
 * multi-blueprint navigation, modals, and in-place dashboard rendering.
 */
class DashboardApp extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._models = [];
    this._projects = [];
    this._blueprintSummaries = [];
    this._selectedProjectId = null;
    this._selectedBlueprintId = null;
    this._lastBlueprintByProject = this._loadLastBlueprintMap();
    this._snapshot = null;
    this._blueprintTeamDetails = null;
    this._telemetry = [];
    this._telemetryScope = 'BLUEPRINT';
    this._activityScope = 'ALL';
    this._showArchived = false;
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
    this._requestSeq = 0;
    this._telemetrySeq = 0;
    this._activitySeq = 0;
    this._pendingProjectId = null;
    this._pendingBlueprintId = null;
    this._refreshTimer = null;
    this._theme = this._safeGetStorage(THEME_STORAGE_KEY) || 'dark';
    this._eventClient = new DashboardEventClient();
    this._onPopState = () => this._handlePopState();
  }

  connectedCallback() {
    document.documentElement.dataset.theme = this._theme;
    this.renderShell();
    this._bindEvents();
    window.addEventListener('popstate', this._onPopState);
    this._eventClient.connect();
    this.loadInitialData();
  }

  disconnectedCallback() {
    window.removeEventListener('popstate', this._onPopState);
    this._eventClient.disconnect();
    clearInterval(this._approvalTicker);
    clearTimeout(this._refreshTimer);
    clearTimeout(this._toastTimer);
  }

  _safeGetStorage(key) {
    try {
      return localStorage.getItem(key);
    } catch {
      return null;
    }
  }

  _safeSetStorage(key, value) {
    try {
      if (value === null || value === undefined) {
        localStorage.removeItem(key);
      } else {
        localStorage.setItem(key, value);
      }
    } catch {
      // Ignore storage errors in restricted environments.
    }
  }

  _loadLastBlueprintMap() {
    const raw = this._safeGetStorage(LAST_BLUEPRINTS_STORAGE_KEY);
    if (!raw) {
      return {};
    }
    try {
      const parsed = JSON.parse(raw);
      return parsed && typeof parsed === 'object' ? parsed : {};
    } catch {
      return {};
    }
  }

  _readUrlSelection() {
    const params = new URLSearchParams(window.location.search);
    return {
      projectId: params.get('project') || null,
      blueprintId: params.get('blueprint') || null
    };
  }

  _rememberSelection(projectId, blueprintId) {
    if (projectId) {
      this._safeSetStorage(LAST_PROJECT_STORAGE_KEY, projectId);
      if (blueprintId) {
        this._lastBlueprintByProject[projectId] = blueprintId;
        this._safeSetStorage(LAST_BLUEPRINTS_STORAGE_KEY, JSON.stringify(this._lastBlueprintByProject));
      }
    }
    const url = new URL(window.location.href);
    if (projectId) {
      url.searchParams.set('project', projectId);
    } else {
      url.searchParams.delete('project');
    }
    if (blueprintId) {
      url.searchParams.set('blueprint', blueprintId);
    } else {
      url.searchParams.delete('blueprint');
    }
    const nextSearch = url.searchParams.toString();
    const currentSearch = window.location.search.replace(/^\?/, '');
    if (nextSearch !== currentSearch) {
      const nextUrl = `${url.pathname}${nextSearch ? `?${nextSearch}` : ''}${url.hash}`;
      window.history.replaceState(null, '', nextUrl);
    }
  }

  _resolveBlueprintId(projectId, summaries, preferredBlueprintId = null) {
    if (!summaries || summaries.length === 0) {
      return null;
    }
    const hasId = (id) => Boolean(id) && summaries.some((bs) => bs.blueprint.id === id);
    if (hasId(preferredBlueprintId)) {
      return preferredBlueprintId;
    }
    const remembered = this._lastBlueprintByProject[projectId];
    if (remembered && summaries.some((bs) => bs.blueprint.id === remembered && bs.blueprint.status !== 'ARCHIVED')) {
      return remembered;
    }
    const nonArchivedDefault = summaries.find((bs) => bs.blueprint.defaultBlueprint && bs.blueprint.status !== 'ARCHIVED');
    if (nonArchivedDefault) {
      return nonArchivedDefault.blueprint.id;
    }
    const statusPriority = ['ACTIVE', 'DRAFT', 'PAUSED'];
    for (const status of statusPriority) {
      const match = summaries.find((bs) => bs.blueprint.status === status);
      if (match) {
        return match.blueprint.id;
      }
    }
    const firstNonArchived = summaries.find((bs) => bs.blueprint.status !== 'ARCHIVED');
    if (firstNonArchived) {
      return firstNonArchived.blueprint.id;
    }
    return summaries[0].blueprint.id;
  }

  _formatTaskEvents(events) {
    return (events || []).map((ev) => ({
      type: ev.eventType,
      summary: `${ev.agentRole}${ev.modelId ? ` (${ev.modelId})` : ''}: ${ev.message}`,
      timestamp: ev.createdAt,
      kind: this._classifyEvent(ev.eventType)
    }));
  }

  async _fetchScopedActivity(projectId, blueprintId) {
    if (this._activityScope === 'BLUEPRINT' && blueprintId) {
      return this._formatTaskEvents(await api.getActivity({ limit: 40, blueprintId }));
    }
    if (this._activityScope === 'PROJECT' && projectId) {
      return this._formatTaskEvents(await api.getActivity({ limit: 40, projectId }));
    }
    return this._formatTaskEvents(await api.getActivity({ limit: 40 }));
  }

  async _fetchScopedTelemetry(projectId, blueprintId) {
    if (!projectId) {
      return [];
    }
    if (this._telemetryScope === 'BLUEPRINT' && blueprintId) {
      return api.getBlueprintTelemetry(blueprintId);
    }
    return api.getProjectTelemetry(projectId);
  }

  async _loadProjectAndBlueprint(projectId, preferredBlueprintId, seq, { reloadActivity = false } = {}) {
    const summaries = await api.listBlueprintSummaries(projectId);
    if (seq !== this._requestSeq) {
      return false;
    }
    const resolvedBlueprintId = this._resolveBlueprintId(projectId, summaries, preferredBlueprintId);
    const telSeq = ++this._telemetrySeq;
    const actSeq = reloadActivity ? ++this._activitySeq : null;
    const [snapshot, teamDetails, telemetry, activity] = await Promise.all([
      resolvedBlueprintId ? api.getBlueprintSnapshot(resolvedBlueprintId) : Promise.resolve(null),
      resolvedBlueprintId ? api.getBlueprintTeam(resolvedBlueprintId) : Promise.resolve(null),
      this._fetchScopedTelemetry(projectId, resolvedBlueprintId),
      reloadActivity ? this._fetchScopedActivity(projectId, resolvedBlueprintId) : Promise.resolve(null)
    ]);
    if (seq !== this._requestSeq) {
      return false;
    }
    this._selectedProjectId = projectId;
    this._selectedBlueprintId = resolvedBlueprintId;
    this._blueprintSummaries = summaries;
    this._snapshot = snapshot;
    this._blueprintTeamDetails = teamDetails;
    if (telSeq === this._telemetrySeq) {
      this._telemetry = telemetry || [];
    }
    if (activity !== null && actSeq === this._activitySeq) {
      this._activity = activity;
    }
    this._rememberSelection(projectId, resolvedBlueprintId);
    return true;
  }

  async loadInitialData() {
    const seq = ++this._requestSeq;
    try {
      const [models, projects, harnessApprovals, approvalSettings] = await Promise.all([
        api.listModels(true),
        api.listProjects(),
        api.listHarnessApprovals(),
        api.getHarnessApprovalSettings()
      ]);
      if (seq !== this._requestSeq) {
        return;
      }
      this._models = models;
      this._projects = projects;
      this._harnessApprovals = harnessApprovals || [];
      this._approvalSettings = approvalSettings || this._approvalSettings;

      const urlSel = this._readUrlSelection();
      const storedProjectId = this._safeGetStorage(LAST_PROJECT_STORAGE_KEY);
      let initialProjectId = null;
      let preferredBlueprintId = urlSel.blueprintId;

      if (urlSel.projectId && projects.some((p) => p.project.id === urlSel.projectId)) {
        initialProjectId = urlSel.projectId;
      } else if (urlSel.blueprintId) {
        const owner = projects.find((p) => (p.blueprints || []).some((bs) => bs.blueprint.id === urlSel.blueprintId));
        if (owner) {
          initialProjectId = owner.project.id;
        }
      }
      if (!initialProjectId && storedProjectId && projects.some((p) => p.project.id === storedProjectId)) {
        initialProjectId = storedProjectId;
      }
      if (!initialProjectId && projects.length > 0) {
        initialProjectId = projects[0].project.id;
      }

      if (initialProjectId) {
        const applied = await this._loadProjectAndBlueprint(initialProjectId, preferredBlueprintId, seq, { reloadActivity: true });
        if (!applied) {
          return;
        }
      } else {
        this._selectedProjectId = null;
        this._selectedBlueprintId = null;
        this._blueprintSummaries = [];
        this._snapshot = null;
        this._blueprintTeamDetails = null;
        this._telemetry = [];
        this._activity = await this._fetchScopedActivity(null, null);
        if (seq !== this._requestSeq) {
          return;
        }
        this._rememberSelection(null, null);
      }
      this.syncViews();
    } catch (err) {
      this.showToast(err.message, 'error');
    }
  }

  _cancelScheduledRefresh() {
    clearTimeout(this._refreshTimer);
    this._refreshTimer = null;
  }

  _scheduleRefresh() {
    clearTimeout(this._refreshTimer);
    this._refreshTimer = setTimeout(() => {
      this._refreshTimer = null;
      this.refreshActiveState();
    }, SSE_REFRESH_DEBOUNCE_MS);
  }

  async refreshActiveState(preferredBlueprintId = null, { reloadActivity = false } = {}) {
    this._cancelScheduledRefresh();
    const seq = ++this._requestSeq;
    const requestedProjectId = this._pendingProjectId || this._selectedProjectId;
    const requestedBlueprintId = preferredBlueprintId
      || this._pendingBlueprintId
      || (requestedProjectId === this._selectedProjectId ? this._selectedBlueprintId : null);
    try {
      const [models, projects, harnessApprovals, approvalSettings] = await Promise.all([
        api.listModels(true),
        api.listProjects(),
        api.listHarnessApprovals(),
        api.getHarnessApprovalSettings()
      ]);
      if (seq !== this._requestSeq) {
        return;
      }
      this._models = models;
      this._projects = projects;
      this._harnessApprovals = harnessApprovals || [];
      this._approvalSettings = approvalSettings || this._approvalSettings;

      let targetProjectId = requestedProjectId;
      if (!targetProjectId || !projects.some((p) => p.project.id === targetProjectId)) {
        targetProjectId = projects.length > 0 ? projects[0].project.id : null;
      }

      if (targetProjectId) {
        const keepBpId = targetProjectId === requestedProjectId ? requestedBlueprintId : null;
        const applied = await this._loadProjectAndBlueprint(targetProjectId, keepBpId, seq, { reloadActivity });
        if (!applied) {
          return;
        }
      } else {
        this._selectedProjectId = null;
        this._selectedBlueprintId = null;
        this._blueprintSummaries = [];
        this._snapshot = null;
        this._blueprintTeamDetails = null;
        this._telemetry = [];
        this._rememberSelection(null, null);
      }

      if (this._selectedTask) {
        const allTasks = (this._snapshot?.tiers || []).flatMap((tier) => tier.tasks);
        const refreshedTask = allTasks.find((t) => t.id === this._selectedTask.id);
        if (refreshedTask) {
          const events = await api.getTaskEvents(refreshedTask.id);
          if (seq !== this._requestSeq) {
            return;
          }
          this._selectedTask = refreshedTask;
          this._selectedTaskEvents = events;
        } else {
          this._selectedTask = null;
          this._selectedTaskEvents = [];
        }
      }
      this._pendingProjectId = null;
      this._pendingBlueprintId = null;
      this.syncViews();
    } catch (err) {
      if (seq === this._requestSeq) {
        this._pendingProjectId = null;
        this._pendingBlueprintId = null;
      }
      this.showToast(err.message, 'error');
    }
  }

  async _selectProjectAndBlueprint(projectId, blueprintId = null) {
    this._cancelScheduledRefresh();
    const seq = ++this._requestSeq;
    this._pendingProjectId = projectId;
    this._pendingBlueprintId = blueprintId;
    try {
      this._selectedTask = null;
      this._selectedTaskEvents = [];
      const applied = await this._loadProjectAndBlueprint(projectId, blueprintId, seq, {
        reloadActivity: this._activityScope !== 'ALL'
      });
      if (!applied) {
        return;
      }
      this._pendingProjectId = null;
      this._pendingBlueprintId = null;
      this.syncViews();
    } catch (err) {
      if (seq === this._requestSeq) {
        this._pendingProjectId = null;
        this._pendingBlueprintId = null;
      }
      this.showToast(err.message, 'error');
    }
  }

  async _selectBlueprintInCurrentProject(blueprintId) {
    const activeProjectId = this._pendingProjectId || this._selectedProjectId;
    if (!activeProjectId || !blueprintId) {
      return;
    }
    this._cancelScheduledRefresh();
    const seq = ++this._requestSeq;
    this._pendingProjectId = activeProjectId;
    this._pendingBlueprintId = blueprintId;
    const reloadTelemetry = this._telemetryScope === 'BLUEPRINT';
    const reloadActivity = this._activityScope === 'BLUEPRINT';
    const telSeq = reloadTelemetry ? ++this._telemetrySeq : null;
    const actSeq = reloadActivity ? ++this._activitySeq : null;
    try {
      this._selectedTask = null;
      this._selectedTaskEvents = [];
      const [snapshot, teamDetails, telemetry, activity] = await Promise.all([
        api.getBlueprintSnapshot(blueprintId),
        api.getBlueprintTeam(blueprintId),
        reloadTelemetry
          ? api.getBlueprintTelemetry(blueprintId)
          : Promise.resolve(null),
        reloadActivity
          ? this._fetchScopedActivity(activeProjectId, blueprintId)
          : Promise.resolve(null)
      ]);
      if (seq !== this._requestSeq) {
        return;
      }
      this._selectedProjectId = activeProjectId;
      this._selectedBlueprintId = blueprintId;
      this._snapshot = snapshot;
      this._blueprintTeamDetails = teamDetails;
      if (reloadTelemetry && telSeq === this._telemetrySeq) {
        this._telemetry = telemetry || [];
      }
      if (reloadActivity && actSeq === this._activitySeq && activity !== null) {
        this._activity = activity;
      }
      this._pendingProjectId = null;
      this._pendingBlueprintId = null;
      this._rememberSelection(activeProjectId, blueprintId);
      this.syncViews();
    } catch (err) {
      if (seq === this._requestSeq) {
        this._pendingProjectId = null;
        this._pendingBlueprintId = null;
      }
      this.showToast(err.message, 'error');
    }
  }

  async _handlePopState() {
    const urlSel = this._readUrlSelection();
    if (!urlSel.projectId) {
      return;
    }
    if (urlSel.projectId !== this._selectedProjectId) {
      await this._selectProjectAndBlueprint(urlSel.projectId, urlSel.blueprintId);
    } else if (urlSel.blueprintId && urlSel.blueprintId !== this._selectedBlueprintId) {
      await this._selectBlueprintInCurrentProject(urlSel.blueprintId);
    }
  }

  _eventMatchesActivityScope(ev) {
    if (this._activityScope === 'ALL') {
      return true;
    }
    if (this._activityScope === 'PROJECT') {
      return !ev.projectId || ev.projectId === this._selectedProjectId;
    }
    if (this._activityScope === 'BLUEPRINT') {
      return Boolean(ev.blueprintId) && ev.blueprintId === this._selectedBlueprintId;
    }
    return true;
  }

  _bindEvents() {
    this._eventClient.addEventListener('connection-change', (e) => {
      this._sseConnected = e.detail.connected;
      if (this._sseConnected) this.shadowRoot.getElementById('message-inbox').refresh();
      this.syncHeader();
    });

    this._eventClient.addEventListener('dashboard-event', (e) => {
      const ev = e.detail;
      if (ev.type === 'message.updated') {
        this.shadowRoot.getElementById('message-inbox').refresh();
        return;
      }
      if (this._eventMatchesActivityScope(ev)) {
        this._activity = [
          {
            type: ev.type,
            summary: ev.summary,
            timestamp: ev.timestamp,
            kind: this._classifyEvent(ev.type)
          },
          ...this._activity
        ].slice(0, 60);
        this.syncFeed();
      }
      this._scheduleRefresh();
    });

    this.shadowRoot.addEventListener('message-count', (event) => {
      const button = this.shadowRoot.getElementById('messages-tab');
      button.textContent = event.detail ? `Messages (${event.detail} unread)` : 'Messages';
    });
    this.shadowRoot.addEventListener('message-context', async ({ detail }) => {
      const { projectId, blueprintId, taskId } = detail;
      if (!projectId) return;
      this.showMessages(false);
      await this._selectProjectAndBlueprint(projectId, blueprintId);
      if (taskId && this._snapshot?.blueprint.id === blueprintId) {
        const task = this._snapshot.tiers.flatMap((tier) => tier.tasks).find((item) => item.id === taskId);
        if (task) {
          this.shadowRoot.dispatchEvent(new CustomEvent('select-task', { detail: { task } }));
        }
      }
    });

    this.shadowRoot.addEventListener('select-project', async (e) => {
      this.showMessages(false);
      await this._selectProjectAndBlueprint(e.detail.projectId, null);
    });

    this.shadowRoot.addEventListener('select-project-blueprint', async (e) => {
      this.showMessages(false);
      const { projectId, blueprintId } = e.detail;
      const inFlightOtherProject = Boolean(this._pendingProjectId) && this._pendingProjectId !== projectId;
      if (projectId === this._selectedProjectId && !inFlightOtherProject) {
        await this._selectBlueprintInCurrentProject(blueprintId);
      } else {
        await this._selectProjectAndBlueprint(projectId, blueprintId);
      }
    });

    this.shadowRoot.addEventListener('select-blueprint', async (e) => {
      await this._selectBlueprintInCurrentProject(e.detail.blueprintId);
    });

    this.shadowRoot.addEventListener('toggle-show-archived', () => {
      this._showArchived = !this._showArchived;
      this.syncViews();
    });

    this.shadowRoot.addEventListener('telemetry-scope-change', async (e) => {
      const scope = e.detail.scope;
      if (!scope || scope === this._telemetryScope) {
        return;
      }
      this._telemetryScope = scope;
      const telSeq = ++this._telemetrySeq;
      const targetProjectId = this._pendingProjectId || this._selectedProjectId;
      const targetBlueprintId = this._pendingBlueprintId || this._selectedBlueprintId;
      try {
        const telemetry = await this._fetchScopedTelemetry(targetProjectId, targetBlueprintId);
        if (telSeq !== this._telemetrySeq) {
          return;
        }
        this._telemetry = telemetry || [];
        this.syncMain();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('activity-scope-change', async (e) => {
      const scope = e.detail.scope;
      if (!scope || scope === this._activityScope) {
        return;
      }
      this._activityScope = scope;
      const actSeq = ++this._activitySeq;
      const targetProjectId = this._pendingProjectId || this._selectedProjectId;
      const targetBlueprintId = this._pendingBlueprintId || this._selectedBlueprintId;
      try {
        const items = await this._fetchScopedActivity(targetProjectId, targetBlueprintId);
        if (actSeq !== this._activitySeq) {
          return;
        }
        this._activity = items;
        this.syncFeed();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('select-task', async (e) => {
      try {
        this._selectedTask = e.detail.task;
        this._selectedTaskEvents = await api.getTaskEvents(this._selectedTask.id);
        this.syncDrawer();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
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

    this.shadowRoot.addEventListener('complete-blueprint', async (e) => {
      try {
        await api.completeBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint marked as completed', 'success');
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

    this.shadowRoot.addEventListener('unarchive-blueprint', async (e) => {
      try {
        await api.unarchiveBlueprint(e.detail.blueprintId);
        this.showToast('Blueprint unarchived to DRAFT', 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('set-default-blueprint', async (e) => {
      try {
        const updated = await api.setDefaultBlueprint(e.detail.blueprintId);
        this.showToast(`Set '${updated.title}' as project default blueprint`, 'success');
        await this.refreshActiveState();
      } catch (err) {
        this.showToast(err.message, 'error');
      }
    });

    this.shadowRoot.addEventListener('copy-orchestrator-brief', async (e) => {
      await this.copyOrchestratorBrief(e.detail);
    });
  }

  _selectedProjectSummary() {
    return this._projects.find((p) => p.project.id === this._selectedProjectId) || null;
  }

  async copyOrchestratorBrief({ blueprintId, harness }) {
    if (this._snapshot?.blueprint.id !== blueprintId) {
      return;
    }
    const { blueprint, effectiveTeam } = this._snapshot;
    const projectSummary = this._projects.find((p) => p.project.id === blueprint.projectId);
    const projectName = projectSummary?.project?.name || blueprint.projectId;
    const brief = buildOrchestratorBrief({
      blueprint, effectiveTeam, models: this._models, projectName, origin: window.location.origin, harness
    });

    try {
      await navigator.clipboard.writeText(brief);
      this.showToast(`Copied ${harness} brief for '${blueprint.title}'`, 'success');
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
    this._safeSetStorage(THEME_STORAGE_KEY, this._theme);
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
          grid-template-columns: 290px minmax(0, 1fr) 300px;
        }
        @media (max-width: 1120px) {
          .workspace { grid-template-columns: 260px minmax(0, 1fr); }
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
        #message-inbox:not([hidden]) { display:block; }
        .messages-open #empty-state-root, .messages-open #main-content { display:none !important; }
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
        .sibling-attention-bar {
          background: var(--accent-warning-bg);
          border: 1px solid var(--accent-warning-border);
          border-radius: var(--radius-md);
          padding: 9px 14px;
          display: flex;
          flex-wrap: wrap;
          align-items: center;
          gap: 8px;
          font-size: 12px;
        }
        .sibling-attention-title {
          font-weight: 700;
          color: var(--accent-warning);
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
        details.override-section {
          margin: 12px 0;
          padding: 10px 12px;
          border: 1px solid var(--border-subtle);
          border-radius: var(--radius-sm);
          background: var(--bg-surface-elevated);
        }
        details.override-section summary {
          cursor: pointer;
          font-size: 12px;
          font-weight: 600;
          color: var(--text-secondary);
        }
        .override-fields {
          margin-top: 10px;
          padding-top: 10px;
          border-top: 1px solid var(--border-subtle);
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
          <button type="button" class="header-toggle" id="board-tab" aria-pressed="true">Board</button>
          <button type="button" class="header-toggle" id="messages-tab" aria-pressed="false">Messages</button>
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
          <message-inbox id="message-inbox" hidden></message-inbox>
          <div id="empty-state-root" style="display:none; flex:1; align-items:center; justify-content:center;"></div>
          <div id="main-content" style="display:none; flex-direction:column; gap:14px;">
            <blueprint-header id="blueprint-header"></blueprint-header>
            <div id="sibling-attention-root"></div>
            <team-config-panel id="team-panel"></team-config-panel>
            <model-telemetry-panel id="telemetry-panel"></model-telemetry-panel>
            <div id="attention-bar-root"></div>
            <div id="lanes-root" class="lanes"></div>
          </div>
        </main>
        <activity-feed id="feed"></activity-feed>
      </div>
      <task-detail-drawer id="drawer"></task-detail-drawer>
      <div id="modal-root"></div>
      <div id="toast-root"></div>
    `;

    this.shadowRoot.getElementById('board-tab').onclick = () => this.showMessages(false);
    this.shadowRoot.getElementById('messages-tab').onclick = () => this.showMessages(true);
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

  showMessages(open) {
    const inbox = this.shadowRoot.getElementById('message-inbox');
    this.shadowRoot.getElementById('main').classList.toggle('messages-open', open);
    this.shadowRoot.getElementById('board-tab').setAttribute('aria-pressed', String(!open));
    this.shadowRoot.getElementById('messages-tab').setAttribute('aria-pressed', String(open));
    const opening = open && inbox.hidden;
    inbox.hidden = !open;
    if (opening) {
      const blueprint = this._snapshot?.blueprint;
      const task = this._selectedTask;
      const projectId = blueprint?.projectId || this._selectedProjectId;
      inbox.setContext(projectId ? {
        projectId, ...(blueprint ? { blueprintId: blueprint.id } : {}),
        ...(task && blueprint?.id === task.blueprintId ? { taskId: task.id } : {})
      } : undefined, task?.title || blueprint?.title || this._selectedProjectSummary()?.project.name || projectId);
      this._selectedTask = null;
      this._selectedTaskEvents = [];
      this.syncDrawer();
      void inbox.refresh();
    }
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

  syncFeed() {
    const feed = this.shadowRoot.getElementById('feed');
    if (feed) {
      feed.data = {
        items: this._activity,
        scope: this._activityScope,
        hasBlueprint: Boolean(this._selectedBlueprintId),
        hasProject: Boolean(this._selectedProjectId)
      };
    }
  }

  syncViews() {
    this.syncHeader();
    const sidebar = this.shadowRoot.getElementById('sidebar');
    if (sidebar) {
      sidebar.data = {
        projects: this._projects,
        selectedProjectId: this._selectedProjectId,
        selectedBlueprintId: this._selectedBlueprintId,
        showArchived: this._showArchived
      };
    }
    this.syncFeed();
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
    const emptyRoot = this.shadowRoot.getElementById('empty-state-root');
    const mainContent = this.shadowRoot.getElementById('main-content');
    if (!emptyRoot || !mainContent) {
      return;
    }

    if (!this._snapshot) {
      mainContent.style.display = 'none';
      emptyRoot.style.display = 'flex';
      const selectedProject = this._selectedProjectSummary();
      if (selectedProject) {
        emptyRoot.innerHTML = `
          <div class="empty-state">
            <h2>No blueprints in ${escapeHtml(selectedProject.project.name)}</h2>
            <p>Create a blueprint to define priority lanes, approve execution, and track agents for this project.</p>
            <button class="btn-primary" id="empty-new-blueprint">+ New blueprint</button>
          </div>
        `;
        emptyRoot.querySelector('#empty-new-blueprint')?.addEventListener('click', () => this.openModal('new-blueprint'));
      } else {
        emptyRoot.innerHTML = `
          <div class="empty-state">
            <h2>Welcome to your local AI dashboard</h2>
            <p>Create a project to select your Orchestrator, Coder, and Reviewer models, configure blueprints and priority levels, and connect MCP agents.</p>
            <button class="btn-primary" id="empty-new-project">Create first project</button>
          </div>
        `;
        emptyRoot.querySelector('#empty-new-project')?.addEventListener('click', () => this.openModal('new-project'));
      }
      return;
    }

    emptyRoot.style.display = 'none';
    mainContent.style.display = 'flex';

    const selectedProject = this._selectedProjectSummary();
    const projectName = selectedProject?.project?.name || '';
    const activeBlueprint = this._snapshot.blueprint;

    // Patch persistent components in-place so expanded states, focus, and scroll survive SSE refreshes.
    const blueprintHeader = this.shadowRoot.getElementById('blueprint-header');
    if (blueprintHeader) {
      blueprintHeader.data = {
        snapshot: this._snapshot,
        blueprintSummaries: this._blueprintSummaries,
        showArchived: this._showArchived,
        projectName
      };
    }

    this._syncSiblingAttentionBar();

    const teamPanel = this.shadowRoot.getElementById('team-panel');
    if (teamPanel) {
      teamPanel.data = {
        models: this._models,
        team: this._snapshot.effectiveTeam,
        teamDetails: this._blueprintTeamDetails,
        blueprintId: activeBlueprint.id,
        blueprintTitle: activeBlueprint.title,
        projectName
      };
    }

    const telemetryPanel = this.shadowRoot.getElementById('telemetry-panel');
    if (telemetryPanel) {
      telemetryPanel.data = {
        rows: this._telemetry,
        scope: this._telemetryScope,
        blueprintTitle: activeBlueprint.title,
        projectName
      };
    }

    this._syncCurrentAttentionBar();
    this._syncPriorityLanes();
  }

  _syncSiblingAttentionBar() {
    const root = this.shadowRoot.getElementById('sibling-attention-root');
    if (!root || !this._snapshot) {
      return;
    }
    const activeId = this._snapshot.blueprint.id;
    const siblings = this._blueprintSummaries.filter((bs) => (
      bs.blueprint.id !== activeId
      && bs.blueprint.status !== 'ARCHIVED'
      && (bs.awaitingUserInputCount > 0 || bs.needsHumanCount > 0 || bs.blueprint.status === 'DRAFT')
    ));
    if (siblings.length === 0) {
      root.innerHTML = '';
      return;
    }
    const buttons = siblings.map((bs) => {
      const b = bs.blueprint;
      const reasons = [];
      if (bs.awaitingUserInputCount > 0) {
        reasons.push(`${bs.awaitingUserInputCount} waiting on you`);
      }
      if (b.status === 'DRAFT') {
        reasons.push('Draft awaiting approval');
      } else if (bs.needsHumanCount > bs.awaitingUserInputCount) {
        const otherAlerts = bs.needsHumanCount - bs.awaitingUserInputCount;
        reasons.push(`${otherAlerts} alert${otherAlerts === 1 ? '' : 's'}`);
      }
      const cls = bs.awaitingUserInputCount > 0 ? 'attention-btn input-needed' : 'attention-btn';
      return `<button type="button" class="${cls}" data-jump-blueprint="${escapeHtml(b.id)}">${escapeHtml(b.title)} &middot; ${escapeHtml(reasons.join(', '))}</button>`;
    }).join('');

    root.innerHTML = `
      <div class="sibling-attention-bar" role="status">
        <span class="sibling-attention-title">Other blueprints needing attention (${siblings.length})</span>
        ${buttons}
      </div>
    `;
    root.querySelectorAll('[data-jump-blueprint]').forEach((btn) => {
      btn.addEventListener('click', () => {
        this._selectBlueprintInCurrentProject(btn.dataset.jumpBlueprint);
      });
    });
  }

  _syncCurrentAttentionBar() {
    const root = this.shadowRoot.getElementById('attention-bar-root');
    if (!root || !this._snapshot) {
      return;
    }
    const attention = this._snapshot.attention;
    if (!attention || attention.needsHumanCount <= 0) {
      root.innerHTML = '';
      return;
    }
    const allTasks = (this._snapshot.tiers || []).flatMap((tier) => tier.tasks);
    const taskById = new Map(allTasks.map((t) => [t.id, t]));
    const buttons = [];
    if (attention.awaitingBlueprintApproval) {
      buttons.push(`<button type="button" class="attention-btn" data-approve-now="true">Approve draft blueprint</button>`);
    }
    for (const id of (attention.awaitingUserInputTaskIds || [])) {
      const task = taskById.get(id);
      if (task) buttons.push(`<button type="button" class="attention-btn input-needed" data-jump-task="${escapeHtml(id)}">Waiting on you: ${escapeHtml(task.title)}</button>`);
    }
    for (const id of attention.manualBlockedTaskIds) {
      const task = taskById.get(id);
      if (task) buttons.push(`<button type="button" class="attention-btn" data-jump-task="${escapeHtml(id)}">Blocked: ${escapeHtml(task.title)}</button>`);
    }
    for (const id of attention.staleTaskIds) {
      const task = taskById.get(id);
      if (task) buttons.push(`<button type="button" class="attention-btn" data-jump-task="${escapeHtml(id)}">Stale: ${escapeHtml(task.title)}</button>`);
    }
    for (const id of attention.reviewLoopTaskIds) {
      const task = taskById.get(id);
      if (task) buttons.push(`<button type="button" class="attention-btn" data-jump-task="${escapeHtml(id)}">Review loop: ${escapeHtml(task.title)}</button>`);
    }
    root.innerHTML = `<div class="attention-bar"><span class="attention-title">Needs human attention (${attention.needsHumanCount})</span>${buttons.join('')}</div>`;
    root.querySelector('[data-approve-now]')?.addEventListener('click', () => {
      this.shadowRoot.dispatchEvent(new CustomEvent('approve-blueprint', { detail: { blueprintId: this._snapshot.blueprint.id } }));
    });
    root.querySelectorAll('[data-jump-task]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        const task = taskById.get(btn.dataset.jumpTask);
        if (task) {
          try {
            this._selectedTask = task;
            this._selectedTaskEvents = await api.getTaskEvents(task.id);
            this.syncDrawer();
          } catch (err) {
            this.showToast(err.message, 'error');
          }
        }
      });
    });
  }

  _syncPriorityLanes() {
    const lanes = this.shadowRoot.getElementById('lanes-root');
    if (!lanes || !this._snapshot) {
      return;
    }
    const tiers = this._snapshot.tiers || [];
    const healthMap = this._snapshot.attention?.taskHealth || {};
    while (lanes.children.length > tiers.length) {
      lanes.removeChild(lanes.lastElementChild);
    }
    for (let i = 0; i < tiers.length; i++) {
      let lane = lanes.children[i];
      if (!lane) {
        lane = document.createElement('priority-lane');
        lanes.appendChild(lane);
      }
      lane.data = { tier: tiers[i], taskHealth: healthMap };
    }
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
                <input type="text" name="name" required placeholder="e.g. Pinball Construction Kit">
              </div>
              <div class="field">
                <label>Description</label>
                <textarea name="description" placeholder="High-level goal of this project"></textarea>
              </div>
              <div class="field">
                <label>First blueprint title</label>
                <input type="text" name="initialBlueprintTitle" value="Primary blueprint" placeholder="e.g. Engine, Backend API, Primary blueprint">
                <div class="hint">You can add more blueprints (e.g. Editor, Hardening) to this project at any time.</div>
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
                  ${enabledModels.map((m) => `<option value="${escapeHtml(m.id)}" ${m.id === firstId ? 'selected' : ''}>${escapeHtml(modelLabel(m))}</option>`).join('')}
                </select>
              </div>
              <div class="field">
                <label>Coder models (select 1 or more)</label>
                <div class="chips">
                  ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="coderModelIds" value="${escapeHtml(m.id)}" ${m.id === secondId ? 'checked' : ''}> ${escapeHtml(modelLabel(m))}</label>`).join('')}
                </div>
              </div>
              <div class="field">
                <label>Reviewer models (select 1 or more)</label>
                <div class="chips">
                  ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="reviewerModelIds" value="${escapeHtml(m.id)}" ${m.id === thirdId ? 'checked' : ''}> ${escapeHtml(modelLabel(m))}</label>`).join('')}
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
          this._rememberSelection(created.project.id, created.defaultBlueprint.id);
          this.closeModal();
          this.showToast(`Created project '${created.project.name}'`, 'success');
          await this.refreshActiveState(created.defaultBlueprint.id, { reloadActivity: true });
        } catch (err) {
          this.showToast(err.message, 'error');
        }
      });
      return;
    }

    if (kind === 'new-blueprint' || kind === 'edit-blueprint') {
      const isEdit = kind === 'edit-blueprint';
      const blueprint = isEdit ? payload : null;
      const selectedProject = this._selectedProjectSummary();
      const projectName = selectedProject?.project?.name || '';
      const projectTeam = selectedProject?.team || null;
      const defaultOrch = projectTeam?.orchestratorModelId || enabledModels[0]?.id || '';
      const defaultCoders = projectTeam?.coderModelIds || [];
      const defaultReviewers = projectTeam?.reviewerModelIds || [];

      root.innerHTML = `
        <div class="modal-backdrop" id="backdrop">
          <div class="modal">
            <h3>${isEdit ? 'Blueprint settings' : `New blueprint${projectName ? ` in \u201c${escapeHtml(projectName)}\u201d` : ''}`}</h3>
            <form id="modal-form">
              <div class="field">
                <label>Blueprint title</label>
                <input type="text" name="title" required value="${escapeHtml(blueprint?.title || '')}" placeholder="e.g. Engine, Editor, Phase 2: Hardening">
              </div>
              <div class="field">
                <label>Blueprint summary</label>
                <textarea name="summaryMarkdown" placeholder="Scope, architecture notes, and deliverables for this blueprint">${escapeHtml(blueprint?.summaryMarkdown || '')}</textarea>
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
              </div>
              <div class="field">
                <label class="chip" style="width:fit-content;">
                  <input type="checkbox" name="setAsDefault">
                  Set as default blueprint for this project
                </label>
              </div>
              <details class="override-section">
                <summary>Custom model team override (optional &mdash; inherits project defaults)</summary>
                <div class="override-fields">
                  <div class="field">
                    <label class="chip" style="width:fit-content;">
                      <input type="checkbox" name="enableTeamOverride" id="enable-team-override">
                      Apply custom model overrides for this blueprint
                    </label>
                  </div>
                  <div id="override-controls" style="display:none;">
                    <div class="field">
                      <label>Orchestrator override</label>
                      <select name="orchestratorOverride">
                        ${enabledModels.map((m) => `<option value="${escapeHtml(m.id)}" ${m.id === defaultOrch ? 'selected' : ''}>${escapeHtml(modelLabel(m))}</option>`).join('')}
                      </select>
                    </div>
                    <div class="field">
                      <label>Coder overrides (select 1 or more)</label>
                      <div class="chips">
                        ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="coderOverrides" value="${escapeHtml(m.id)}" ${defaultCoders.includes(m.id) ? 'checked' : ''}> ${escapeHtml(modelLabel(m))}</label>`).join('')}
                      </div>
                    </div>
                    <div class="field">
                      <label>Reviewer overrides (select 1 or more)</label>
                      <div class="chips">
                        ${enabledModels.map((m) => `<label class="chip"><input type="checkbox" name="reviewerOverrides" value="${escapeHtml(m.id)}" ${defaultReviewers.includes(m.id) ? 'checked' : ''}> ${escapeHtml(modelLabel(m))}</label>`).join('')}
                      </div>
                    </div>
                  </div>
                </div>
              </details>` : ''}
              <div class="modal-actions">
                <button type="button" class="btn-secondary" id="cancel-modal">Cancel</button>
                <button type="submit" class="btn-primary">${isEdit ? 'Save changes' : 'Create blueprint'}</button>
              </div>
            </form>
          </div>
        </div>
      `;
      this._wireModalClose(root);
      const overrideToggle = root.querySelector('#enable-team-override');
      const overrideControls = root.querySelector('#override-controls');
      if (overrideToggle && overrideControls) {
        overrideToggle.addEventListener('change', () => {
          overrideControls.style.display = overrideToggle.checked ? 'block' : 'none';
        });
      }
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
            this.closeModal();
            await this.refreshActiveState();
          } else {
            const payloadBody = {
              title: form.title.value,
              summaryMarkdown: form.summaryMarkdown.value,
              priorityLevels: Number(form.priorityLevels.value),
              startImmediately: form.startImmediately.checked,
              setAsDefault: form.setAsDefault.checked
            };
            if (form.enableTeamOverride?.checked) {
              payloadBody.orchestratorOverride = form.orchestratorOverride.value;
              payloadBody.coderOverrides = [...form.querySelectorAll('input[name="coderOverrides"]:checked')].map((el) => el.value);
              payloadBody.reviewerOverrides = [...form.querySelectorAll('input[name="reviewerOverrides"]:checked')].map((el) => el.value);
            }
            const created = await api.createBlueprint(this._selectedProjectId, payloadBody);
            this._selectedBlueprintId = created.id;
            this._rememberSelection(this._selectedProjectId, created.id);
            this.closeModal();
            this.showToast(`Created blueprint '${created.title}'`, 'success');
            await this.refreshActiveState(created.id, { reloadActivity: this._activityScope === 'BLUEPRINT' });
          }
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
