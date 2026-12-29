import { getStoredAuth, refreshAccessToken } from './client';

const API_BASE = import.meta.env.VITE_API_BASE_URL || '';

/**
 * Streams POST /api/chat over Server-Sent Events using fetch + ReadableStream
 * so Bearer JWT headers and JSON payloads are supported natively.
 */
export async function streamRagChat({
  payload,
  signal,
  onToken,
  onCitations,
  onDone,
  onError,
}) {
  const executeFetch = async (accessToken) =>
    fetch(`${API_BASE}/api/chat`, {
      method: 'POST',
      signal,
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        Authorization: `Bearer ${accessToken}`,
      },
      body: JSON.stringify(payload),
    });

  let auth = getStoredAuth();
  if (!auth?.accessToken) {
    throw new Error('Authentication required');
  }

  let response = await executeFetch(auth.accessToken);
  if (response.status === 401) {
    const refreshed = await refreshAccessToken();
    response = await executeFetch(refreshed.accessToken);
  }

  if (!response.ok) {
    let errorMessage = `HTTP ${response.status} error during streaming chat`;
    try {
      const errorJson = await response.json();
      if (errorJson?.message) {
        errorMessage = errorJson.message;
      }
    } catch {
      // Keep status message fallback
    }
    throw new Error(errorMessage);
  }

  const reader = response.body?.getReader();
  if (!reader) {
    throw new Error('Streaming response body is unavailable');
  }

  const decoder = new TextDecoder('utf-8');
  let buffer = '';

  const processFrame = (rawFrame) => {
    const lines = rawFrame.split(/\r?\n/);
    let eventName = 'message';
    const dataLines = [];

    for (const line of lines) {
      if (!line || line.startsWith(':')) {
        continue;
      }
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }

    if (dataLines.length === 0) {
      return;
    }

    const dataText = dataLines.join('\n');
    let parsed;
    try {
      parsed = JSON.parse(dataText);
    } catch {
      parsed = dataText;
    }

    if (eventName === 'token') {
      onToken?.(parsed?.text ?? '');
    } else if (eventName === 'citations') {
      onCitations?.(parsed);
    } else if (eventName === 'done') {
      onDone?.(parsed);
    } else if (eventName === 'error') {
      onError?.(parsed?.message || 'Chat streaming encountered an error');
    }
  };

  while (true) {
    const { done, value } = await reader.read();
    if (done) {
      break;
    }
    buffer += decoder.decode(value, { stream: true });
    const frames = buffer.split(/\r?\n\r?\n/);
    buffer = frames.pop() || '';
    for (const frame of frames) {
      if (frame.trim()) {
        processFrame(frame);
      }
    }
  }

  if (buffer.trim()) {
    processFrame(buffer);
  }
}
