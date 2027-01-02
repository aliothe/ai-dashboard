import { api } from '../api-client.js';
import { escapeHtml as escape, formatTime } from '../utils.js';

const PAGE_SIZE = 100;
const PROVENANCE = { LOCAL_UNVERIFIED: 'Local, unverified', AUTHENTICATED: 'Authenticated', OPERATOR: 'Operator' };

const addressedToOperator = (message) => message.recipient === 'operator'
  || (message.recipient === '*' && message.recipientProvenance == null);

export const canReply = (message) => message.sender.address === 'operator'
  ? message.recipient !== '*' : addressedToOperator(message);

export const isUnread = (message) => message.sender.address !== 'operator' && addressedToOperator(message)
  && !message.acknowledgedBy.includes('operator');

export async function collectMessages(fetchPage) {
  const messages = new Map();
  let cursor = 0;
  while (true) {
    const page = await fetchPage(cursor, PAGE_SIZE);
    for (const message of page) messages.set(message.id, message);
    const next = Math.max(cursor, ...page.map(({ sequence }) => sequence));
    if (page.length < PAGE_SIZE || next === cursor) break;
    cursor = next;
  }
  return [...messages.values()].sort((a, b) => a.sequence - b.sequence);
}

export function groupMessages(messages, filter = 'all') {
  const threads = new Map();
  for (const message of messages) {
    if (!threads.has(message.threadId)) threads.set(message.threadId, []);
    threads.get(message.threadId).push(message);
  }
  return [...threads.values()].filter((thread) => {
    if (filter === 'unread') return thread.some(isUnread);
    if (filter === 'broadcast') return thread.some((message) => message.recipient === '*');
    return true;
  }).sort((a, b) => b.at(-1).sequence - a.at(-1).sequence);
}

class MessageInbox extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this.messages = [];
    this.agents = [];
    this.threadId = null;
    this.replyIds = new WeakMap();
  }

  connectedCallback() {
    if (this.shadowRoot.children.length) return;
    this.shadowRoot.innerHTML = `
      <style>
        :host { color: var(--text-primary); }
        h1, h2, p { margin: 0 0 .75rem; }
        .layout { display:grid; grid-template-columns:minmax(12rem, 1fr) minmax(0, 3fr); gap:1rem; }
        @media(max-width: 700px) { .layout { grid-template-columns:1fr; } }
        section, article, form { padding:1rem; border:1px solid var(--border-subtle); border-radius:var(--radius-sm); background:var(--bg-surface-elevated); }
        form, label, #threads { display:grid; gap:.45rem; }
        label { font-size:.86rem; }
        input, textarea, select, button { font:inherit; color:inherit; background:var(--bg-surface); border:1px solid var(--border-subtle); border-radius:var(--radius-sm); padding:.45rem; }
        button { cursor:pointer; }
        button:focus-visible, input:focus-visible, textarea:focus-visible, select:focus-visible { outline:2px solid currentColor; }
        .thread { text-align:left; overflow-wrap:anywhere; }
        .thread[aria-current="true"] { border-color:currentColor; font-weight:bold; }
        #conversation { display:grid; gap:.5rem; margin-bottom:1rem; }
        .body { white-space:pre-wrap; overflow-wrap:anywhere; }
        .meta, small { color:var(--text-muted); overflow-wrap:anywhere; }
        #context { display:flex; flex-wrap:wrap; gap:.5rem; }
        textarea { resize:vertical; }
      </style>
      <h1>Messages</h1>
      <p id="status" role="status"></p>
      <div class="layout">
        <section>
          <label>Filter conversations <select id="filter"><option value="all">All</option><option value="unread">Unread</option><option value="broadcast">Broadcasts</option></select></label>
          <div id="threads"></div>
        </section>
        <div>
          <div id="conversation"></div>
          <form id="reply" style="display:none">
            <label><span id="reply-label">Reply</span> <textarea name="body" rows="3" required maxlength="8000"></textarea></label>
            <button type="submit">Send reply</button>
          </form>
          <form id="compose">
            <h2>New message</h2>
            <label>Recipient <input name="recipient" list="agents" required maxlength="128" placeholder="Agent address or * for all agents"></label>
            <datalist id="agents"></datalist>
            <label>Subject <input name="subject" required maxlength="200"></label>
            <label>Message <textarea name="body" rows="4" required maxlength="8000"></textarea></label>
            <div id="context"><label><input type="checkbox" name="attach"> <span id="context-label">Attach current dashboard selection</span></label></div>
            <button type="submit">Send message</button>
          </form>
          <details><summary>Recent agents</summary><ul id="recent"></ul></details>
        </div>
      </div>
    `;
    this.shadowRoot.querySelector('#filter').onchange = () => this.render();
    for (const form of this.shadowRoot.querySelectorAll('form')) {
      form.oninput = () => this.replyIds.delete(form);
      form.onsubmit = (event) => {
        event.preventDefault();
        void this.send(form);
      };
    }
    void this.refresh();
  }

  async refresh() {
    this.pending = true;
    if (this.loading) return;
    this.loading = true;
    try {
      while (this.pending) {
        this.pending = false;
        this.messages = await collectMessages(api.listMessages);
        this.render();
        this.dispatchEvent(new CustomEvent('message-count', {
          detail: this.messages.filter(isUnread).length, bubbles: true, composed: true
        }));
      }
      this.agents = await api.listMessageAgents();
      this.renderAgents();
      if (this.hasError) this.status('');
    } catch (error) {
      this.status(error.message, true);
    } finally {
      this.loading = false;
      if (this.pending) void this.refresh();
    }
  }

  status(text, isError = false) {
    this.hasError = Boolean(isError && text);
    this.shadowRoot.querySelector('#status').textContent = text;
  }

  renderAgents() {
    this.shadowRoot.querySelector('#agents').innerHTML = this.agents.map((agent) =>
      `<option value="${escape(agent.address)}">${escape(agent.sessionLabel || '')}</option>`).join('');
    this.shadowRoot.querySelector('#recent').innerHTML = this.agents.length ? this.agents.map((agent) =>
      `<li><strong>${escape(agent.address)}</strong> · ${escape(PROVENANCE[agent.provenance] || agent.provenance)} · ${escape(agent.sessionLabel || 'Unnamed session')} · ${escape(agent.status)} · ${escape(formatTime(agent.lastSeen))}</li>`
    ).join('') : '<li>No recent agents</li>';
  }

  render() {
    const threads = groupMessages(this.messages, this.shadowRoot.querySelector('#filter').value);
    const threadList = this.shadowRoot.querySelector('#threads');
    threadList.innerHTML = threads.length ? threads.map((thread) => {
      const first = thread[0];
      const unread = thread.filter(isUnread).length;
      return `<button class="thread" type="button" data-thread="${escape(first.threadId)}" aria-current="${first.threadId === this.threadId}">${escape(first.subject)} <small>${unread ? ` · ${unread} unread` : ''}</small></button>`;
    }).join('') : '<p>No conversations in this view.</p>';
    for (const button of threadList.querySelectorAll('button')) {
      button.onclick = () => {
        this.threadId = button.dataset.thread;
        this.render();
      };
    }
    const selected = this.messages.filter((message) => message.threadId === this.threadId);
    const conversation = this.shadowRoot.querySelector('#conversation');
    conversation.innerHTML = selected.map((message) => `
      <article>
        <h2>${escape(message.subject)}</h2>
        <p class="meta">${escape(message.sender.address)} → ${escape(message.recipient === '*' ? 'All agents' : message.recipient)}
          · ${escape(PROVENANCE[message.sender.provenance] || message.sender.provenance)}
          ${message.sender.sessionId ? ` · ${escape(message.sender.sessionId)}` : ''}
          · ${escape(formatTime(message.createdAt))}</p>
        <p class="body">${escape(message.body)}</p>
        <p class="meta">${message.acknowledgedBy.length ? `Acknowledged by ${escape(message.acknowledgedBy.join(', '))}` : 'Awaiting acknowledgement'}</p>
        ${isUnread(message) ? `<button type="button" data-ack="${escape(message.id)}">Acknowledge</button>` : ''}
        ${canReply(message) ? `<button type="button" data-reply="${escape(message.id)}">Reply to ${escape(message.sender.address === 'operator' ? message.recipient : message.sender.address)}</button>` : ''}
        ${message.projectId ? `<button type="button" data-link="${escape(message.id)}">${message.taskId ? 'Open task' : message.blueprintId ? 'Open blueprint' : 'Open project'}</button>` : ''}
      </article>
    `).join('');
    const reply = this.shadowRoot.querySelector('#reply');
    const target = this.replyTarget();
    reply.style.display = target ? '' : 'none';
    if (target) {
      this.shadowRoot.querySelector('#reply-label').textContent =
        `Reply to ${target.sender.address === 'operator' ? target.recipient : target.sender.address}`;
      const draft = this.drafts?.get(target.id) || '';
      if (reply.elements.body.value !== draft) reply.elements.body.value = draft;
      reply.elements.body.oninput = () => {
        this.drafts ??= new Map();
        this.drafts.set(target.id, reply.elements.body.value);
      };
    }
    for (const button of conversation.querySelectorAll('[data-reply]')) {
      button.onclick = () => {
        this.replyTargetId = button.dataset.reply;
        this.render();
        reply.elements.body.focus();
      };
    }
    for (const button of conversation.querySelectorAll('[data-ack]')) {
      button.onclick = () => void this.acknowledge(button);
    }
    for (const button of conversation.querySelectorAll('[data-link]')) {
      button.onclick = () => this.dispatchEvent(new CustomEvent('message-context', {
        detail: selected.find((message) => message.id === button.dataset.link), bubbles: true, composed: true
      }));
    }
  }

  replyTarget() {
    return this.messages.find((message) => message.id === this.replyTargetId
      && message.threadId === this.threadId && canReply(message));
  }

  setContext(context, label = '') {
    const checkbox = this.shadowRoot.querySelector('[name="attach"]');
    if (JSON.stringify(this.context) !== JSON.stringify(context)) {
      checkbox.checked = false;
    }
    this.context = context;
    checkbox.disabled = !context;
    this.shadowRoot.querySelector('#context-label').textContent = context ? `Attach ${label}` : 'No selection to attach';
  }

  async send(form) {
    const data = Object.fromEntries(new FormData(form));
    const target = form.id === 'reply' ? this.replyTarget() : null;
    if (form.id === 'reply' && !target) return;
    const context = data.attach ? this.context : null;
    const payload = target ? { body: data.body } : {
      recipient: data.recipient, subject: data.subject, body: data.body, ...context
    };
    const signature = JSON.stringify([target?.id, payload]);
    let attempt = this.replyIds.get(form);
    if (attempt?.signature !== signature) {
      attempt = { signature, requestId: crypto.randomUUID() };
      this.replyIds.set(form, attempt);
    }
    const button = form.querySelector('button');
    button.disabled = true;
    try {
      if (target) {
        await api.replyToMessage(target.id, { ...payload, requestId: attempt.requestId });
        if (this.drafts?.get(target.id) === data.body) this.drafts.delete(target.id);
      } else {
        await api.sendMessage({ ...payload, requestId: attempt.requestId });
      }
      if (this.replyIds.get(form) === attempt && (!target || this.replyTarget()?.id === target.id)) {
        form.reset();
        this.replyIds.delete(form);
      }
      this.status('Message sent.');
      void this.refresh();
    } catch (error) {
      this.status(error.message, true);
    } finally {
      button.disabled = false;
    }
  }

  async acknowledge(button) {
    button.disabled = true;
    try {
      await api.acknowledgeMessage(button.dataset.ack);
      if (this.hasError) this.status('');
      void this.refresh();
    } catch (error) {
      this.status(error.message, true);
      button.disabled = false;
    }
  }
}

customElements.define('message-inbox', MessageInbox);
