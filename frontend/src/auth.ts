import { User, UserManager, WebStorageStateStore } from 'oidc-client-ts';

const origin = window.location.origin;

export const userManager = new UserManager({
  authority: `${origin}/auth/realms/library`,
  client_id: 'library-spa',
  redirect_uri: `${origin}/callback`,
  post_logout_redirect_uri: `${origin}/`,
  response_type: 'code',
  scope: 'openid profile email',
  userStore: new WebStorageStateStore({ store: window.sessionStorage }),
  automaticSilentRenew: false,
});

let callbackPromise: Promise<User> | null = null;

export function completeLogin(): Promise<User> {
  if (!callbackPromise) {
    callbackPromise = userManager.signinRedirectCallback();
  }
  return callbackPromise;
}

export function rolesOf(user: User | null): string[] {
  if (!user) {
    return [];
  }
  const realmAccess = user.profile.realm_access as { roles?: unknown } | undefined;
  const roles = realmAccess?.roles;
  return Array.isArray(roles) ? roles.filter((role): role is string => typeof role === 'string') : [];
}

const APP_ROLES = ['admin', 'librarian', 'member'] as const;

export function primaryRole(roles: string[]): string {
  return APP_ROLES.find((role) => roles.includes(role)) ?? 'member';
}

export function canManageCatalog(roles: string[]): boolean {
  return roles.includes('librarian') || roles.includes('admin');
}

export async function accessToken(): Promise<string | null> {
  const user = await userManager.getUser();
  return user?.access_token ?? null;
}

export function displayName(user: User): string {
  const preferredUsername = user.profile.preferred_username;
  if (typeof preferredUsername === 'string' && preferredUsername.length > 0) {
    return preferredUsername;
  }
  return user.profile.sub;
}
