import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { borrowBook, fetchBook, placeHold } from '../api';
import { availabilityLabel } from '../availability';
import { useAuth } from '../auth-context';
import { EditBookPanel } from '../components/EditBookPanel';
import { navigate } from '../navigation';

function formatDue(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}

export function BookDetailPage({ id }: { id: string }) {
  const { user, canManageCatalog } = useAuth();
  const queryClient = useQueryClient();
  const { data: book, error } = useQuery({
    queryKey: ['book', id],
    queryFn: () => fetchBook(id),
  });
  const holdMutation = useMutation({
    mutationFn: () => placeHold(id),
    onSuccess: async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['book', id] }),
        queryClient.invalidateQueries({ queryKey: ['books'] }),
        queryClient.invalidateQueries({ queryKey: ['holds'] }),
      ]);
    },
  });
  const borrowMutation = useMutation({
    mutationFn: () => borrowBook(id),
    onSuccess: async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['book', id] }),
        queryClient.invalidateQueries({ queryKey: ['books'] }),
        queryClient.invalidateQueries({ queryKey: ['loans'] }),
      ]);
    },
  });

  return (
    <main className="page">
      <a
        className="back-link"
        href="/"
        onClick={(event) => {
          event.preventDefault();
          navigate('/');
        }}
      >
        ← Back to catalog
      </a>

      {error && <p className="state error">Could not load this book: {error.message}</p>}
      {!error && !book && <p className="state">Loading book…</p>}

      {book && (
        <article className="detail">
          <div className="detail-header">
            {book.coverUrl && (
              <img
                className="book-cover"
                data-testid="book-cover"
                src={book.coverUrl}
                alt={`Cover of ${book.title}`}
              />
            )}
            <div className="detail-heading">
              <p className="eyebrow">{book.subject}</p>
              <h1>{book.title}</h1>
              <p className="author">{book.author}</p>
              {book.description && <p className="description">{book.description}</p>}
              {book.ebookUrl && (
                <p className="ebook-link">
                  <a data-testid="ebook-link" href={book.ebookUrl}>
                    Download e-book
                  </a>
                </p>
              )}
            </div>
          </div>

          <dl className="facts">
            <div>
              <dt>ISBN</dt>
              <dd>{book.isbn}</dd>
            </div>
            <div>
              <dt>Availability</dt>
              <dd className={book.availableCopies > 0 ? 'availability in' : 'availability out'}>
                {availabilityLabel(book)}
              </dd>
            </div>
          </dl>

          <div className="borrow-panel">
            {!user && <p className="borrow-hint">Sign in to borrow this book.</p>}
            {user && book.availableCopies > 0 && (
              <button
                type="button"
                className="auth-button"
                data-testid="borrow-button"
                disabled={borrowMutation.isPending}
                onClick={() => borrowMutation.mutate()}
              >
                {borrowMutation.isPending ? 'Borrowing…' : 'Borrow'}
              </button>
            )}
            {user && book.availableCopies === 0 && (
              <>
                <p className="borrow-hint">All copies are currently on loan.</p>
                <button
                  type="button"
                  className="auth-button"
                  data-testid="place-hold-button"
                  disabled={holdMutation.isPending}
                  onClick={() => holdMutation.mutate()}
                >
                  {holdMutation.isPending ? 'Placing hold…' : 'Place hold'}
                </button>
              </>
            )}
            {borrowMutation.isSuccess && (
              <p className="state success borrow-status" role="status" data-testid="borrow-status">
                Book borrowed. Due {formatDue(borrowMutation.data.dueAt)}.
              </p>
            )}
            {borrowMutation.isError && (
              <p className="state error borrow-status" role="alert" data-testid="borrow-error">
                Could not borrow this book: {borrowMutation.error.message}
              </p>
            )}
            {holdMutation.isSuccess && (
              <p className="state success borrow-status" role="status" data-testid="hold-status">
                Hold placed. Queue position {holdMutation.data.position ?? '—'}.
              </p>
            )}
            {holdMutation.isError && (
              <p className="state error borrow-status" role="alert" data-testid="hold-error">
                Could not place hold: {holdMutation.error.message}
              </p>
            )}
          </div>

          <section className="copies">
            <h2>Copies</h2>
            {book.copies.length === 0 ? (
              <p>No copies have been added yet.</p>
            ) : (
              <ul>
                {book.copies.map((copy) => (
                  <li key={copy.id} data-testid={`copy-${copy.barcode}`}>
                    <code>{copy.barcode}</code>
                    <span className={copy.available ? 'badge in' : 'badge out'}>
                      {copy.available ? 'Available' : 'On loan'}
                    </span>
                  </li>
                ))}
              </ul>
            )}
          </section>

          {canManageCatalog && <EditBookPanel book={book} />}
        </article>
      )}
    </main>
  );
}
