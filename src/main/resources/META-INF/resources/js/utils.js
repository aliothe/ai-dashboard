/**
 * Shared pure formatting utilities for Web Components.
 */

export function escapeHtml(value) {
  if (value === null || value === undefined) {
    return '';
  }
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');
}

export function formatTime(isoString) {
  if (!isoString) {
    return '';
  }
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return isoString;
  }
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

export function statusLabel(status) {
  switch (status) {
    case 'TODO': return 'To do';
    case 'IN_PROGRESS': return 'In progress';
    case 'IN_REVIEW': return 'In review';
    case 'BLOCKED': return 'Blocked';
    case 'DONE': return 'Done';
    case 'CANCELLED': return 'Cancelled';
    default: return status || '';
  }
}
