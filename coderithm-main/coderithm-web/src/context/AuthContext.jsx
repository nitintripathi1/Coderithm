import { createContext, useContext, useEffect, useState } from 'react';
import { authApi } from '../api/endpoints';
import { clearStoredAuth, getStoredAuth, setStoredAuth } from '../api/client';

const AuthContext = createContext(null);

export function AuthProvider({ children }) {
  const [auth, setAuth] = useState(() => getStoredAuth());

  useEffect(() => {
    const onUpdated = (e) => setAuth(e.detail);
    const onCleared = () => setAuth(null);
    window.addEventListener('coderithm:auth-updated', onUpdated);
    window.addEventListener('coderithm:auth-cleared', onCleared);
    return () => {
      window.removeEventListener('coderithm:auth-updated', onUpdated);
      window.removeEventListener('coderithm:auth-cleared', onCleared);
    };
  }, []);

  const login = async (email, password) => {
    const data = await authApi.login({ email, password });
    setStoredAuth(data);
    setAuth(data);
    return data;
  };

  const register = async (email, password, fullName) => {
    const data = await authApi.register({ email, password, fullName });
    setStoredAuth(data);
    setAuth(data);
    return data;
  };

  const logout = () => {
    clearStoredAuth();
    setAuth(null);
  };

  return (
    <AuthContext.Provider
      value={{
        auth,
        user: auth?.user ?? null,
        isAuthenticated: Boolean(auth?.accessToken),
        login,
        register,
        logout,
      }}
    >
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error('useAuth must be used inside AuthProvider');
  }
  return ctx;
}
