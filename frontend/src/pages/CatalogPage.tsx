import { useQuery } from '@tanstack/react-query';
import { fetchBooks } from '../api';
import { availabilityLabel } from '../availability';
import { useAuth } from '../auth-context';
import { CreateBookForm } from '../components/CreateBookForm';
import { navigate } from '../navigation';

export function CatalogPage() {
  const { canManageCatalog } = useAuth();
  const { data: books, error } = useQuery({
    queryKey: ['books'],
    queryFn: fetchBooks,
  });

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">micro-demo Library</p>
        <h1>Library catalog</h1>
        <p>Browse titles, check copy availability, and open a book to see its copies.</p>
      </section>

      {canManageCatalog && <CreateBookForm />}

      {error && <p className="state error">Could not load the catalog: {error.message}</p>}
      {!error && !books && <p className="state">Loading catalog…</p>}

      {books && (
        <ul className="book-grid">
          {books.map((book) => (
            <li key={book.id}>
              <a
                className="book-card"
                href={`/books/${book.id}`}
                onClick={(event) => {
                  event.preventDefault();
                  navigate(`/books/${book.id}`);
                }}
              >
                <span className="subject">{book.subject}</span>
                <h2>{book.title}</h2>
                <p className="author">{book.author}</p>
                <p className={book.availableCopies > 0 ? 'availability in' : 'availability out'}>
                  {availabilityLabel(book)}
                </p>
              </a>
            </li>
          ))}
        </ul>
      )}
    </main>
  );
}
