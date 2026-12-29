import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMyFines, payFine } from '../api';
import { useAuth } from '../auth-context';
import type { Fine } from '../types';

export function formatInr(amount: number): string {
  return `₹${Number(amount).toLocaleString('en-IN')}`;
}

function fineTitle(fine: Fine): string {
  return `Book ${fine.bookId.slice(0, 8)} · Loan ${fine.loanId.slice(0, 8)}`;
}

export function FinesPage() {
  const { user, loading } = useAuth();
  const queryClient = useQueryClient();
  const { data, error, isPending } = useQuery({
    queryKey: ['fines'],
    queryFn: fetchMyFines,
    enabled: Boolean(user),
  });

  const payMutation = useMutation({
    mutationFn: (fine: Fine) => payFine(fine.id),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['fines'] });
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
          <p className="eyebrow">Fines</p>
          <h1>Your fines</h1>
          <p>Sign in to view and pay your overdue fines.</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Fines</p>
        <h1>Your fines</h1>
        <p>Overdue days accrue at ₹5 per day per item. Paying clears the fine balance.</p>
      </section>

      {payMutation.isSuccess && (
        <p className="state success" role="status" data-testid="fines-status">
          Fine paid. Outstanding balance {formatInr(data?.totalOutstanding ?? 0)}.
        </p>
      )}
      {payMutation.error && (
        <p className="state error" role="alert" data-testid="fines-error">
          Could not pay the fine: {payMutation.error.message}
        </p>
      )}
      {error && <p className="state error">Could not load your fines: {error.message}</p>}
      {!error && isPending && <p className="state">Loading fines…</p>}

      {data && (
        <>
          <div className="fines-summary">
            <p className="fines-total" data-testid="fines-total">
              Outstanding: {formatInr(data.totalOutstanding)}
            </p>
            {data.delinquent && (
              <p className="state error" data-testid="fines-delinquent-notice">
                Your unpaid balance exceeds {formatInr(data.delinquencyThreshold)}; your account is DELINQUENT and
                borrowing is blocked until a librarian reactivates you.
              </p>
            )}
          </div>

          {data.fines.length === 0 && (
            <p className="state" data-testid="fines-empty">
              No fines. You are in good standing.
            </p>
          )}

          {data.fines.length > 0 && (
            <div className="table-scroll">
              <table className="members-table fines-table">
                <thead>
                  <tr>
                    <th>Loan</th>
                    <th>Overdue days</th>
                    <th>Rate/day</th>
                    <th>Accrued</th>
                    <th>Paid</th>
                    <th>Outstanding</th>
                    <th>Status</th>
                    <th>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {data.fines.map((fine) => (
                    <tr key={fine.id} data-testid={`fine-row-${fine.id}`}>
                      <td>{fineTitle(fine)}</td>
                      <td data-testid={`fine-days-${fine.id}`}>{fine.accruedDays}</td>
                      <td>{formatInr(fine.dailyRate)}</td>
                      <td>{formatInr(fine.accruedAmount)}</td>
                      <td>{formatInr(fine.paidAmount)}</td>
                      <td data-testid={`fine-outstanding-${fine.id}`}>{formatInr(fine.outstanding)}</td>
                      <td>
                        <span
                          className={`member-status status-${fine.status.toLowerCase()}`}
                          data-testid={`fine-status-${fine.id}`}
                        >
                          {fine.status}
                        </span>
                      </td>
                      <td className="member-actions">
                        {fine.status === 'UNPAID' && fine.outstanding > 0 ? (
                          <button
                            type="button"
                            className="member-action"
                            data-testid={`fine-pay-${fine.id}`}
                            aria-label={`Pay fine for ${fineTitle(fine)}`}
                            disabled={payMutation.isPending}
                            onClick={() => payMutation.mutate(fine)}
                          >
                            Pay {formatInr(fine.outstanding)}
                          </button>
                        ) : (
                          <span className="loan-returned-at">Paid</span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </main>
  );
}
