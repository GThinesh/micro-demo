import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { fetchBooks, searchBooks } from '../api';
import { availabilityLabel } from '../availability';
import { useAuth } from '../auth-context';
import { CreateBookForm } from '../components/CreateBookForm';
import { navigate } from '../navigation';
import type { BookSummary } from '../types';

function BookCards({ books }: { books: BookSummary[] }) {
  return (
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
            {book.coverUrl && <img className="card-cover" src={book.coverUrl} alt="" aria-hidden="true" />}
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
  );
}

function SearchResultCards({ books }: { books: BookSummary[] }) {
  return (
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
          </a>
        </li>
      ))}
    </ul>
  );
}

export function CatalogPage() {
  const { canManageCatalog } = useAuth();
  const [query, setQuery] = useState('');
  const [debouncedQuery, setDebouncedQuery] = useState('');

  useEffect(() => {
    const timer = setTimeout(() => setDebouncedQuery(query.trim()), 250);
    return () => clearTimeout(timer);
  }, [query]);

  const searchActive = query.trim().length > 0;
  const { data: books, error } = useQuery({
    queryKey: ['books'],
    queryFn: fetchBooks,
  });
  const { data: results, error: searchError } = useQuery({
    queryKey: ['search', debouncedQuery],
    queryFn: () => searchBooks(debouncedQuery),
    enabled: debouncedQuery.length > 0,
  });

  return (
    <main className="page">
      <section className="hero">
        <p className="eyebrow">micro-demo Library</p>
        <h1>Library catalog</h1>
        <p>Browse titles, check copy availability, and open a book to see its copies.</p>
      </section>

      <section className="catalog-search" aria-label="Search catalog">
        <label htmlFor="catalog-search">Search books</label>
        <input
          id="catalog-search"
          type="search"
          placeholder="Title, author, or subject"
          value={query}
          autoComplete="off"
          onChange={(event) => setQuery(event.target.value)}
        />
      </section>

      {canManageCatalog && <CreateBookForm />}

      {searchActive ? (
        <section className="search-results" aria-label="Search results">
          {searchError && (
            <p className="state error">Could not search the catalog: {searchError.message}</p>
          )}
          {!searchError && (!results || results.query !== debouncedQuery) && (
            <p className="state">Searching…</p>
          )}
          {results && results.query === debouncedQuery && (
            <>
              <p className="search-summary">
                {results.hits.length === 0
                  ? `No books match “${results.query}”.`
                  : `${results.hits.length} result${results.hits.length === 1 ? '' : 's'} for “${results.query}”`}
              </p>
              {results.hits.length > 0 && <SearchResultCards books={results.hits} />}
            </>
          )}
        </section>
      ) : (
        <>
          {error && <p className="state error">Could not load the catalog: {error.message}</p>}
          {!error && !books && <p className="state">Loading catalog…</p>}
          {books && <BookCards books={books} />}
        </>
      )}
    </main>
  );
}
