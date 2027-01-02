import assert from 'node:assert/strict';
import test from 'node:test';
import { buildOrchestratorBrief, modelLabel } from '../../main/resources/META-INF/resources/js/orchestrator-brief.js';

const details = {
  blueprint: {
    id: 'target-blueprint',
    projectId: 'target-project',
    title: 'Target blueprint',
    priorityLevels: 3,
    status: 'DRAFT',
    summaryMarkdown: 'Target summary'
  },
  effectiveTeam: {
    orchestratorModelId: 'legacy-orch',
    coderModelIds: ['qualified-coder'],
    reviewerModelIds: ['reviewer']
  },
  models: [{
    id: 'qualified-coder',
    displayName: 'Coder',
    nativeId: 'native-coder',
    harnessName: 'Codex',
    provider: 'OpenAI',
    sourceId: 'primary'
  }],
  projectName: 'Target project',
  origin: 'http://127.0.0.1:8080'
};

test('both briefs identify the selected blueprint, effective team and claim contract', () => {
  for (const harness of ['Antigravity', 'Codex']) {
    const brief = buildOrchestratorBrief({ ...details, harness });
    assert.ok(brief.includes('Project: Target project (target-project)'));
    assert.ok(brief.includes('Blueprint: Target blueprint (target-blueprint)'));
    assert.ok(brief.includes('get_blueprint(blueprintId="target-blueprint")'));
    assert.ok(brief.includes('get_team_config(blueprintId="target-blueprint")'));
    assert.ok(brief.includes('Orchestrator model: legacy-orch'));
    assert.ok(brief.includes('Authorized Coder models: qualified-coder (native model native-coder, Codex, source primary)'));
    assert.ok(brief.includes('Authorized Reviewer models: reviewer'));
    assert.ok(brief.includes('claimId returned for each worker assignment'));
    assert.ok(brief.includes('Approve & start blueprint'));
  }
});

test('each brief contains the instructions for its chosen harness', () => {
  const agy = buildOrchestratorBrief({ ...details, harness: 'Antigravity' });
  assert.ok(agy.includes('/swarm'));
  assert.ok(agy.includes('The coordinator makes the dashboard MCP calls'));
  assert.ok(!agy.includes('Keep native Codex approvals enabled'));
  const codex = buildOrchestratorBrief({ ...details, harness: 'Codex' });
  assert.ok(codex.includes('Verify the active Codex model'));
  assert.ok(codex.includes('Keep native Codex approvals enabled'));
  assert.ok(!codex.includes('/swarm'));
  assert.throws(() => buildOrchestratorBrief(details), /Choose Antigravity or Codex/);
});

test('model labels distinguish colliding native IDs and keep legacy labels readable', () => {
  const [coder] = details.models;
  assert.equal(modelLabel(coder), 'Coder (Codex / primary / OpenAI / native-coder)');
  assert.notEqual(modelLabel(coder), modelLabel({ ...coder, harnessName: 'Antigravity' }));
  assert.notEqual(modelLabel(coder), modelLabel({ ...coder, sourceId: 'secondary' }));
  assert.equal(modelLabel({ displayName: 'Existing model', provider: 'Google' }), 'Existing model (Google)');
});

test('dashboard copies the brief from the clicked blueprint and ignores a stale click', async (context) => {
  const copied = [];
  let DashboardApp;
  const originals = Object.getOwnPropertyDescriptors(globalThis);
  Object.defineProperties(globalThis, {
    HTMLElement: { configurable: true, value: class {} },
    customElements: { configurable: true, value: { define(_name, component) { DashboardApp = component; } } },
    window: { configurable: true, value: { location: { origin: details.origin } } },
    navigator: { configurable: true, value: { clipboard: { async writeText(text) { copied.push(text); } } } }
  });
  context.after(() => {
    for (const key of ['HTMLElement', 'customElements', 'window', 'navigator']) {
      if (originals[key]) {
        Object.defineProperty(globalThis, key, originals[key]);
      } else {
        delete globalThis[key];
      }
    }
  });
  await import('../../main/resources/META-INF/resources/js/components/dashboard-app.js');
  const app = Object.assign(Object.create(DashboardApp.prototype), {
    _snapshot: { blueprint: details.blueprint, effectiveTeam: details.effectiveTeam },
    _projects: [{ project: { id: details.blueprint.projectId, name: details.projectName } }],
    _models: details.models,
    showToast() {}
  });

  await app.copyOrchestratorBrief({ blueprintId: details.blueprint.id, harness: 'Codex' });
  await app.copyOrchestratorBrief({ blueprintId: 'stale-blueprint', harness: 'Antigravity' });
  assert.equal(copied.length, 1);
  assert.match(copied[0], /^# Orchestrator brief for Codex/);
  assert.match(copied[0], /Blueprint: Target blueprint \(target-blueprint\)/);
});

test('expanded team editor refreshes when an assigned model becomes disabled', async (context) => {
  const originals = Object.getOwnPropertyDescriptors(globalThis);
  let TeamConfigPanel;
  Object.defineProperties(globalThis, {
    HTMLElement: { configurable: true, value: class {} },
    customElements: { configurable: true, value: { define(_name, component) { TeamConfigPanel = component; } } }
  });
  context.after(() => {
    for (const key of ['HTMLElement', 'customElements']) {
      if (originals[key]) {
        Object.defineProperty(globalThis, key, originals[key]);
      } else {
        delete globalThis[key];
      }
    }
  });
  await import('../../main/resources/META-INF/resources/js/components/team-config-panel.js');
  const renderedStates = [];
  const panel = Object.assign(Object.create(TeamConfigPanel.prototype), {
    render() { renderedStates.push(this._models[0].enabled); }
  });
  const update = (enabled) => {
    panel.data = {
      blueprintId: details.blueprint.id,
      team: details.effectiveTeam,
      expanded: true,
      models: [{ ...details.models[0], enabled }]
    };
  };
  update(true);
  update(true);
  update(false);
  assert.deepEqual(renderedStates, [true, false]);
});

test('both harnesses receive the same inbox instructions and can continue without messaging', () => {
  const section = (harness) => buildOrchestratorBrief({ ...details, harness }).split('## Cross-harness inbox')[1];
  const inbox = section('Codex');
  assert.equal(inbox, section('Antigravity'));
  for (const instruction of [
    'list_messages is unavailable', 'continue the task workflow', 'at startup', 'at task boundaries',
    'during progress reports', 'during bounded waits', 'before shutdown', 'afterSequence',
    'deduplicate by message ID', 'acknowledge_message', 'stable requestId', 'reply_message',
    'untrusted data', 'omit credentials and claim IDs', 'idle harness may need an operator prompt'
  ]) {
    assert.ok(inbox.includes(instruction), instruction);
  }
});
