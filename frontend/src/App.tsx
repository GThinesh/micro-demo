import { useEffect, useState } from 'react';
import { completeLogin, displayName, primaryRole } from './auth';
import { AuthProvider, useAuth } from './auth-context';
import { navigate, usePathname } from './navigation';
import { AuditPage } from './pages/AuditPage';
import { BookDetailPage } from './pages/BookDetailPage';
import { CatalogPage } from './pages/CatalogPage';
import { FinesPage } from './pages/FinesPage';
import { HoldsPage } from './pages/HoldsPage';
import { LoansPage } from './pages/LoansPage';
import { MembersPage } from './pages/MembersPage';
import { NotificationsPage } from './pages/NotificationsPage';
import { ProfilePage } from './pages/ProfilePage';

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

function AuthControls() {
  const { user, loading, roles, signIn, signOut } = useAuth();

  if (loading) {
    return <span className="auth-status">Checking session…</span>;
  }

  if (!user) {
    return (
      <button type="button" className="auth-button" onClick={() => void signIn()}>
        Sign in
      </button>
    );
  }

  return (
    <div className="auth-session">
      <span className="auth-identity">
        <span className="auth-user" data-testid="auth-user">
          {displayName(user)}
        </span>
        <span className="auth-role" data-testid="auth-role">
          {primaryRole(roles)}
        </span>
      </span>
      <button type="button" className="auth-button" onClick={() => void signOut()}>
        Sign out
      </button>
    </div>
  );
}

function CallbackPage() {
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    completeLogin()
      .then(() => {
        if (active) {
          navigate('/');
        }
      })
      .catch((reason: unknown) => {
        if (active) {
          setError(reason instanceof Error ? reason.message : 'Sign-in could not be completed');
        }
      });
    return () => {
      active = false;
    };
  }, []);

  return (
    <main className="page">
      {error ? (
        <>
          <p className="state error">Could not complete sign-in: {error}</p>
          <button type="button" className="auth-button" onClick={() => navigate('/')}>
            Return to catalog
          </button>
        </>
      ) : (
        <p className="state">Completing sign-in…</p>
      )}
    </main>
  );
}

function NavLinks() {
  const { user, canManageMembers } = useAuth();
  return (
    <nav className="site-nav" aria-label="Primary">
      <a
        href="/"
        onClick={(event) => {
          event.preventDefault();
          navigate('/');
        }}
      >
        Catalog
      </a>
      {user && (
        <a
          href="/loans"
          onClick={(event) => {
            event.preventDefault();
            navigate('/loans');
          }}
        >
          My loans
        </a>
      )}
      {user && (
        <a
          href="/holds"
          onClick={(event) => {
            event.preventDefault();
            navigate('/holds');
          }}
        >
          Holds
        </a>
      )}
      {user && (
        <a
          href="/fines"
          onClick={(event) => {
            event.preventDefault();
            navigate('/fines');
          }}
        >
          Fines
        </a>
      )}
      {user && (
        <a
          href="/notifications"
          onClick={(event) => {
            event.preventDefault();
            navigate('/notifications');
          }}
        >
          Notifications
        </a>
      )}
      {user && (
        <a
          href="/profile"
          onClick={(event) => {
            event.preventDefault();
            navigate('/profile');
          }}
        >
          Profile
        </a>
      )}
      {user && canManageMembers && (
        <a
          href="/members"
          onClick={(event) => {
            event.preventDefault();
            navigate('/members');
          }}
        >
          Members
        </a>
      )}
      {user && canManageMembers && (
        <a
          href="/audit"
          onClick={(event) => {
            event.preventDefault();
            navigate('/audit');
          }}
        >
          Audit
        </a>
      )}
    </nav>
  );
}

function AppRoutes() {
  const pathname = usePathname();
  if (pathname === '/callback') {
    return <CallbackPage />;
  }
  if (pathname === '/profile') {
    return <ProfilePage />;
  }
  if (pathname === '/loans') {
    return <LoansPage />;
  }
  if (pathname === '/holds') {
    return <HoldsPage />;
  }
  if (pathname === '/fines') {
    return <FinesPage />;
  }
  if (pathname === '/notifications') {
    return <NotificationsPage />;
  }
  if (pathname === '/members') {
    return <MembersPage />;
  }
  if (pathname === '/audit') {
    return <AuditPage />;
  }
  const detailMatch = /^\/books\/([^/]+)$/.exec(pathname);
  const bookId = detailMatch ? safeDecode(detailMatch[1]) : null;
  return bookId ? <BookDetailPage id={bookId} /> : <CatalogPage />;
}

export function App() {
  return (
    <AuthProvider>
      <div className="app">
        <header className="site-header">
          <div className="site-brand">
            <a
              href="/"
              onClick={(event) => {
                event.preventDefault();
                navigate('/');
              }}
            >
              micro-demo Library
            </a>
            <NavLinks />
          </div>
          <AuthControls />
        </header>
        <AppRoutes />
      </div>
    </AuthProvider>
  );
}
