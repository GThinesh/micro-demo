import { useQuery } from '@tanstack/react-query';
import { fetchBook } from '../api';
import { availabilityLabel } from '../availability';
import { useAuth } from '../auth-context';
import { EditBookPanel } from '../components/EditBookPanel';
import { navigate } from '../navigation';

export function BookDetailPage({ id }: { id: string }) {
  const { canManageCatalog } = useAuth();
  const { data: book, error } = useQuery({
    queryKey: ['book', id],
    queryFn: () => fetchBook(id),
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
