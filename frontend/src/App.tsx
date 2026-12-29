import { useEffect, useState } from 'react';
import { completeLogin, displayName, primaryRole } from './auth';
import { AuthProvider, useAuth } from './auth-context';
import { navigate, usePathname } from './navigation';
import { BookDetailPage } from './pages/BookDetailPage';
import { CatalogPage } from './pages/CatalogPage';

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

function AppRoutes() {
  const pathname = usePathname();
  if (pathname === '/callback') {
    return <CallbackPage />;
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
          <a
            href="/"
            onClick={(event) => {
              event.preventDefault();
              navigate('/');
            }}
          >
            micro-demo Library
          </a>
          <AuthControls />
        </header>
        <AppRoutes />
      </div>
    </AuthProvider>
  );
}
