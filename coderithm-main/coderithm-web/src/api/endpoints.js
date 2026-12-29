import { apiClient } from './client';

export const authApi = {
  register: (payload) => apiClient.post('/api/auth/register', payload).then((r) => r.data),
  login: (payload) => apiClient.post('/api/auth/login', payload).then((r) => r.data),
  refresh: (refreshToken) => apiClient.post('/api/auth/refresh', { refreshToken }).then((r) => r.data),
};

export const repoApi = {
  list: () => apiClient.get('/api/repos').then((r) => r.data),
  get: (id) => apiClient.get(`/api/repos/${id}`).then((r) => r.data),
  create: (payload) => apiClient.post('/api/repos', payload).then((r) => r.data),
  remove: (id) => apiClient.delete(`/api/repos/${id}`).then((r) => r.data),
};

export const ingestionApi = {
  startIngest: (repoId) => apiClient.post(`/api/repos/${repoId}/ingest`).then((r) => r.data),
  startReindex: (repoId) => apiClient.post(`/api/repos/${repoId}/reindex`).then((r) => r.data),
  getStatus: (repoId) => apiClient.get(`/api/repos/${repoId}/status`).then((r) => r.data),
};

export const ragApi = {
  search: (repoId, payload) => apiClient.post(`/api/repos/${repoId}/search`, payload).then((r) => r.data),
  chatBlocking: (repoId, payload) => apiClient.post(`/api/repos/${repoId}/chat`, payload).then((r) => r.data),
  listConversations: (repoId) => apiClient.get(`/api/repos/${repoId}/conversations`).then((r) => r.data),
  getConversation: (repoId, conversationId) =>
    apiClient.get(`/api/repos/${repoId}/conversations/${conversationId}`).then((r) => r.data),
  getChunk: (repoId, chunkId) =>
    apiClient.get(`/api/repos/${repoId}/chunks/${chunkId}`).then((r) => r.data),
};

export const agentApi = {
  run: (payload) => apiClient.post('/api/agent', payload).then((r) => r.data),
  listTools: () => apiClient.get('/api/agent/tools').then((r) => r.data),
  listActions: (repoId) =>
    apiClient.get('/api/agent/actions', { params: repoId ? { repoId } : {} }).then((r) => r.data),
  confirmAction: (actionId) => apiClient.post(`/api/agent/actions/${actionId}/confirm`).then((r) => r.data),
  rejectAction: (actionId, reason) =>
    apiClient.post(`/api/agent/actions/${actionId}/reject`, reason ? { reason } : {}).then((r) => r.data),
  listAuditLogs: (repoId) =>
    apiClient.get('/api/agent/audit-logs', { params: repoId ? { repoId } : {} }).then((r) => r.data),
};

export const healthApi = {
  check: () => apiClient.get('/actuator/health').then((r) => r.data),
};
