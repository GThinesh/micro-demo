import { useQuery } from '@tanstack/react-query';
import { fetchMyProfile } from '../api';
import { useAuth } from '../auth-context';

export function ProfilePage() {
  const { user, loading } = useAuth();
  const { data: member, error, isPending } = useQuery({
    queryKey: ['member', 'me', user?.profile.sub],
    queryFn: fetchMyProfile,
    enabled: Boolean(user),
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
          <p className="eyebrow">Members</p>
          <h1>Your profile</h1>
          <p>Sign in to view your member profile.</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Members</p>
        <h1>Your profile</h1>
        <p>Contact details are decrypted through Vault Transit for authorized readers only.</p>
      </section>

      {error && <p className="state error">Could not load your profile: {error.message}</p>}
      {!error && isPending && <p className="state">Loading profile…</p>}

      {member && (
        <article className="profile-card">
          <h2 data-testid="profile-display-name">{member.displayName}</h2>
          <p className="profile-username">
            Username <code data-testid="profile-username">{member.username}</code>
            <span
              className={`member-status status-${member.status.toLowerCase()}`}
              data-testid="profile-status"
            >
              {member.status}
            </span>
          </p>
          <dl className="facts">
            <div>
              <dt>Email</dt>
              <dd data-testid="profile-email">{member.email}</dd>
            </div>
            <div>
              <dt>Phone</dt>
              <dd data-testid="profile-phone">{member.phone}</dd>
            </div>
            <div>
              <dt>Address</dt>
              <dd data-testid="profile-address">{member.address}</dd>
            </div>
          </dl>
        </article>
      )}
    </main>
  );
}
