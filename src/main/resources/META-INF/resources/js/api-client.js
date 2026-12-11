/**
 * HTTP client for the minimal browser UI API (/ui/api).
 */

async function request(path, options = {}) {
  const response = await fetch(path, {
    headers: {
      'Content-Type': 'application/json',
      'Accept': 'application/json',
      ...(options.headers || {})
    },
    ...options
  });

  const text = await response.text();
  const payload = text ? JSON.parse(text) : null;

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
  listPlans(projectId) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/plans`);
  },
  createPlan(projectId, body) {
    return request(`/ui/api/projects/${encodeURIComponent(projectId)}/plans`, {
      method: 'POST',
      body: JSON.stringify(body)
    });
  },
  getPlanSnapshot(planId) {
    return request(`/ui/api/plans/${encodeURIComponent(planId)}`);
  },
  updatePlan(planId, body) {
    return request(`/ui/api/plans/${encodeURIComponent(planId)}`, {
      method: 'PATCH',
      body: JSON.stringify(body)
    });
  },
  setPlanTeamOverride(planId, body) {
    return request(`/ui/api/plans/${encodeURIComponent(planId)}/team-override`, {
      method: 'PUT',
      body: JSON.stringify(body)
    });
  },
  clearPlanTeamOverride(planId) {
    return request(`/ui/api/plans/${encodeURIComponent(planId)}/team-override`, {
      method: 'DELETE'
    });
  },
  createTask(planId, body) {
    return request(`/ui/api/plans/${encodeURIComponent(planId)}/tasks`, {
      method: 'POST',
      body: JSON.stringify(body)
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
  getRecentActivity(limit = 40) {
    return request(`/ui/api/activity?limit=${limit}`);
  }
};
