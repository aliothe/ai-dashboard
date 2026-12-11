/**
 * Live Server-Sent Events client connected to /ui/api/events with automatic reconnect tracking.
 */
export class DashboardEventClient extends EventTarget {
  constructor(url = '/ui/api/events') {
    super();
    this._url = url;
    this._source = null;
    this._connected = false;
  }

  connect() {
    if (this._source) {
      this._source.close();
    }
    const source = new EventSource(this._url);
    this._source = source;

    source.onopen = () => {
      this._setConnected(true);
    };

    source.onmessage = (msg) => {
      try {
        const event = JSON.parse(msg.data);
        if (event.type === 'stream.connected') {
          this._setConnected(true);
          return;
        }
        if (event.type === 'stream.heartbeat') {
          return;
        }
        this.dispatchEvent(new CustomEvent('dashboard-event', { detail: event }));
      } catch (err) {
        console.error('Failed to parse SSE event:', err);
      }
    };

    source.onerror = () => {
      this._setConnected(false);
    };
  }

  disconnect() {
    if (this._source) {
      this._source.close();
      this._source = null;
    }
    this._setConnected(false);
  }

  _setConnected(value) {
    if (this._connected !== value) {
      this._connected = value;
      this.dispatchEvent(new CustomEvent('connection-change', { detail: { connected: value } }));
    }
  }
}
