import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchAuditRecords, verifyAudit, writeAuditAnchor } from '../api';
import { useAuth } from '../auth-context';
import type { AuditRecord } from '../types';

function formatDateTime(value: string): string {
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
    second: '2-digit',
  });
}

function shortHash(hash: string | null): string {
  if (!hash) {
    return '—';
  }
  return hash.slice(0, 12);
}

function aggregateLabel(record: AuditRecord): string {
  return `${record.aggregateType}:${record.aggregateId.slice(0, 8)}`;
}

export function AuditPage() {
  const { user, loading, canManageCatalog } = useAuth();
  const queryClient = useQueryClient();
  const { data: records, error, isPending } = useQuery({
    queryKey: ['audit'],
    queryFn: fetchAuditRecords,
    enabled: Boolean(user) && canManageCatalog,
  });

  const verifyMutation = useMutation({
    mutationFn: verifyAudit,
  });

  const anchorMutation = useMutation({
    mutationFn: writeAuditAnchor,
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['audit'] });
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
          <p className="eyebrow">Audit</p>
          <h1>Audit log</h1>
          <p>Sign in as a librarian or admin to inspect the hash-chained audit trail.</p>
        </section>
      </main>
    );
  }

  if (!canManageCatalog) {
    return (
      <main className="page">
        <section className="hero">
          <p className="eyebrow">Audit</p>
          <h1>Audit log</h1>
          <p>Librarian or admin role required to view and verify the audit log.</p>
        </section>
      </main>
    );
  }

  const verification = verifyMutation.data;

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Audit</p>
        <h1>Audit log</h1>
        <p>
          Every circulation event is appended to a SHA-256 hash chain (previous hash + canonical record).
          Verify the chain on demand or anchor its head in MinIO.
        </p>
      </section>

      <div className="notifications-summary">
        <button
          type="button"
          className="member-action"
          data-testid="audit-verify-button"
          disabled={verifyMutation.isPending}
          onClick={() => verifyMutation.mutate()}
        >
          {verifyMutation.isPending ? 'Verifying…' : 'Verify integrity'}
        </button>
        <button
          type="button"
          className="member-action"
          data-testid="audit-anchor-button"
          disabled={anchorMutation.isPending}
          onClick={() => anchorMutation.mutate()}
        >
          {anchorMutation.isPending ? 'Writing anchor…' : 'Write MinIO anchor'}
        </button>
      </div>

      {verifyMutation.error && (
        <p className="state error" role="alert" data-testid="audit-verify-error">
          Could not verify audit chain: {verifyMutation.error.message}
        </p>
      )}
      {verification && (
        <p
          className={verification.valid ? 'state success' : 'state error'}
          role="status"
          data-testid="audit-verify-result"
          data-valid={verification.valid ? 'true' : 'false'}
        >
          {verification.valid
            ? `Audit chain is valid across ${verification.recordsChecked} record(s).`
            : `Tampering detected at position ${verification.tamperedPosition} ` +
              `(record ${verification.tamperedRecordId}): ${verification.message}`}
        </p>
      )}

      {anchorMutation.error && (
        <p className="state error" role="alert" data-testid="audit-anchor-error">
          Could not write audit anchor: {anchorMutation.error.message}
        </p>
      )}
      {anchorMutation.isSuccess && (
        <p className="state success" role="status" data-testid="audit-anchor-result">
          Anchor {anchorMutation.data.key} written for {anchorMutation.data.date} with chain head{' '}
          {shortHash(anchorMutation.data.chainHead)} ({anchorMutation.data.recordCount} records).
        </p>
      )}

      {error && <p className="state error">Could not load audit records: {error.message}</p>}
      {!error && isPending && <p className="state">Loading audit records…</p>}

      {records && records.length === 0 && (
        <p className="state" data-testid="audit-empty">
          No audit records yet.
        </p>
      )}

      {records && records.length > 0 && (
        <div className="table-scroll">
          <table className="members-table loans-table" data-testid="audit-table">
            <thead>
              <tr>
                <th>Seq</th>
                <th>Event</th>
                <th>Aggregate</th>
                <th>Actor</th>
                <th>Occurred</th>
                <th>Hash</th>
              </tr>
            </thead>
            <tbody>
              {records.map((record) => (
                <tr key={record.id} data-testid={`audit-row-${record.seq}`}>
                  <td data-testid={`audit-seq-${record.seq}`}>{record.seq}</td>
                  <td data-testid={`audit-event-${record.seq}`}>{record.eventType}</td>
                  <td>{aggregateLabel(record)}</td>
                  <td>{record.actor}</td>
                  <td>{formatDateTime(record.occurredAt)}</td>
                  <td title={`${record.prevHash} → ${record.hash}`}>
                    <code>{shortHash(record.hash)}</code>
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
