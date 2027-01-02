/**
 * HTTP client for the minimal browser UI API (/ui/api).
 */

async function request(path, options = {}) {
  const { headers: customHeaders, ...restOptions } = options;
  const response = await fetch(path, {
    ...restOptions,
    headers: {
      'Content-Type': 'application/json',
      'Accept': 'application/json',
      'X-Dashboard-Request': '1',
      ...(customHeaders || {})
    }
  });

  const text = await response.text();
  let payload = null;
  if (text) {
    try {
      payload = JSON.parse(text);
    } catch {
      payload = { detail: text };
    }
  }

  if (!response.ok) {
    const message = payload?.detail || payload?.title || `Request failed (${response.status})`;
    const error = new Error(message);
    error.status = response.status;
    error.payload = payload;
    throw error;
  }
  return payload;
}

export const api = {
  listMessages(afterSequence, limit) {
    return request(`/ui/api/messages?folder=all&afterSequence=${afterSequence}&limit=${limit}`);
  },
  listMessageAgents() {
    return request('/ui/api/messages/agents');
  },
  sendMessage(body) {
    return request('/ui/api/messages', { method: 'POST', body: JSON.stringify(body) });
  },
  replyToMessage(id, body) {
    return request(`/ui/api/messages/${encodeURIComponent(id)}/reply`, { method: 'POST', body: JSON.stringify(body) });
  },
  acknowledgeMessage(id) {
    return request(`/ui/api/messages/${encodeURIComponent(id)}/acknowledge`, { method: 'POST' });
  },
  listModels(includeDisabled = true) {
    return request(`/ui/api/models?includeDisabled=${includeDisabled}`);
  },
  registerModel(body) {
    return request('/ui/api/models', { method: 'POST', body: JSON.stringify(body) });
  },
  updateModel(modelId, body) {
    return request(`/ui/api/models/${encodeURIComponent(modelId)}`, {
      method: 'PATCH',
      body: JSON.stringify(body)
    });
  },
  listProjects() {
    return request('/ui/api/projects');
  },
  createProject(body) {
    return request('/ui/api/projects', { method: 'POST', body: JSON.stringify(body) });
  },
  updateProjectTeam(projectId, body) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/team`, {
      method: 'PUT',
      body: JSON.stringify(body)
    });
  },
  getProjectTelemetry(projectId) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/telemetry`);
  },
  listBlueprints(projectId) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/blueprints`);
  },
  listBlueprintSummaries(projectId) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/blueprint-summaries`);
  },
  createBlueprint(projectId, body) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/blueprints`, {
      method: 'POST',
      body: JSON.stringify(body)
    });
  },
  getBlueprintSnapshot(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}`);
  },
  updateBlueprint(blueprintId, body) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}`, {
      method: 'PATCH',
      body: JSON.stringify(body)
    });
  },
  approveBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/approve`, { method: 'POST' });
  },
  pauseBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/pause`, { method: 'POST' });
  },
  resumeBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/resume`, { method: 'POST' });
  },
  completeBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/complete`, { method: 'POST' });
  },
  archiveBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/archive`, { method: 'POST' });
  },
  unarchiveBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/unarchive`, { method: 'POST' });
  },
  setDefaultBlueprint(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/default`, { method: 'POST' });
  },
  getBlueprintTeam(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/team`);
  },
  getBlueprintTelemetry(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/telemetry`);
  },
  setBlueprintTeamOverride(blueprintId, body) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/team-override`, {
      method: 'PUT',
      body: JSON.stringify(body)
    });
  },
  clearBlueprintTeamOverride(blueprintId) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/team-override`, {
      method: 'DELETE'
    });
  },
  createTask(blueprintId, body) {
    return request(`/ui/api/blueprints/${encodeURIComponent(blueprintId)}/tasks`, {
      method: 'POST',
      body: JSON.stringify(body)
    });
  },
  updateTask(taskId, body) {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}`, {
      method: 'PATCH',
      body: JSON.stringify(body)
    });
  },
  addTaskComment(taskId, note) {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/comments`, {
      method: 'POST',
      body: JSON.stringify({ note })
    });
  },
  releaseTaskClaim(taskId, note = '') {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/release`, {
      method: 'POST',
      body: JSON.stringify({ note })
    });
  },
  approveTaskAsHuman(taskId, note = '') {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/human-approve`, {
      method: 'POST',
      body: JSON.stringify({ note })
    });
  },
  requestChangesAsHuman(taskId, note) {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/human-request-changes`, {
      method: 'POST',
      body: JSON.stringify({ note })
    });
  },
  performTaskAction(taskId, action, note = '') {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/action`, {
      method: 'PATCH',
      body: JSON.stringify({ action, note })
    });
  },
  getTaskEvents(taskId) {
    return request(`/ui/api/tasks/${encodeURIComponent(taskId)}/events`);
  },
  getActivity({ limit = 40, projectId = null, blueprintId = null } = {}) {
    const params = new URLSearchParams();
    params.set('limit', String(limit));
    if (blueprintId) {
      params.set('blueprintId', blueprintId);
    } else if (projectId) {
      params.set('projectId', projectId);
    }
    return request(`/ui/api/activity?${params.toString()}`);
  },
  getRecentActivity(limitOrOptions = 40) {
    if (typeof limitOrOptions === 'object' && limitOrOptions !== null) {
      return this.getActivity(limitOrOptions);
    }
    return this.getActivity({ limit: limitOrOptions });
  },
  listHarnessApprovals() {
    return request('/ui/api/harness/approvals');
  },
  getHarnessApprovalSettings() {
    return request('/ui/api/harness/approvals/settings');
  },
  updateHarnessApprovalSettings(interactiveEnabled, csrfToken) {
    return request('/ui/api/harness/approvals/settings', {
      method: 'PUT',
      headers: { 'X-Dashboard-Token': csrfToken || '' },
      body: JSON.stringify({ interactiveEnabled })
    });
  },
  decideHarnessApproval(toolCallId, body, csrfToken) {
    return request(`/ui/api/harness/approvals/${encodeURIComponent(toolCallId)}/decide`, {
      method: 'POST',
      headers: { 'X-Dashboard-Token': csrfToken || '' },
      body: JSON.stringify(body)
    });
  },
  clearHarnessApprovalRules(csrfToken) {
    return request('/ui/api/harness/approvals/rules', {
      method: 'DELETE',
      headers: { 'X-Dashboard-Token': csrfToken || '' }
    });
  },
  dismissHarnessApproval(toolCallId, csrfToken) {
    return request(`/ui/api/harness/approvals/${encodeURIComponent(toolCallId)}`, {
      method: 'DELETE',
      headers: { 'X-Dashboard-Token': csrfToken || '' }
    });
  }
};
