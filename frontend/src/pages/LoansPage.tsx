import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMyLoans, returnLoan } from '../api';
import { useAuth } from '../auth-context';
import type { Loan } from '../types';

function formatDate(value: string | null): string {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}

function loanTitle(loan: Loan): string {
  return loan.bookTitle ?? `Book ${loan.bookId.slice(0, 8)}`;
}

export function LoansPage() {
  const { user, loading, canManageCatalog } = useAuth();
  const queryClient = useQueryClient();
  const { data: loans, error, isPending } = useQuery({
    queryKey: ['loans'],
    queryFn: fetchMyLoans,
    enabled: Boolean(user),
  });

  const returnMutation = useMutation({
    mutationFn: (loan: Loan) => returnLoan(loan.id),
    onSuccess: async (returned) => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['loans'] }),
        queryClient.invalidateQueries({ queryKey: ['book', returned.bookId] }),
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
          <h1>My loans</h1>
          <p>Sign in to view your loans and return borrowed books.</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Circulation</p>
        <h1>My loans</h1>
        <p>
          {canManageCatalog
            ? 'All member loans; return a book to close its loan and release the copy.'
            : 'Books you have borrowed with their due dates; return a book to release its copy.'}
        </p>
      </section>

      {returnMutation.error && (
        <p className="state error" role="alert">
          Could not return the book: {returnMutation.error.message}
        </p>
      )}

      {error && <p className="state error">Could not load your loans: {error.message}</p>}
      {!error && isPending && <p className="state">Loading loans…</p>}

      {loans && loans.length === 0 && <p className="state">No loans yet. Borrow a book from the catalog.</p>}

      {loans && loans.length > 0 && (
        <div className="table-scroll">
          <table className="members-table loans-table">
            <thead>
              <tr>
                <th>Book</th>
                <th>Borrowed</th>
                <th>Due</th>
                <th>Status</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {loans.map((loan) => (
                <tr key={loan.id} data-testid={`loan-row-${loan.id}`}>
                  <td>
                    <span className="loan-book-title" data-testid={`loan-title-${loan.id}`}>
                      {loanTitle(loan)}
                    </span>
                    {loan.bookAuthor && <span className="loan-book-author">{loan.bookAuthor}</span>}
                  </td>
                  <td>{formatDate(loan.borrowedAt)}</td>
                  <td data-testid={`loan-due-${loan.id}`}>{formatDate(loan.dueAt)}</td>
                  <td>
                    <span
                      className={`member-status status-${loan.status.toLowerCase()}`}
                      data-testid={`loan-status-${loan.id}`}
                    >
                      {loan.status}
                    </span>
                  </td>
                  <td className="member-actions">
                    {loan.status === 'ACTIVE' ? (
                      <button
                        type="button"
                        className="member-action"
                        aria-label={`Return ${loanTitle(loan)}`}
                        disabled={returnMutation.isPending}
                        onClick={() => returnMutation.mutate(loan)}
                      >
                        Return
                      </button>
                    ) : (
                      <span className="loan-returned-at">Returned {formatDate(loan.returnedAt)}</span>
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
