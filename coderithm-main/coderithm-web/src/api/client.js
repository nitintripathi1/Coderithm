import axios from 'axios';

const AUTH_STORAGE_KEY = 'coderithm_auth';

export function getStoredAuth() {
  try {
    const raw = localStorage.getItem(AUTH_STORAGE_KEY);
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

export function setStoredAuth(auth) {
  if (!auth) {
    localStorage.removeItem(AUTH_STORAGE_KEY);
    return;
  }
  localStorage.setItem(AUTH_STORAGE_KEY, JSON.stringify(auth));
}

export function clearStoredAuth() {
  localStorage.removeItem(AUTH_STORAGE_KEY);
}

const API_BASE = import.meta.env.VITE_API_BASE_URL || '';

export const apiClient = axios.create({
  baseURL: API_BASE,
  timeout: 60000,
  headers: {
    'Content-Type': 'application/json',
  },
});

let refreshPromise = null;

export async function refreshAccessToken() {
  if (refreshPromise) {
    return refreshPromise;
  }

  const current = getStoredAuth();
  if (!current?.refreshToken) {
    clearStoredAuth();
    throw new Error('No refresh token available');
  }

  refreshPromise = axios
    .post(`${API_BASE}/api/auth/refresh`, { refreshToken: current.refreshToken })
    .then((res) => {
      setStoredAuth(res.data);
      window.dispatchEvent(new CustomEvent('coderithm:auth-updated', { detail: res.data }));
      return res.data;
    })
    .catch((err) => {
      clearStoredAuth();
      window.dispatchEvent(new CustomEvent('coderithm:auth-cleared'));
      throw err;
    })
    .finally(() => {
      refreshPromise = null;
    });

  return refreshPromise;
}

apiClient.interceptors.request.use((config) => {
  const auth = getStoredAuth();
  if (auth?.accessToken && !config.headers.Authorization) {
    config.headers.Authorization = `Bearer ${auth.accessToken}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  async (error) => {
    const original = error.config;
    if (
      error.response?.status === 401 &&
      original &&
      !original._retry &&
      !original.url?.includes('/api/auth/login') &&
      !original.url?.includes('/api/auth/register') &&
      !original.url?.includes('/api/auth/refresh')
    ) {
      original._retry = true;
      try {
        const refreshed = await refreshAccessToken();
        original.headers.Authorization = `Bearer ${refreshed.accessToken}`;
        return apiClient(original);
      } catch (refreshErr) {
        return Promise.reject(refreshErr);
      }
    }
    return Promise.reject(error);
  }
);

export function formatApiError(err, fallback = 'Request failed') {
  if (err?.response?.data) {
    const data = err.response.data;
    if (Array.isArray(data.fieldErrors) && data.fieldErrors.length > 0) {
      return data.fieldErrors.map((f) => `${f.field}: ${f.message}`).join(' • ');
    }
    if (data.message) {
      const retryAfter = err.response.headers?.['retry-after'];
      return retryAfter ? `${data.message} (Retry after ${retryAfter}s)` : data.message;
    }
  }
  if (err?.message) {
    return err.message;
  }
  return fallback;
}
