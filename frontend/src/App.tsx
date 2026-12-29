import { BookDetailPage } from './pages/BookDetailPage';
import { CatalogPage } from './pages/CatalogPage';
import { navigate, usePathname } from './navigation';

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

export function App() {
  const pathname = usePathname();
  const detailMatch = /^\/books\/([^/]+)$/.exec(pathname);
  const bookId = detailMatch ? safeDecode(detailMatch[1]) : null;

  return (
    <div className="app">
      <header className="site-header">
        <a
          href="/"
          onClick={(event) => {
            event.preventDefault();
            navigate('/');
          }}
        >
          micro-demo Library
        </a>
      </header>
      {bookId ? <BookDetailPage id={bookId} /> : <CatalogPage />}
    </div>
  );
}
