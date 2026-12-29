import { useQuery } from '@tanstack/react-query';
import { fetchBook } from '../api';
import { availabilityLabel } from '../availability';
import { navigate } from '../navigation';

export function BookDetailPage({ id }: { id: string }) {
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
          <p className="eyebrow">{book.subject}</p>
          <h1>{book.title}</h1>
          <p className="author">{book.author}</p>
          {book.description && <p className="description">{book.description}</p>}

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
                  <li key={copy.id}>
                    <code>{copy.barcode}</code>
                    <span className={copy.available ? 'badge in' : 'badge out'}>
                      {copy.available ? 'Available' : 'On loan'}
                    </span>
                  </li>
                ))}
              </ul>
            )}
          </section>
        </article>
      )}
    </main>
  );
}
