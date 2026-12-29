import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import type { User } from 'oidc-client-ts';
import { canManageCatalog, rolesOf, userManager } from './auth';

export interface AuthState {
  user: User | null;
  loading: boolean;
  roles: string[];
  canManageCatalog: boolean;
  canManageMembers: boolean;
  signIn: () => Promise<void>;
  signOut: () => Promise<void>;
}

const AuthContext = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let active = true;
    let eventSeen = false;

    const onUserLoaded = (loaded: User) => {
      eventSeen = true;
      setUser(loaded);
      setLoading(false);
    };
    const clearUser = () => {
      eventSeen = true;
      setUser(null);
      setLoading(false);
    };
    const onUserUnloaded = clearUser;
    const onSignedOut = clearUser;
    const onTokenExpired = clearUser;

    userManager.events.addUserLoaded(onUserLoaded);
    userManager.events.addUserUnloaded(onUserUnloaded);
    userManager.events.addUserSignedOut(onSignedOut);
    userManager.events.addAccessTokenExpired(onTokenExpired);

    userManager
      .getUser()
      .then((stored) => {
        if (active && !eventSeen) {
          setUser(stored);
        }
      })
      .catch(() => {
        if (active && !eventSeen) {
          setUser(null);
        }
      })
      .finally(() => {
        if (active && !eventSeen) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
      userManager.events.removeUserLoaded(onUserLoaded);
      userManager.events.removeUserUnloaded(onUserUnloaded);
      userManager.events.removeUserSignedOut(onSignedOut);
      userManager.events.removeAccessTokenExpired(onTokenExpired);
    };
  }, []);

  const value = useMemo<AuthState>(() => {
    const roles = rolesOf(user);
    return {
      user,
      loading,
      roles,
      canManageCatalog: canManageCatalog(roles),
      canManageMembers: canManageCatalog(roles),
      signIn: async () => {
        await userManager.signinRedirect();
      },
      signOut: async () => {
        await userManager.signoutRedirect();
      },
    };
  }, [user, loading]);

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthState {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
}
