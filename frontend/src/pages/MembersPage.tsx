import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMembers, reactivateMember, suspendMember } from '../api';
import { useAuth } from '../auth-context';
import type { Member } from '../types';

export function MembersPage() {
  const { user, loading, canManageMembers } = useAuth();
  const queryClient = useQueryClient();
  const allowed = Boolean(user) && canManageMembers;

  const { data: members, error, isPending } = useQuery({
    queryKey: ['members'],
    queryFn: fetchMembers,
    enabled: allowed,
  });

  const refresh = async () => {
    await queryClient.invalidateQueries({ queryKey: ['members'] });
    await queryClient.invalidateQueries({ queryKey: ['member', 'me'] });
  };

  const suspend = useMutation({ mutationFn: suspendMember, onSuccess: refresh });
  const reactivate = useMutation({ mutationFn: reactivateMember, onSuccess: refresh });
  const busy = suspend.isPending || reactivate.isPending;
  const actionError = suspend.error ?? reactivate.error;

  if (loading) {
    return (
      <main className="page">
        <p className="state">Checking session…</p>
      </main>
    );
  }

  if (!allowed) {
    return (
      <main className="page">
        <section className="hero">
          <p className="eyebrow">Librarian tools</p>
          <h1>Members</h1>
          <p>{user ? 'Librarian or admin access is required to manage members.' : 'Sign in as a librarian to manage members.'}</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Librarian tools</p>
        <h1>Members</h1>
        <p>Review member accounts and suspend or reactivate access.</p>
      </section>

      {actionError && (
        <p className="state error" role="alert">
          Could not update member: {actionError.message}
        </p>
      )}

      {error && <p className="state error">Could not load members: {error.message}</p>}
      {!error && isPending && <p className="state">Loading members…</p>}

      {members && (
        <div className="table-scroll">
          <table className="members-table">
            <thead>
              <tr>
                <th>Username</th>
                <th>Name</th>
                <th>Status</th>
                <th>Email</th>
                <th>Phone</th>
                <th>Address</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {members.map((member: Member) => (
                <tr key={member.id} data-testid={`member-row-${member.username}`}>
                  <td><code>{member.username}</code></td>
                  <td>{member.displayName}</td>
                  <td>
                    <span
                      className={`member-status status-${member.status.toLowerCase()}`}
                      data-testid={`member-status-${member.username}`}
                    >
                      {member.status}
                    </span>
                  </td>
                  <td>{member.email}</td>
                  <td>{member.phone}</td>
                  <td>{member.address}</td>
                  <td className="member-actions">
                    {member.status === 'SUSPENDED' ? (
                      <button
                        type="button"
                        className="member-action"
                        aria-label={`Reactivate ${member.username}`}
                        disabled={busy}
                        onClick={() => reactivate.mutate(member.id)}
                      >
                        Reactivate
                      </button>
                    ) : (
                      <button
                        type="button"
                        className="member-action danger"
                        aria-label={`Suspend ${member.username}`}
                        disabled={busy}
                        onClick={() => suspend.mutate(member.id)}
                      >
                        Suspend
                      </button>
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
