import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { collectHold, fetchMyHolds } from '../api';
import { useAuth } from '../auth-context';
import type { Hold } from '../types';

function formatDateTime(value: string | null): string {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return date.toLocaleString(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function holdTitle(hold: Hold): string {
  return hold.bookTitle ?? `Book ${hold.bookId.slice(0, 8)}`;
}

export function HoldsPage() {
  const { user, loading, canManageCatalog } = useAuth();
  const queryClient = useQueryClient();
  const { data: holds, error, isPending } = useQuery({
    queryKey: ['holds'],
    queryFn: fetchMyHolds,
    enabled: Boolean(user),
  });

  const collectMutation = useMutation({
    mutationFn: (hold: Hold) => collectHold(hold.id),
    onSuccess: async (loan) => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['holds'] }),
        queryClient.invalidateQueries({ queryKey: ['loans'] }),
        queryClient.invalidateQueries({ queryKey: ['book', loan.bookId] }),
        queryClient.invalidateQueries({ queryKey: ['books'] }),
      ]);
    },
  });

  if (loading) {
    return (
      <main className="page">
        <p className="state">Checking session…</p>
      </main>
    );
  }

  if (!user) {
    return (
      <main className="page">
        <section className="hero">
          <p className="eyebrow">Circulation</p>
          <h1>My holds</h1>
          <p>Sign in to view your holds and collect a ready copy.</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Circulation</p>
        <h1>My holds</h1>
        <p>
          {canManageCatalog
            ? 'All member holds in FIFO order; collect a READY hold to convert it into a loan.'
            : 'Your place in the waitlist for titles whose copies are all on loan; a READY hold can be collected.'}
        </p>
      </section>

      {collectMutation.error && (
        <p className="state error" role="alert" data-testid="hold-collect-error">
          Could not collect the hold: {collectMutation.error.message}
        </p>
      )}
      {collectMutation.isSuccess && (
        <p className="state success" role="status" data-testid="hold-collect-status">
          Hold collected into a loan. Due {formatDateTime(collectMutation.data.dueAt)}.
        </p>
      )}

      {error && <p className="state error">Could not load your holds: {error.message}</p>}
      {!error && isPending && <p className="state">Loading holds…</p>}

      {holds && holds.length === 0 && (
        <p className="state" data-testid="holds-empty">
          No holds yet. Place a hold on a book whose copies are all on loan.
        </p>
      )}

      {holds && holds.length > 0 && (
        <div className="table-scroll">
          <table className="members-table loans-table" data-testid="holds-table">
            <thead>
              <tr>
                <th>Book</th>
                <th>Status</th>
                <th>Queue position</th>
                <th>Pickup by</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {holds.map((hold) => (
                <tr key={hold.id} data-testid={`hold-row-${hold.id}`}>
                  <td>
                    <span className="loan-book-title" data-testid={`hold-title-${hold.id}`}>
                      {holdTitle(hold)}
                    </span>
                    {hold.bookAuthor && <span className="loan-book-author">{hold.bookAuthor}</span>}
                  </td>
                  <td>
                    <span
                      className={`member-status status-${hold.status.toLowerCase()}`}
                      data-testid={`hold-status-${hold.id}`}
                    >
                      {hold.status}
                    </span>
                  </td>
                  <td data-testid={`hold-position-${hold.id}`}>
                    {hold.status === 'WAITING' && hold.position != null ? `Position ${hold.position}` : '—'}
                  </td>
                  <td data-testid={`hold-expires-${hold.id}`}>
                    {hold.status === 'READY' ? formatDateTime(hold.expiresAt) : '—'}
                  </td>
                  <td className="member-actions">
                    {hold.status === 'READY' ? (
                      <button
                        type="button"
                        className="member-action"
                        data-testid={`hold-collect-${hold.id}`}
                        aria-label={`Collect ${holdTitle(hold)}`}
                        disabled={collectMutation.isPending}
                        onClick={() => collectMutation.mutate(hold)}
                      >
                        Collect
                      </button>
                    ) : hold.status === 'FULFILLED' ? (
                      <span className="loan-returned-at">Collected {formatDateTime(hold.collectedAt)}</span>
                    ) : hold.status === 'EXPIRED' ? (
                      <span className="loan-returned-at">Expired</span>
                    ) : (
                      <span className="loan-returned-at">Waiting</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </main>
  );
}
