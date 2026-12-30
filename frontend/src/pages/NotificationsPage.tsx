import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMyNotifications, markAllNotificationsRead, markNotificationRead } from '../api';
import { useAuth } from '../auth-context';
import type { Notification } from '../types';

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
  });
}

const EVENT_LABELS: Record<string, string> = {
  'fine.accrued': 'Fine accrued',
  'fine.paid': 'Fine paid',
  'fine.delinquent': 'Delinquent',
  'loan.borrowed': 'Borrowed',
  'loan.returned': 'Returned',
  'hold.ready': 'Hold ready',
  'hold.expired': 'Hold expired',
};

function eventLabel(eventType: string): string {
  return EVENT_LABELS[eventType] ?? eventType;
}

export function NotificationsPage() {
  const { user, loading } = useAuth();
  const queryClient = useQueryClient();
  const { data, error, isPending } = useQuery({
    queryKey: ['notifications'],
    queryFn: fetchMyNotifications,
    enabled: Boolean(user),
  });

  const readMutation = useMutation({
    mutationFn: (notification: Notification) => markNotificationRead(notification.id),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['notifications'] });
    },
  });

  const readAllMutation = useMutation({
    mutationFn: markAllNotificationsRead,
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['notifications'] });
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
          <p className="eyebrow">Notifications</p>
          <h1>Your notifications</h1>
          <p>Sign in to view updates about your loans, returns and fines.</p>
        </section>
      </main>
    );
  }

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">Notifications</p>
        <h1>Your notifications</h1>
        <p>Updates about your loans, returns and fines, newest first. Emails are delivered to Mailpit.</p>
      </section>

      {readAllMutation.isSuccess && (
        <p className="state success" role="status" data-testid="notifications-status">
          Marked {readAllMutation.data.updated} notification{readAllMutation.data.updated === 1 ? '' : 's'} as read.
        </p>
      )}
      {readMutation.isSuccess && (
        <p className="state success" role="status" data-testid="notifications-status">
          Notification marked as read.
        </p>
      )}
      {(readAllMutation.error || readMutation.error) && (
        <p className="state error" role="alert" data-testid="notifications-error">
          Could not update notifications: {(readAllMutation.error ?? readMutation.error)?.message}
        </p>
      )}
      {error && <p className="state error">Could not load your notifications: {error.message}</p>}
      {!error && isPending && <p className="state">Loading notifications…</p>}

      {data && (
        <>
          <div className="notifications-summary">
            <p className="notifications-unread" data-testid="notifications-unread-count">
              Unread: {data.unreadCount}
            </p>
            <button
              type="button"
              className="member-action"
              data-testid="notifications-mark-all"
              disabled={data.unreadCount === 0 || readAllMutation.isPending}
              onClick={() => readAllMutation.mutate()}
            >
              Mark all read
            </button>
          </div>

          {data.notifications.length === 0 && (
            <p className="state" data-testid="notifications-empty">
              No notifications yet. Borrow or return a book, or accrue a fine, to see updates here.
            </p>
          )}

          {data.notifications.length > 0 && (
            <ul className="notification-list" data-testid="notifications-list">
              {data.notifications.map((notification) => (
                <li
                  key={notification.id}
                  className={notification.unread ? 'notification-item unread' : 'notification-item'}
                  data-testid={`notification-${notification.id}`}
                  data-unread={notification.unread ? 'true' : 'false'}
                >
                  <div className="notification-head">
                    <span className="notification-type">{eventLabel(notification.eventType)}</span>
                    <time dateTime={notification.createdAt}>{formatDateTime(notification.createdAt)}</time>
                  </div>
                  <h2 data-testid={`notification-title-${notification.id}`}>{notification.title}</h2>
                  <p className="notification-body">{notification.body}</p>
                  <div className="notification-foot">
                    <span className="notification-email" data-testid={`notification-email-${notification.id}`}>
                      Email: {notification.emailStatus}
                    </span>
                    {notification.unread ? (
                      <button
                        type="button"
                        className="member-action"
                        data-testid={`notification-read-${notification.id}`}
                        disabled={readMutation.isPending}
                        onClick={() => readMutation.mutate(notification)}
                      >
                        Mark read
                      </button>
                    ) : (
                      <span className="notification-read-at">Read</span>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </main>
  );
}
